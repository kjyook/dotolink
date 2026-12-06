package com.pinpop.extraction.infrastructure.diagnostics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

/** Projects the three allowlisted fields immediately; no node, body or request escapes this call. */
public final class ApifyDiagnosticProjection {
    private ApifyDiagnosticProjection() { }

    public enum State {
        ABSENT, NULL, EMPTY, PRESERVED, REDACTED, PARTIAL, INVALID_TYPE,
        INVALID_UNICODE, LIMIT_EXCEEDED, UNSAFE_CODE, REDACTION_FAILED
    }

    record Field(State state, String value) {
        @Override public String toString() { return "Field[state=" + state + ", value=<private>]"; }
    }
    record Item(int ordinal, Field field) { }
    record Messages(State state, Integer originalCount, int omittedCount, List<Item> items) {
        Messages { items = List.copyOf(items); }
        @Override public String toString() { return "Messages[state=" + state + ", values=<private>]"; }
    }

    /** Only this projector can construct a transportable value. */
    public static final class Projection {
        final Field error;
        final Field description;
        final Messages messages;
        private Projection(Field error, Field description, Messages messages) {
            this.error = error; this.description = description; this.messages = messages;
        }
        @Override public String toString() { return "ApifyDiagnosticProjection[values=<private>]"; }
    }

    private static final Pattern CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");
    private static final String MASK = "[REDACTED]";
    private static final List<Pattern> SENSITIVE = List.of(
        Pattern.compile("(?is)-----BEGIN [^-]*(?:PRIVATE KEY|CERTIFICATE)-----.*?-----END [^-]+-----"),
        Pattern.compile("(?i)\\b(?:Authorization\\s*[:=]\\s*)?(?:Bearer|Basic)\\s+[^\\s,;]+"),
        Pattern.compile("\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\b"),
        Pattern.compile("(?i)(?:[a-z][a-z0-9+.-]*://|www\\.)[^\\s<>\\\"']+"),
        Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
        Pattern.compile("@[\\p{L}\\p{N}_.]+"),
        Pattern.compile("(?<![\\p{L}\\p{N}])(?:\\+?[0-9][0-9 ().-]{7,}[0-9])(?![\\p{L}\\p{N}])"),
        Pattern.compile("(?<![\\w.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![\\w.])"),
        Pattern.compile("(?i)(?<![\\w:])(?:[a-f0-9]{0,4}:){2,}[a-f0-9:]{0,39}(?![\\w:])"),
        Pattern.compile("(?<![\\w])(?:[A-Za-z]:[\\\\/]|/)[^\\s<>\\\"']+"),
        Pattern.compile("(?i)\\b(?:cookie|set-cookie)\\b[\\\"']?\\s*[=:]\\s*[^\\r\\n]*"),
        Pattern.compile("(?i)\\b(?:authorization|cookie|set-cookie|api[_-]?key|access[_-]?token|refresh[_-]?token|token|password|secret|proof|credential)\\b[\\\"']?\\s*[=:]\\s*(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;]+)"),
        Pattern.compile("\\b(?:sk-[A-Za-z0-9_-]+|AIza[A-Za-z0-9_-]+|ghp_[A-Za-z0-9]+|github_pat_[A-Za-z0-9_]+|AKIA[A-Z0-9]{16})\\b"),
        Pattern.compile("[A-Za-z0-9_+/=-]{48,}")
    );

    /** Caller enforces the public-derived single-object/name/core-type gate before calling. */
    public static Projection project(JsonNode item, List<String> knownSensitiveValues) {
        return project(item, knownSensitiveValues, ApifyDiagnosticProjection::redact);
    }

    static Projection project(JsonNode item, List<String> knownSensitiveValues,
            java.util.function.BiFunction<String, List<String>, String> redactor) {
        boolean present = false;
        for (String name : List.of("error", "errorDescription", "requestErrorMessages")) {
            JsonNode value = item.get(name);
            present |= value != null && !value.isNull();
        }
        if (!present) return null;
        List<String> known = knownSensitiveValues.stream().filter(v -> v != null && !v.isEmpty())
                .distinct().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        return new Projection(field(item.get("error"), 64, true, known, redactor),
                field(item.get("errorDescription"), 4096, false, known, redactor),
                messages(item.get("requestErrorMessages"), known, redactor));
    }

    private static Messages messages(JsonNode node, List<String> known, java.util.function.BiFunction<String, List<String>, String> redactor) {
        if (node == null) return new Messages(State.ABSENT, null, 0, List.of());
        if (node.isNull()) return new Messages(State.NULL, null, 0, List.of());
        if (!node.isArray()) return new Messages(State.INVALID_TYPE, null, 0, List.of());
        if (node.isEmpty()) return new Messages(State.EMPTY, 0, 0, List.of());
        int omitted = Math.max(0, node.size() - 8);
        boolean redacted = false;
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < Math.min(8, node.size()); i++) {
            Field field = node.get(i).isNull() ? new Field(State.INVALID_TYPE, null)
                    : field(node.get(i), 2048, false, known, redactor);
            if (field.value() == null) omitted++;
            redacted |= field.state() == State.REDACTED;
            items.add(new Item(i, field));
        }
        return new Messages(omitted > 0 ? State.PARTIAL : redacted ? State.REDACTED : State.PRESERVED,
                node.size(), omitted, items);
    }

    private static Field field(JsonNode node, int maxBytes, boolean code, List<String> known, java.util.function.BiFunction<String, List<String>, String> redactor) {
        if (node == null) return new Field(State.ABSENT, null);
        if (node.isNull()) return new Field(State.NULL, null);
        if (!node.isString()) return new Field(State.INVALID_TYPE, null);
        String value = node.stringValue();
        int length = scalarBytes(value);
        if (length < 0) return new Field(State.INVALID_UNICODE, null);
        if (length > maxBytes) return new Field(State.LIMIT_EXCEEDED, null);
        if (value.isEmpty()) return new Field(State.EMPTY, "");
        try {
            if (code && !CODE.matcher(value).matches()) return new Field(State.UNSAFE_CODE, null);
            String masked = redactor.apply(value, known);
            if (code && !value.equals(masked)) return new Field(State.UNSAFE_CODE, null);
            if (scalarBytes(masked) > maxBytes) return new Field(State.LIMIT_EXCEEDED, null);
            return new Field(value.equals(masked) ? State.PRESERVED : State.REDACTED, masked);
        } catch (RuntimeException ignored) {
            return new Field(State.REDACTION_FAILED, null);
        }
    }

    private static String redact(String value, List<String> known) {
        String result = value;
        for (String sensitive : known) result = result.replace(sensitive, MASK);
        for (Pattern pattern : SENSITIVE) result = pattern.matcher(result).replaceAll(MASK);
        StringBuilder printable = new StringBuilder(result.length());
        result.codePoints().forEach(cp -> printable.appendCodePoint(
                Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT ? ' ' : cp));
        return printable.toString();
    }

    static int scalarBytes(String value) {
        int bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) return -1;
                bytes += 4;
            } else if (Character.isLowSurrogate(c)) return -1;
            else bytes += c <= 0x7f ? 1 : c <= 0x7ff ? 2 : 3;
        }
        return bytes;
    }
}
