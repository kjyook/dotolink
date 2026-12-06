package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Ephemeral image acquisition, deliberately separate from text evidence and persisted snapshots. */
public final class MapFirstImageCandidates {
    public static final int CANDIDATE_LIMIT = 8;
    public static final String POLICY_VERSION = "place-images.v1";
    private static final Pattern EXCLUDED = Pattern.compile(
            "메뉴판|가격표|인증서|인증패|상장|로고|아이콘|배너|"
                    + "(?<![\\p{L}\\p{N}])(?:menu[\\s_-]+board|price[\\s_-]+list|certificate|"
                    + "award[\\s_-]+plaque|logo|icon|banner)(?![\\p{L}\\p{N}])");
    private static final Pattern REFERENCE = Pattern.compile("(?m)^ {0,3}\\[((?:\\\\[^\\r\\n]|[^\\\\\\]\\r\\n])+)]\\:[ \\t]*");
    private static final Pattern HTML_TAG = Pattern.compile("(?is)<(/?)(img|source|picture|figure|figcaption)\\b");
    private static final Pattern ATTRIBUTE = Pattern.compile("(?is)\\b(srcset|src|alt|title)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");

    private MapFirstImageCandidates() { }
    public enum Layer { EXTRACT, SEARCH }
    public enum Basis { NONE, BODY, PAGE_IMAGES }

    /** Provider fields, used only while creating an ephemeral page. Never print raw metadata. */
    public record ImageInput(String url, String description) {
        @Override public String toString() { return "ImageInput[<redacted>]"; }
    }
    public record Candidate(URI url, URI sourcePage) {
        public Candidate { Objects.requireNonNull(url); Objects.requireNonNull(sourcePage); }
        @Override public String toString() { return "ImageCandidate[<redacted>]"; }
    }
    private record Reference(URI url, boolean excluded) {
        @Override public String toString() { return "ImageReference[<redacted>]"; }
    }
    record Markup(int start, int end, String url, String description, String referenceId) { }
    private record Definition(String url, String title, int start, int end) { }

    public static final class Page {
        private final URI source;
        private final Layer layer;
        private final List<Reference> body, images;
        private final String text;
        private final List<String> redactions;
        private Page(URI source, Layer layer, List<Reference> body, List<Reference> images, String text, Set<String> redactions) {
            this.source = source; this.layer = layer; this.body = List.copyOf(body);
            this.images = List.copyOf(images); this.text = text; this.redactions = List.copyOf(redactions);
        }
        public String text() { return text; }
        public URI source() { return source; }
        public Layer layer() { return layer; }
        public String redact(String value) {
            if (value == null) return null;
            return redactHtmlEquivalents(value, redactions);
        }
        /** Title markup is removed, but never contributes candidates or changes body ordering. */
        public String redactTitle(String value) {
            return value == null ? null : redact(capture(source, layer, value, List.of()).text());
        }
        @Override public String toString() { return "ImagePage[layer=" + layer + ", <redacted>]"; }
    }

    /** Owner closes the result at delivery completion, failure, timeout or cancellation. */
    public static final class Selection implements AutoCloseable {
        private final Basis basis;
        private List<Candidate> candidates;
        private final int metadataExcludedCount;
        private Selection(Basis basis, List<Candidate> candidates, int metadataExcludedCount) {
            this.basis = basis; this.candidates = List.copyOf(candidates);
            this.metadataExcludedCount = metadataExcludedCount;
        }
        public Basis basis() { return basis; }
        public List<Candidate> candidates() { return candidates; }
        /** Distinct accepted-page URL identities excluded by description/filename; no raw metadata is retained. */
        public int metadataExcludedCount() { return metadataExcludedCount; }
        @Override public void close() { candidates = List.of(); }
        @Override public String toString() { return "ImageSelection[basis=" + basis + ", count=" + candidates.size() + "]"; }
    }

    public static Selection empty() { return new Selection(Basis.NONE, List.of(), 0); }

    /** Page order comes from accepted source selection, never the batch provider response. */
    public static Selection select(List<URI> acceptedPages, List<Page> capturedPages) {
        List<Page> ordered = new ArrayList<>();
        for (URI accepted : acceptedPages) {
            for (Layer layer : Layer.values()) {
                for (Page page : capturedPages) {
                    if (page.layer == layer && samePage(accepted, page.source)) ordered.add(page);
                }
            }
        }
        Set<String> rejected = new HashSet<>();
        for (Page page : ordered) {
            for (Reference ref : page.body) if (ref.excluded) rejected.add(identity(ref.url));
            for (Reference ref : page.images) if (ref.excluded) rejected.add(identity(ref.url));
        }
        List<Candidate> body = eligible(ordered, rejected, true);
        if (!body.isEmpty()) return new Selection(Basis.BODY, body, rejected.size());
        List<Candidate> fallback = eligible(ordered, rejected, false);
        return new Selection(fallback.isEmpty() ? Basis.NONE : Basis.PAGE_IMAGES, fallback, rejected.size());
    }

    private static List<Candidate> eligible(List<Page> ordered, Set<String> rejected, boolean body) {
        Map<String, Candidate> unique = new LinkedHashMap<>();
        for (Page page : ordered) for (Reference ref : body ? page.body : page.images) {
            String key = identity(ref.url);
            if (!ref.excluded && !rejected.contains(key)) unique.putIfAbsent(key, new Candidate(ref.url, page.source));
            if (unique.size() == CANDIDATE_LIMIT) return List.copyOf(unique.values());
        }
        return List.copyOf(unique.values());
    }

    public static Page capture(URI source, Layer layer, String markdown, List<ImageInput> images) {
        Objects.requireNonNull(source); Objects.requireNonNull(layer);
        String input = Objects.requireNonNullElse(markdown, "");
        Map<String, Definition> definitions = new LinkedHashMap<>();
        var matcher = REFERENCE.matcher(input);
        while (matcher.find()) {
            Definition definition = referenceDefinition(input, matcher.start(), matcher.end());
            if (definition != null) definitions.putIfAbsent(label(matcher.group(1)), definition);
        }
        List<Markup> markup = new ArrayList<>();
        Set<String> usedReferences = new HashSet<>();
        for (int i = 0; i + 1 < input.length(); i++) {
            if (input.charAt(i) != '!' || input.charAt(i + 1) != '[' || escaped(input, i)) continue;
            int altEnd = closing(input, i + 1, '[', ']');
            if (altEnd < 0) continue;
            String alt = input.substring(i + 2, altEnd);
            int start = altEnd + 1;
            Markup item = null;
            if (start < input.length() && input.charAt(start) == '(') {
                item = inlineImage(input, i, start, alt);
            } else {
                int end = start;
                String id = alt;
                if (start < input.length() && input.charAt(start) == '[') {
                    int close = closing(input, start, '[', ']');
                    if (close >= 0) { id = input.substring(start + 1, close); end = close + 1; }
                }
                if (id.isBlank()) id = alt;
                String key = label(id);
                Definition definition = definitions.get(key);
                if (definition != null) {
                    item = new Markup(i, end, definition.url, alt + " " + definition.title, key);
                    usedReferences.add(key);
                }
            }
            if (item != null) { markup.add(item); i = item.end - 1; }
        }
        appendHtmlImages(input, markup);
        markup.sort(Comparator.comparingInt(Markup::start));
        List<Reference> body = new ArrayList<>(), returned = new ArrayList<>();
        Set<String> redactions = new LinkedHashSet<>();
        for (Markup item : markup) {
            remember(redactions, item.url);
            String decoded = item.url == null ? null : unescape(item.url);
            remember(redactions, decoded);
            add(body, source, decoded, item.description);
        }
        for (ImageInput image : images) if (image != null) {
            remember(redactions, image.url());
            // Wire URLs are already decoded JSON strings: do not alter signed query bytes.
            add(returned, source, image.url(), image.description());
        }
        for (Reference ref : body) remember(redactions, ref.url.toString());
        for (Reference ref : returned) remember(redactions, ref.url.toString());
        List<int[]> removed = new ArrayList<>();
        for (Markup item : markup) removed.add(new int[]{item.start, item.end});
        for (String id : usedReferences) { Definition d = definitions.get(id); removed.add(new int[]{d.start, d.end}); }
        removed.sort(Comparator.comparingInt(range -> range[0]));
        StringBuilder clean = new StringBuilder(); int offset = 0;
        for (int[] range : removed) {
            if (range[0] > offset) clean.append(input, offset, range[0]);
            if (range[1] > offset) { clean.append(' '); offset = range[1]; }
        }
        clean.append(input, offset, input.length());
        Page page = new Page(source, layer, body, returned, "", redactions);
        return new Page(source, layer, body, returned, page.redact(clean.toString()), redactions);
    }

    static List<Markup> bodyMarkup(String input) {
        Map<String, Definition> definitions = new LinkedHashMap<>();
        var matcher = REFERENCE.matcher(input);
        while (matcher.find()) {
            Definition definition = referenceDefinition(input, matcher.start(), matcher.end());
            if (definition != null) definitions.putIfAbsent(label(matcher.group(1)), definition);
        }
        List<Markup> markup = new ArrayList<>();
        Set<String> usedReferences = new HashSet<>();
        for (int i = 0; i + 1 < input.length(); i++) {
            if (input.charAt(i) != '!' || input.charAt(i + 1) != '[' || escaped(input, i)) continue;
            int altEnd = closing(input, i + 1, '[', ']');
            if (altEnd < 0) continue;
            String alt = input.substring(i + 2, altEnd);
            int start = altEnd + 1;
            Markup item = null;
            if (start < input.length() && input.charAt(start) == '(') {
                item = inlineImage(input, i, start, alt);
            } else {
                int end = start;
                String id = alt;
                if (start < input.length() && input.charAt(start) == '[') {
                    int close = closing(input, start, '[', ']');
                    if (close >= 0) { id = input.substring(start + 1, close); end = close + 1; }
                }
                if (id.isBlank()) id = alt;
                String key = label(id);
                Definition definition = definitions.get(key);
                if (definition != null) {
                    item = new Markup(i, end, definition.url, alt + " " + definition.title, key);
                    usedReferences.add(key);
                }
            }
            if (item != null) { markup.add(item); i = item.end - 1; }
        }
        appendHtmlImages(input, markup);
        markup.sort(Comparator.comparingInt(Markup::start));
        return List.copyOf(markup);
    }
    static String decodedMarkup(String value) { return value == null ? null : unescape(value); }

    private static final Pattern HTML_ENTITY = Pattern.compile("&(?:amp|quot|apos|lt|gt|#(?:[xX][0-9a-fA-F]{1,6}|[0-9]{1,7}));");
    /** Match decoded spellings, but remove their original span without changing unrelated text or candidate bytes. */
    private static String redactHtmlEquivalents(String value, List<String> redactions) {
        if (redactions.isEmpty()) return value;
        StringBuilder decoded = new StringBuilder();
        int[] original = new int[value.length() + 1];
        var entities = HTML_ENTITY.matcher(value);
        int cursor = 0;
        while (entities.find()) {
            while (cursor < entities.start()) { original[decoded.length()] = cursor; decoded.append(value.charAt(cursor++)); }
            String entity = entities.group();
            int codePoint = htmlCodePoint(entity);
            if (Character.isValidCodePoint(codePoint) && codePoint != 0) {
                for (char ch : Character.toChars(codePoint)) { original[decoded.length()] = cursor; decoded.append(ch); }
                cursor = entities.end();
            } else {
                while (cursor < entities.end()) { original[decoded.length()] = cursor; decoded.append(value.charAt(cursor++)); }
            }
        }
        while (cursor < value.length()) { original[decoded.length()] = cursor; decoded.append(value.charAt(cursor++)); }
        original[decoded.length()] = value.length();
        String normalized = decoded.toString();
        List<int[]> removed = new ArrayList<>();
        // Collect every match against immutable input before removing overlapping URL spellings.
        for (String raw : redactions) for (int found = value.indexOf(raw); found >= 0; found = value.indexOf(raw, found + raw.length()))
            removed.add(new int[]{found, found + raw.length()});
        for (String raw : redactions) for (int found = normalized.indexOf(raw); found >= 0; found = normalized.indexOf(raw, found + raw.length()))
            removed.add(new int[]{original[found], original[found + raw.length()]});
        removed.sort(Comparator.comparingInt(range -> range[0]));
        StringBuilder result = new StringBuilder(); cursor = 0;
        for (int[] range : removed) {
            if (range[0] > cursor) result.append(value, cursor, range[0]);
            cursor = Math.max(cursor, range[1]);
        }
        return result.append(value, cursor, value.length()).toString();
    }

    private static void remember(Set<String> values, String value) { if (value != null && !value.isBlank()) values.add(value); }

    private static void add(List<Reference> refs, URI source, String raw, String description) {
        if (raw == null || raw.isBlank()) return;
        try {
            URI url = source.resolve(URI.create(raw));
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null) return;
            String path = Objects.toString(url.getRawPath(), "");
            String filename = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
            boolean excluded = EXCLUDED.matcher(normalize(Objects.toString(description, ""))).find()
                    || EXCLUDED.matcher(normalize(filename)).find();
            refs.add(new Reference(url, excluded));
        } catch (IllegalArgumentException ignored) { /* Malformed media cannot fail text enrichment. */ }
    }
    private static String normalize(String text) { return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT); }
    private static String label(String text) { return normalize(unescape(text)).strip().replaceAll("\\s+", " "); }
    private static String identity(URI url) { String raw = url.toString(); int fragment = raw.indexOf('#'); return fragment < 0 ? raw : raw.substring(0, fragment); }
    private static boolean samePage(URI a, URI b) {
        return MapFirstSourceSelection.canonicalUrl(a).equals(MapFirstSourceSelection.canonicalUrl(b));
    }
    private static String unangle(String value) { return value.startsWith("<") && value.endsWith(">") ? value.substring(1, value.length() - 1) : value; }
    private static String unescape(String value) {
        String markdown = value.replaceAll("\\\\([\\\\`*{}\\[\\]()< >!_#.+-])", "$1");
        return HTML_ENTITY.matcher(markdown).replaceAll(match -> {
            int codePoint = htmlCodePoint(match.group());
            return java.util.regex.Matcher.quoteReplacement(Character.isValidCodePoint(codePoint) && codePoint != 0
                    ? new String(Character.toChars(codePoint)) : match.group());
        });
    }
    private static int htmlCodePoint(String entity) {
        return switch (entity) {
            case "&amp;" -> '&'; case "&quot;" -> '"'; case "&apos;" -> '\'';
            case "&lt;" -> '<'; case "&gt;" -> '>';
            default -> entity.charAt(2) == 'x' || entity.charAt(2) == 'X'
                    ? Integer.parseInt(entity.substring(3, entity.length() - 1), 16)
                    : Integer.parseInt(entity.substring(2, entity.length() - 1));
            };
    }
    private static boolean escaped(String text, int index) {
        int slashes = 0; for (int i = index - 1; i >= 0 && text.charAt(i) == '\\'; i--) slashes++;
        return slashes % 2 != 0;
    }
    private static int closing(String text, int start, char open, char close) {
        int depth = 0;
        for (int i = start; i < text.length(); i++) {
            if (escaped(text, i)) continue;
            if (text.charAt(i) == open) depth++;
            else if (text.charAt(i) == close && --depth == 0) return i;
        }
        return -1;
    }
    /** Reference destinations and titles may start on following lines; titles also accept parentheses. */
    private static Definition referenceDefinition(String text, int definitionStart, int afterColon) {
        int start = referenceWhitespaceEnd(text, afterColon), end = start, depth = 0;
        if (start < 0 || start >= text.length()) return null;
        if (text.charAt(start) == '<') {
            end++;
            while (end < text.length() && (text.charAt(end) != '>' || escaped(text, end))) end++;
            if (end == text.length()) return null;
            end++;
        } else {
            while (end < text.length() && !Character.isWhitespace(text.charAt(end))) {
                if (!escaped(text, end)) {
                    if (text.charAt(end) == '(') depth++;
                    else if (text.charAt(end) == ')' && --depth < 0) return null;
                }
                end++;
            }
        }
        if (start == end || depth != 0) return null;
        String title = "";
        int definitionEnd = end, cursor = referenceWhitespaceEnd(text, end);
        if (cursor > end && cursor < text.length()) {
            char quote = text.charAt(cursor), close = quote == '(' ? ')' : quote;
            if (quote == '\'' || quote == '"' || quote == '(') {
                int titleStart = ++cursor;
                while (cursor < text.length() && (text.charAt(cursor) != close || escaped(text, cursor))) cursor++;
                if (cursor < text.length() && !text.substring(titleStart, cursor).replace("\r\n", "\n").replace("\r", "\n").matches("(?s).*\n[ \\t]*\n.*")) { title = text.substring(titleStart, cursor); definitionEnd = cursor + 1; }
            }
        }
        return new Definition(unangle(text.substring(start, end)), title, definitionStart, definitionEnd);
    }
    private static int referenceWhitespaceEnd(String text, int start) {
        int lineBreaks = 0;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
            char ch = text.charAt(start++);
            if (ch == '\r') { if (start < text.length() && text.charAt(start) == '\n') start++; lineBreaks++; }
            else if (ch == '\n') lineBreaks++;
            if (lineBreaks > 1) return -1;
        }
        return start;
    }
    /** URL brackets and optional quoted titles have independent delimiters. */
    private static Markup inlineImage(String text, int imageStart, int open, String alt) {
        int start = whitespaceEnd(text, open + 1), end = start, depth = 0;
        if (start >= text.length()) return null;
        if (text.charAt(start) == '<') {
            end++;
            while (end < text.length() && (text.charAt(end) != '>' || escaped(text, end))) end++;
            if (end == text.length()) return null;
            end++;
        } else {
            while (end < text.length()) {
                char ch = text.charAt(end);
                if (!escaped(text, end)) {
                    if (Character.isWhitespace(ch)) break;
                    if (ch == '(') depth++;
                    if (ch == ')') { if (depth == 0) break; depth--; }
                }
                end++;
            }
        }
        if (start == end || depth != 0) return null;
        int cursor = whitespaceEnd(text, end);
        String title = "";
        if (cursor < text.length() && cursor > end && text.charAt(cursor) != ')') {
            char quote = text.charAt(cursor), close = quote == '(' ? ')' : quote;
            if (quote != '\'' && quote != '"' && quote != '(') return null;
            int titleStart = ++cursor;
            while (cursor < text.length() && (text.charAt(cursor) != close || escaped(text, cursor))) cursor++;
            if (cursor == text.length()) return null;
            title = text.substring(titleStart, cursor);
            cursor = whitespaceEnd(text, cursor + 1);
        }
        if (cursor >= text.length() || text.charAt(cursor) != ')') return null;
        return new Markup(imageStart, cursor + 1, unangle(text.substring(start, end)), alt + " " + title, null);
    }
    private static int whitespaceEnd(String text, int start) {
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        return start;
    }
    private static final class Figure {
        int count, captionStart = -1, captionContent;
        final List<Integer> images = new ArrayList<>();
        boolean nested;
        final List<int[]> captions = new ArrayList<>();
    }
    private static void appendHtmlImages(String input, List<Markup> markup) {
        var figures = new java.util.ArrayDeque<Figure>();
        var tags = HTML_TAG.matcher(input);
        int pictureDepth = 0;
        while (tags.find()) {
            int end = htmlTagEnd(input, tags.end());
            if (end < 0) continue;
            boolean closing = !tags.group(1).isEmpty();
            String tag = tags.group(2).toLowerCase(Locale.ROOT);
            if (tag.equals("picture")) {
                if (!closing) { if (pictureDepth++ == 0 && !figures.isEmpty()) figures.peek().count++; }
                else pictureDepth = Math.max(0, pictureDepth - 1);
                markup.add(new Markup(tags.start(), end, null, "", null));
            } else if (tag.equals("figure")) {
                if (!closing) {
                    if (!figures.isEmpty()) figures.peek().nested = true;
                    figures.push(new Figure());
                } else if (!figures.isEmpty()) {
                    Figure figure = figures.pop();
                    if (!figure.nested && figure.count == 1) {
                        String description = "";
                        for (int[] caption : figure.captions) {
                            description += " " + input.substring(caption[1], caption[2]).replaceAll("<[^>]*>", " ");
                            markup.add(new Markup(caption[0], caption[3], null, "", null));
                        }
                        for (int index : figure.images) {
                            Markup image = markup.get(index);
                            markup.set(index, new Markup(image.start, image.end, image.url, image.description + description, null));
                        }
                    }
                }
            } else if (tag.equals("figcaption") && !figures.isEmpty()) {
                Figure figure = figures.peek();
                if (!closing) { figure.captionStart = tags.start(); figure.captionContent = end; }
                else if (figure.captionStart >= 0) {
                    figure.captions.add(new int[]{figure.captionStart, figure.captionContent, tags.start(), end});
                    figure.captionStart = -1;
                }
            } else if ((tag.equals("img") || tag.equals("source")) && !closing) {
                List<String> urls = new ArrayList<>();
                String description = "";
                var attrs = ATTRIBUTE.matcher(input.substring(tags.end(), end));
                while (attrs.find()) {
                    String value = attrs.group(2) != null ? attrs.group(2) : attrs.group(3) != null ? attrs.group(3) : attrs.group(4);
                    String attribute = attrs.group(1).toLowerCase(Locale.ROOT);
                    if (attribute.equals("srcset")) urls.addAll(srcsetUrls(value));
                    else if (attribute.equals("src")) { if (tag.equals("img")) urls.add(value); }
                    else description += " " + value;
                }
                if (!figures.isEmpty() && pictureDepth == 0) figures.peek().count++;
                if (urls.isEmpty()) markup.add(new Markup(tags.start(), end, null, description, null));
                for (String url : urls) {
                    if (!figures.isEmpty()) figures.peek().images.add(markup.size());
                    markup.add(new Markup(tags.start(), end, url, description, null));
                }
            }
            tags.region(end, input.length());
        }
    }
    /** Keep URL token bytes, including internal commas; descriptors never become URL data. */
    private static List<String> srcsetUrls(String value) {
        List<String> urls = new ArrayList<>();
        int cursor = 0;
        while (cursor < value.length()) {
            while (cursor < value.length() && (Character.isWhitespace(value.charAt(cursor)) || value.charAt(cursor) == ',')) cursor++;
            int start = cursor;
            while (cursor < value.length() && !Character.isWhitespace(value.charAt(cursor))) cursor++;
            int end = cursor;
            while (end > start && value.charAt(end - 1) == ',') end--;
            if (end > start) urls.add(value.substring(start, end));
            if (end == cursor) while (cursor < value.length() && value.charAt(cursor) != ',') cursor++;
        }
        return urls;
    }
    private static int htmlTagEnd(String text, int start) {
        char quote = 0;
        for (int i = start; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quote != 0) { if (ch == quote) quote = 0; }
            else if (ch == '\'' || ch == '"') quote = ch;
            else if (ch == '>') return i + 1;
        }
        return -1;
    }
}
