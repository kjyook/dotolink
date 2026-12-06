package com.pinpop.placeenrichment.infrastructure.naver;

import java.util.*;
import java.util.regex.Pattern;

/** Closed static data assignments. No script evaluation and no partial assignment authority. */
final class NaverMobileState {
    private static final Pattern SCRIPT = Pattern.compile("(?is)<script\\b[^>]*>(.*?)</script\\s*>");
    private static final Pattern PREFIX = Pattern.compile("\\s*var\\s+naver\\s*=\\s*typeof\\s+naver\\s*===\\s*([\"'])object\\1\\s*\\?\\s*naver\\s*:\\s*\\{\\s*}\\s*;");
    private static final Set<String> INITIALIZERS = Set.of("naver.place", "naver.place.salt", "naver.place.salt.config");
    private static final Set<String> DATA = Set.of("window.__APOLLO_STATE__", "window.__PLACE_STATE__", "window.__PROFILE_STATE__", "window.__LOCATION_STATE__", "naver.place.salt.config");
    private static final Pattern ASSIGN = Pattern.compile("\\G\\s*([A-Za-z_$][A-Za-z0-9_$.]*)\\s*=\\s*");
    private NaverMobileState() { }
    static List<NaverApolloState> read(String html) {
        var result = new ArrayList<NaverApolloState>(); int nodes = 0;
        var scripts = SCRIPT.matcher(html);
        while (scripts.find()) {
            String script = scripts.group(1); var prefix = PREFIX.matcher(script);
            if (!prefix.lookingAt()) continue;
            int position = prefix.end(), statements = 0; String primary = null; boolean supported = true;
            var assigned = new HashSet<String>();
            while (position < script.length() && !script.substring(position).isBlank()) {
                if (++statements > 16) throw NaverApolloState.invalid();
                var assignment = ASSIGN.matcher(script); assignment.region(position, script.length());
                if (!assignment.lookingAt()) { supported = false; break; }
                String name = assignment.group(1); position = assignment.end();
                if (!assigned.add(name)) throw NaverApolloState.invalid();
                if (INITIALIZERS.contains(name)) {
                    var init = Pattern.compile(Pattern.quote(name) + "\\s*\\|\\|\\s*\\{\\s*}\\s*;").matcher(script);
                    init.region(position, script.length());
                    if (init.lookingAt()) { position = init.end(); continue; }
                }
                if (!DATA.contains(name) || position == script.length() || script.charAt(position) != '{') { supported = false; break; }
                int end = objectEnd(script, position); String json = script.substring(position, end);
                // Auxiliary data is bounded and syntactically checked but never contributes facts.
                nodes += NaverApolloState.literal(json).nodeCount();
                if (nodes > 20000) throw NaverApolloState.invalid();
                if (name.equals("window.__APOLLO_STATE__")) primary = json;
                position = end; while (position < script.length() && Character.isWhitespace(script.charAt(position))) position++;
                if (position == script.length() || script.charAt(position++) != ';') { supported = false; break; }
            }
            if (supported && primary != null) result.add(NaverApolloState.literal(primary));
        }
        if (result.size() > 1) throw NaverApolloState.invalid();
        return List.copyOf(result);
    }
    private static int objectEnd(String text, int start) {
        int depth = 0; boolean string = false, escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (string) { if (escaped) escaped = false; else if (c == '\\') escaped = true; else if (c == '"') string = false; continue; }
            if (c == '"') string = true;
            else if (c == '{' || c == '[') { if (++depth > 32) throw NaverApolloState.invalid(); }
            else if (c == '}' || c == ']') { if (--depth == 0) return i + 1; }
        }
        throw NaverApolloState.invalid();
    }
}
