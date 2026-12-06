package com.pinpop.placeresolution.infrastructure.diagnostics;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Opt-in ordinary-log projection. No raw fallback, headers, environment or prompt envelope. */
final class SanitizedSourceContentLog {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(SanitizedSourceContentLog.class);
    private static final Set<String> SECRET_KEYS = Set.of("key", "apikey", "token", "accesstoken", "refreshtoken",
            "idtoken", "authorization", "cookie", "setcookie", "password", "secret", "clientsecret",
            "credential", "credentials", "session", "sessionid", "proof", "dsn", "connectionstring", "privatekey");
    // Search headers only: an innocuous outer note="..." must not consume its secret-bearing value.
    private static final Pattern ASSIGNMENT_HEADER = Pattern.compile(
            "([A-Za-z][A-Za-z0-9_. -]{0,127})[\"'\\\\]*\\s*[:=]\\s*");
    private static final Pattern AUTH_LINE = Pattern.compile("(?i)(?:authorization|(?:set[-_ ]?)?cookie)\\s*[:=][^\\r\\n]*");
    private final String diagnosticId;
    private int responseOrdinal;
    private boolean captionLogged;

    SanitizedSourceContentLog(String diagnosticId) { this.diagnosticId = diagnosticId; }

    synchronized void caption(String caption) {
        if (captionLogged) return;
        captionLogged = true;
        emit("SOURCE_CAPTION", caption, false, 16_384, null);
    }
    synchronized void model(String json) {
        emit("MODEL_RESPONSE", json, true, 131_072, ++responseOrdinal);
    }
    synchronized void cacheHit() { emit("MODEL_NOT_CALLED_CACHE_HIT", null, false, 0, null); }

    private void emit(String event, String text, boolean json, int cap, Integer ordinal) {
        try {
            ObjectNode record = DiagnosticProjection.JSON.createObjectNode();
            record.put("schemaVersion", "place-extraction-content-log.v1");
            record.put("diagnosticId", diagnosticId);
            record.put("event", event);
            record.put("responseOrdinal", ordinal);
            // Observer order is not a transport attempt ordinal (e.g. HTTP503 before any model text).
            record.putNull("modelAttempt");
            String omission = text == null ? "NO_MODEL_TEXT" : null;
            String safe = null;
            if (text != null) {
                if (text.getBytes(StandardCharsets.UTF_8).length > cap) omission = "SIZE_LIMIT";
                else if (json) {
                    JsonNode parsed = DiagnosticProjection.JSON.readTree(text);
                    if (parsed == null || !parsed.isObject()) omission = "MALFORMED_JSON";
                    else safe = DiagnosticProjection.JSON.writeValueAsString(copy(parsed));
                } else safe = redact(text);
            }
            if (event.equals("MODEL_NOT_CALLED_CACHE_HIT")) omission = "CACHE_HIT";
            record.put("content", safe);
            record.put("sanitizedUtf8Bytes", safe == null ? null : safe.getBytes(StandardCharsets.UTF_8).length);
            record.put("contentState", safe == null ? "OMITTED" : "SANITIZED");
            record.put("omissionReason", omission);
            record.put("redactionVersion", "place-extraction-content-redaction.v1");
            String encoded = DiagnosticProjection.JSON.writeValueAsString(record);
            if (encoded.getBytes(StandardCharsets.UTF_8).length > 256 * 1_024) {
                record.putNull("content"); record.putNull("sanitizedUtf8Bytes"); record.put("contentState", "OMITTED"); record.put("omissionReason", "SIZE_LIMIT");
                encoded = DiagnosticProjection.JSON.writeValueAsString(record);
            }
            LOG.info("place_extraction_content {}", encoded);
        } catch (RuntimeException ignored) {
            // Only closed metadata is retained; parser messages and raw input never enter the fallback.
            try {
                var omitted = DiagnosticProjection.JSON.createObjectNode();
                omitted.put("schemaVersion", "place-extraction-content-log.v1");
                omitted.put("diagnosticId", diagnosticId);
                omitted.put("event", event);
                omitted.put("responseOrdinal", ordinal);
                omitted.putNull("modelAttempt");
                omitted.putNull("content");
                omitted.putNull("sanitizedUtf8Bytes");
                omitted.put("contentState", "OMITTED");
                omitted.put("omissionReason", "REDACTION_FAILED");
                omitted.put("redactionVersion", "place-extraction-content-redaction.v1");
                LOG.info("place_extraction_content {}", DiagnosticProjection.JSON.writeValueAsString(omitted));
            } catch (RuntimeException unavailable) { /* diagnostics must not affect extraction */ }
        }
    }
    private static JsonNode copy(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = DiagnosticProjection.JSON.createObjectNode();
            node.properties().forEach(entry -> {
                String key = entry.getKey();
                if (sensitiveKey(key)) result.put(redact(key),"[REDACTED]");
                else result.set(redact(key),copy(entry.getValue()));
            });
            return result;
        }
        if (node.isArray()) {
            var result = DiagnosticProjection.JSON.createArrayNode();
            node.forEach(item -> result.add(copy(item)));
            return result;
        }
        return node.isString() ? DiagnosticProjection.JSON.getNodeFactory().textNode(redact(node.stringValue())) : node;
    }
    private static boolean sensitiveKey(String key) {
        key = key.replaceAll("[^A-Za-z0-9]", "").toLowerCase(java.util.Locale.ROOT);
        return SECRET_KEYS.contains(key) || java.util.List.of("token", "password", "secret", "credential",
                "authorization", "cookie", "session", "proof", "apikey", "privatekey", "accesskey", "clientkey", "clientid", "connectionstring", "dsn")
                .stream().anyMatch(key::contains);
    }
    private static String redact(String value) {
        String text = AUTH_LINE.matcher(value).replaceAll("[REDACTED]");
        var headers = ASSIGNMENT_HEADER.matcher(text);
        StringBuilder safe = new StringBuilder();
        int copied = 0;
        while (headers.find()) {
            if (headers.start() < copied) continue; // Already covered by a larger sensitive value.
            String key = headers.group(1);
            if (!sensitiveKey(key) && !key.stripTrailing().toLowerCase(java.util.Locale.ROOT).endsWith(" key")) continue;
            int end = sensitiveValueEnd(text, headers.end());
            safe.append(text, copied, headers.start()).append("[REDACTED]");
            copied = end;
        }
        safe.append(text, copied, text.length());
        return DiagnosticProjection.sanitizeContentText(safe.toString());
    }

    private static int sensitiveValueEnd(String text, int start) {
        // A stringified credential container has no safe scalar delimiter. Omit the
        // content rather than retaining object/array members after its first quote.
        if (start < text.length() && (text.charAt(start) == '{' || text.charAt(start) == '['))
            throw new IllegalArgumentException("structured sensitive value");
        int quoteAt = start;
        while (quoteAt < text.length() && text.charAt(quoteAt) == '\\') quoteAt++;
        if (quoteAt < text.length() && (text.charAt(quoteAt) == '"' || text.charAt(quoteAt) == '\'')) {
            char quote = text.charAt(quoteAt);
            int openingEscapes = quoteAt - start;
            int escapes = 0;
            for (int i = quoteAt + 1; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == '\\') { escapes++; continue; }
                // Match both ordinary quotes and the same escaped quoting layer in stringified JSON.
                if (ch == quote && escapes == openingEscapes) return i + 1;
                escapes = 0;
            }
            throw new IllegalArgumentException("unclosed sensitive value");
        }
        if (quoteAt != start) throw new IllegalArgumentException("ambiguous sensitive value");
        int end = start;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))
                && ",;\"'".indexOf(text.charAt(end)) < 0) end++;
        return end;
    }
}
