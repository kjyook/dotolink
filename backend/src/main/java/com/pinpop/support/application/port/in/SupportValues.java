package com.pinpop.support.application.port.in;

import static com.pinpop.support.application.port.in.SupportUseCases.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Pure input-value normalization and the feature's version-one idempotency fingerprint. */
public final class SupportValues {
    private static final String UUID4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final Pattern EDGE = Pattern.compile("^[\\x{0009}-\\x{000D}\\x{0020}\\x{00A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}]+|[\\x{0009}-\\x{000D}\\x{0020}\\x{00A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}]+$");
    private SupportValues() {}
    public static void validateKey(String value) {
        if (value == null || !value.matches("support-v1\\.[0-9]{13}\\." + UUID4)) throw new Failure(Code.INVALID_IDEMPOTENCY_KEY, Field.IDEMPOTENCY_KEY);
    }
    public enum KeyTime { NEW, REPLAY, INVALID, EXPIRED }
    public static KeyTime keyTime(Key key,java.time.Instant now,boolean receipt) {
        if(!key.issuedAt().plusSeconds(86400).isAfter(now)) return KeyTime.EXPIRED;
        if(receipt) return KeyTime.REPLAY;
        if(key.issuedAt().isAfter(now.plusSeconds(120))) return KeyTime.INVALID;
        return key.issuedAt().isBefore(now.minusSeconds(600))?KeyTime.EXPIRED:KeyTime.NEW;
    }
    public static UUID id(String value) {
        if (value == null || !value.matches(UUID4)) throw new Failure(Code.INVALID_REQUEST);
        return UUID.fromString(value);
    }
    public static boolean version(String value) { return value == null || value.matches("[A-Za-z0-9._+-]{1,40}"); }
    public static void scalar(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) throw new Failure(Code.INVALID_REQUEST);
            } else if (Character.isLowSurrogate(c)) throw new Failure(Code.INVALID_REQUEST);
        }
    }
    public static String text(String value, Field field, int limit) {
        if (value == null) throw new Failure(Code.INVALID_REQUEST, field);
        scalar(value); String normalized = EDGE.matcher(value.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("");
        int count = normalized.codePointCount(0, normalized.length());
        if (count < 1 || count > limit) throw new Failure(Code.INVALID_REQUEST, field);
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if ((c <= 31 || c >= 127 && c <= 159) && !(field == Field.BODY && (c == '\n' || c == '\t'))
                    || field == Field.TITLE && (c == 0x2028 || c == 0x2029)) throw new Failure(Code.INVALID_REQUEST, field);
        }
        return normalized;
    }
    public static String canonical(Create request) {
        var fields = base(); fields.put("category", request.category().name()); fields.put("title", request.title()); fields.put("body", request.body());
        var d = request.diagnostics();
        if (d == null) fields.put("diagnostics", null);
        else {
            var data = new LinkedHashMap<String, Object>(); data.put("platform", d.platform().name()); data.put("appVersion", d.appVersion());
            data.put("buildVersion", d.buildVersion()); data.put("osMajor", d.osMajor()); data.put("screen", d.screen().name()); fields.put("diagnostics", data);
        }
        return json(fields);
    }
    public static String canonical(ReplyWrite request) { var fields = base(); fields.put("body", request.body()); return json(fields); }
    public static String canonicalEmpty() { return "{\"schemaVersion\":1}"; }
    public static byte[] fingerprint(String canonical) {
        try { return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    private static LinkedHashMap<String, Object> base() { var fields = new LinkedHashMap<String, Object>(); fields.put("schemaVersion", 1); return fields; }
    private static String json(Map<String, Object> fields) {
        var out = new StringBuilder("{"); boolean first = true;
        for (var field : fields.entrySet()) {
            if (!first) out.append(','); first = false; quote(out, field.getKey()); out.append(':'); Object value = field.getValue();
            if (value == null) out.append("null"); else if (value instanceof String text) quote(out, text);
            else if (value instanceof Map<?, ?> map) {
                var nested = new LinkedHashMap<String, Object>(); map.forEach((key, member) -> nested.put((String) key, member)); out.append(json(nested));
            } else out.append(value);
        }
        return out.append('}').toString();
    }
    private static void quote(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\""); case '\\' -> out.append("\\\\"); case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r"); case '\t' -> out.append("\\t"); case '\b' -> out.append("\\b"); case '\f' -> out.append("\\f");
                default -> { if (c < 32) out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c)); else out.append(c); }
            }
        }
        out.append('"');
    }
}
