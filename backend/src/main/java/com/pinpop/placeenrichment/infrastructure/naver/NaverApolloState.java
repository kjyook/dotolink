package com.pinpop.placeenrichment.infrastructure.naver;

import java.util.*;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A bounded data decoder. Scripts are never evaluated and arbitrary state entries are never searched. */
final class NaverApolloState {
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(6 * 1024 * 1024).build())
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final java.util.regex.Pattern SCRIPTS = java.util.regex.Pattern.compile("(?is)<script\\b[^>]*>(.*?)</script\\s*>");
    // These are the observed primary list/detail namespaces. Recommendation (rbp)
    // and arbitrary dotted prefixes are deliberately not document authorities.
    private static final List<String> MARKERS = List.of(
        "naver.search.ext.loc.salt.__APOLLO_STATE__",
        "naver.search.ext.nmb.salt.__APOLLO_STATE__",
        "window.__APOLLO_STATE__", "window.APOLLO_STATE__", "__APOLLO_STATE__", "APOLLO_STATE__");
    static List<String> markers(){return MARKERS;}
    private final JsonNode state;
    private int visits;
    private NaverApolloState(JsonNode state) { this.state = state; }
    static NaverApolloState literal(String json) {
        JsonNode value = JSON.readTree(json);
        if (value == null || !value.isObject() || count(value, 0) > 20000) throw invalid();
        return new NaverApolloState(value);
    }
    int nodeCount() { return count(state, 0); }

    static List<NaverApolloState> read(String html) {
        if (html == null || html.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 6 * 1024 * 1024) throw invalid();
        List<NaverApolloState> result = new ArrayList<>(); int nodes = 0;
        var scripts = SCRIPTS.matcher(html);
        while (scripts.find()) {
            String script = scripts.group(1);
            List<NaverApolloState> states = new ArrayList<>(); boolean supported = true;
            int position = trivia(script, 0);
            if (position >= 0 && position < script.length() && script.charAt(position) == '(') {
                var bootstrap = new Bootstrap(script);
                JsonNode primary = bootstrap.read();
                if (primary != null) {
                    nodes += bootstrap.nodes; if (nodes > 20000) throw invalid();
                    result.add(new NaverApolloState(primary));
                }
                continue;
            }
            while (position >= 0 && position < script.length()) {
                if (script.charAt(position) == ';') { position = trivia(script, position + 1); continue; }
                boolean declaration = false;
                for (String keyword : List.of("var", "let", "const"))
                    if (script.startsWith(keyword, position) && boundary(script, position + keyword.length())) {
                        declaration = true; position = trivia(script, position + keyword.length()); break;
                    }
                if (position < 0) break;
                String marker = null;
                for (String candidate : MARKERS)
                    if (script.startsWith(candidate, position) && boundary(script, position + candidate.length())) { marker = candidate; break; }
                // Only complete, semicolon-delimited data assignment scripts are authorities.
                // Arbitrary JavaScript (including regexes/templates/functions) is not interpreted.
                if (marker == null || declaration && marker.indexOf('.') >= 0) { supported = false; break; }
                position = trivia(script, position + marker.length());
                if (position < 0) break;
                if (position == script.length() || script.charAt(position) != '='
                    || script.startsWith("==", position) || script.startsWith("=>", position)) { supported = false; break; }
                int start = trivia(script, position + 1);
                if (start < 0 || start == script.length() || script.charAt(start) != '{') throw invalid();
                int end = jsonEnd(script, start);
                JsonNode root;
                try { root = JSON.readTree(script.substring(start, end)); }
                catch (RuntimeException malformed) { throw invalid(); }
                if (root == null || !root.isObject()) throw invalid();
                nodes += count(root, 0); if (nodes > 20000) throw invalid();
                states.add(new NaverApolloState(root));
                position = trivia(script, end);
                if (position >= 0 && position < script.length() && script.charAt(position) != ';') { supported = false; break; }
            }
            // Unsupported or unfinished input must not leave an earlier partial authority.
            if (supported && position == script.length()) result.addAll(states);
        }
        return List.copyOf(result);
    }
    /** A closed vendor envelope recognizer, not a JavaScript interpreter or marker search. */
    private static final class Bootstrap {
        private static final class Unsupported extends RuntimeException {
            Unsupported() { super("unsupported public-place envelope", null, false, false); }
        }
        private final String script;
        private final Set<String> assigned = new HashSet<>();
        private int position, nodes, statements;
        Bootstrap(String script) { this.script = script; }

        JsonNode read() {
            try {
                expect("(", "typeof"); path("window.naver"); expect("==="); constant("undefined");
                expect(")", "&&", "("); path("window.naver"); expect("=", "{", "}", ")"); semicolon();
                expect("var", "naver", "=", "typeof", "naver", "==="); constant("object");
                expect("?", "naver", ":", "{", "}"); semicolon();
                initialize("naver.place"); initialize("naver.place.salt");
                path("naver.place.salt.config"); expect("="); path("naver.place.salt.config"); expect("||"); object(); semicolon();
                boolean booking = takePath("naver.place.salt.bookingWidget");
                if (booking) { expect("="); object(); semicolon(); }
                initialize("naver.search"); initialize("naver.search.ext");
                String prefix;
                if (atPath("naver.search.ext.loc")) prefix = "naver.search.ext.loc";
                else if (atPath("naver.search.ext.nmb")) prefix = "naver.search.ext.nmb";
                else throw new Unsupported();
                boolean detail = prefix.endsWith(".nmb");
                if (booking && !detail) throw new Unsupported();
                initialize(prefix); initialize(prefix + ".area_plus"); initialize(prefix + ".salt");
                List<String> before = new ArrayList<>(List.of("matchPath", "laimAreaId", "nlu", "query", "location", "entryParam"));
                before.addAll(detail ? List.of("laimAreaIdAddInfo")
                    : List.of("nickname", "userId", "__PROFILE_STATE__", "__PLACE_STATE__", "staticMapVersion"));
                while (auxiliary(prefix, before, false)) { /* Closed names, unique assignments. */ }
                path(prefix + ".salt.__APOLLO_STATE__"); expect("=");
                JsonNode primary = object(); semicolon();
                if (detail) while (auxiliary(prefix, List.of("__PLACE_STATE__", "__LOCATION_STATE__", "__PROFILE_STATE__"), true)) { }
                loader();
                if (gap(position) != script.length()) throw new Unsupported();
                return primary;
            } catch (Unsupported unsupported) { return null; }
        }
        private void initialize(String name) {
            path(name); expect("="); path(name); expect("||", "{", "}"); semicolon();
        }
        private boolean auxiliary(String prefix, List<String> names, boolean after) {
            for (String name : names) if (takePath(prefix + ".salt." + name)) {
                if (!assigned.add(name)) throw new Unsupported();
                expect("=");
                if (after && name.equals("__LOCATION_STATE__") && take("undefined")) expect("||", "{", "}");
                else {
                    int start = gap(position);
                    if (start >= 0 && start < script.length() && script.charAt(start) == '{') object();
                    else string();
                    if (take("||")) expect("{", "}");
                }
                semicolon(); return true;
            }
            return false;
        }
        private JsonNode object() {
            int start = gap(position);
            if (start < 0 || start == script.length() || script.charAt(start) != '{') throw invalid();
            int end = jsonEnd(script, start); JsonNode value;
            try { value = JSON.readTree(script.substring(start, end)); }
            catch (RuntimeException malformed) { throw invalid(); }
            if (value == null || !value.isObject()) throw invalid();
            nodes += count(value, 0); if (nodes > 20000) throw invalid();
            position = end; return value;
        }
        private void loader() {
            expect("(", "function", "(", "urls", ")", "{", "var", "newUrls", "=", "urls", ";",
                "if", "(", "!", "(", "newUrls", "&&");
            path("newUrls.length"); expect(">", "0", ")", ")", "return", ";", "for", "(", "var", "i", "=", "0", ";", "i", "<");
            path("newUrls.length"); expect(";", "i");
            int operandEnd = position; expect("++");
            if (script.substring(operandEnd, position - 2).chars().anyMatch(c -> lineBreak((char) c))) throw new Unsupported();
            expect(")", "{");
            path("nhn.common.load_js"); expect("(", "newUrls", "[", "i", "]", ",", "function", "(", ")", "{", "}", ",", "false", ")", ";", "}", "}", ")", "(", "[");
            int literals = 0;
            if (!take("]")) while (true) {
                if (++literals > 256) throw new Unsupported();
                string(); if (take("]")) break; expect(",");
            }
            expect(")");
            int end = position, next = gap(end);
            if (!take(";")) {
                if (next < 0 || !script.substring(end, next).chars().anyMatch(c -> lineBreak((char) c))
                    || !atPath("nhn.common.load_js")) throw new Unsupported();
            }
            if ((statements += 6) > 64) throw new Unsupported();
            path("nhn.common.load_js"); expect("("); string();
            expect(",", "function", "(", ")", "{", "}", ",", "true", ")");
            if (!take(";") && gap(position) != script.length()) throw new Unsupported();
        }
        private void semicolon() {
            if (++statements > 64) throw new Unsupported(); expect(";");
        }
        private void constant(String value) {
            if (!take("\"" + value + "\"") && !take("'" + value + "'")) throw new Unsupported();
        }
        private void string() {
            int start = gap(position);
            if (start < 0 || start == script.length()) throw new Unsupported();
            char quote = script.charAt(start);
            if (quote != '\'' && quote != '"') throw new Unsupported();
            for (int i = start + 1; i < script.length(); i++) {
                char ch = script.charAt(i);
                if (ch == quote) { position = i + 1; return; }
                if (ch < 32 || lineBreak(ch)) throw new Unsupported();
                if (ch == '\\') {
                    if (++i == script.length()) throw new Unsupported();
                    char escape = script.charAt(i);
                    if ("\\'\"/bfnrtv".indexOf(escape) >= 0) continue;
                    if (escape == '0' && (i + 1 == script.length() || !Character.isDigit(script.charAt(i + 1)))) continue;
                    int digits = escape == 'u' ? 4 : escape == 'x' ? 2 : -1;
                    if (digits < 0 || i + digits >= script.length()) throw new Unsupported();
                    for (int j = 0; j < digits; j++) if ("0123456789abcdefABCDEF".indexOf(script.charAt(++i)) < 0) throw new Unsupported();
                }
            }
            throw new Unsupported();
        }
        private boolean atPath(String name) {
            int saved = position; boolean found = takePath(name); position = saved; return found;
        }
        private void path(String name) { if (!takePath(name)) throw new Unsupported(); }
        private boolean takePath(String name) {
            int saved = position; String[] parts = name.split("\\.");
            for (int i = 0; i < parts.length; i++) if ((i > 0 && !take(".")) || !take(parts[i])) { position = saved; return false; }
            return true;
        }
        private void expect(String... tokens) { for (String token : tokens) if (!take(token)) throw new Unsupported(); }
        private int gap(int start) {
            while (start < script.length()) {
                while (start < script.length() && (Character.getType(script.charAt(start)) == Character.SPACE_SEPARATOR
                    || lineBreak(script.charAt(start)) || script.charAt(start) == '\t' || script.charAt(start) == 0x0b
                    || script.charAt(start) == '\f' || script.charAt(start) == 0xfeff)) start++;
                if (script.startsWith("/*", start)) {
                    int end = script.indexOf("*/", start + 2); if (end < 0) return -1; start = end + 2;
                } else if (script.startsWith("//", start)) {
                    start += 2; while (start < script.length() && !lineBreak(script.charAt(start))) start++;
                } else return start;
            }
            return start;
        }
        private boolean take(String token) {
            int start = gap(position);
            if (start < 0 || !script.startsWith(token, start)) return false;
            int end = start + token.length();
            if (Character.isJavaIdentifierPart(token.charAt(token.length() - 1)) && !boundary(script, end)) return false;
            position = end; return true;
        }
    }
    private static boolean boundary(String text, int position) {
        return position == text.length() || scriptSpace(text.charAt(position))
            || !Character.isJavaIdentifierPart(text.charAt(position));
    }
    private static int trivia(String text, int position) {
        while (position < text.length()) {
            while (position < text.length() && scriptSpace(text.charAt(position))) position++;
            if (text.startsWith("/*", position)) {
                int end = text.indexOf("*/", position + 2); if (end < 0) return -1;
                position = end + 2;
            } else if (text.startsWith("//", position)) {
                position += 2;
                while (position < text.length() && !lineBreak(text.charAt(position))) position++;
            } else return position;
        }
        return position;
    }
    JsonNode root() { return object(state.get("ROOT_QUERY")); }
    JsonNode referenced(String ref) { return state.get(ref); }
    /** Operation arguments are static JSON metadata, never a source of missing place facts. */
    JsonNode operationArguments(String field, String operation) {
        if (field.equals(operation)) return JSON.createObjectNode();
        JsonNode arguments;
        try { arguments = JSON.readTree(field.substring(operation.length() + 1, field.length() - 1)); }
        catch (RuntimeException malformed) { throw invalid(); }
        if (arguments == null || !arguments.isObject()) throw invalid();
        visits += count(arguments, 0);
        if (visits > 20000) throw invalid();
        return arguments;
    }
    JsonNode object(JsonNode value) {
        JsonNode resolved = resolveHead(value, new HashSet<>());
        if (resolved == null || resolved.isNull() || !resolved.isObject()) throw invalid();
        return resolved;
    }
    JsonNode resolve(JsonNode value) { return resolve(value, new HashSet<>(), 0); }
    private JsonNode resolve(JsonNode value, Set<String> path, int depth) {
        if (++visits > 20000 || depth > 32) throw invalid();
        if (value == null || value.isNull()) return value;
        if (value.isObject() && value.has("__ref")) {
            String ref = ref(value); if (!path.add(ref)) throw invalid();
            JsonNode found = state.get(ref); if (found == null) throw invalid();
            JsonNode result = resolve(found, path, depth + 1); path.remove(ref); return result;
        }
        if (value.isObject()) {
            var result = JSON.createObjectNode();
            for (var entry : value.properties()) result.set(entry.getKey(), resolve(entry.getValue(), path, depth + 1));
            return result;
        }
        if (value.isArray()) {
            var result = JSON.createArrayNode(); for (var item : value) result.add(resolve(item, path, depth + 1)); return result;
        }
        return value;
    }
    private JsonNode resolveHead(JsonNode value, Set<String> path) {
        if (++visits > 20000 || path.size() > 32) throw invalid();
        if (value != null && value.isObject() && value.has("__ref")) {
            String ref = ref(value); if (!path.add(ref)) throw invalid();
            if (!state.has(ref)) throw invalid();
            return resolveHead(state.get(ref), path);
        }
        return value;
    }
    private static String ref(JsonNode node) {
        if (node.size() != 1 || !node.get("__ref").isString() || node.get("__ref").asString().isBlank()) throw invalid();
        return node.get("__ref").asString();
    }
    private static int count(JsonNode node, int depth) {
        if (depth > 32) throw invalid(); int size = 1;
        if ((node.isObject() || node.isArray())) for (var child : node) { size += count(child, depth + 1); if (size > 20000) throw invalid(); }
        return size;
    }
    private static boolean lineBreak(char value) { return value == '\n' || value == '\r' || value == '\u2028' || value == '\u2029'; }
    private static boolean scriptSpace(char value) {
        return Character.isWhitespace(value) || Character.isSpaceChar(value) || value == '\uFEFF';
    }
    private static int skipString(String text, int start, char quote) {
        for (int i = start + 1; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\\') i++; else if (ch == quote) return i + 1;
        }
        return -1;
    }
    private static int jsonEnd(String text, int start) {
        int depth = 0;
        for (int i = start; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"') { int end = skipString(text, i, ch); if (end < 0) throw invalid(); i = end - 1; continue; }
            if (ch == '{' || ch == '[') { if (++depth > 32) throw invalid(); }
            else if (ch == '}' || ch == ']') { if (--depth == 0) return i + 1; }
        }
        throw invalid();
    }
    static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid public-place data"); }
}
