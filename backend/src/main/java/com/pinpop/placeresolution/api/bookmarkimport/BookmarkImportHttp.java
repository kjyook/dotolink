package com.pinpop.placeresolution.api.bookmarkimport;

import jakarta.servlet.http.HttpServletRequest;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.placeresolution.application.port.in.*;

final class BookmarkImportHttp {
    private static final Pattern HTTP_SCHEME = Pattern.compile("https?://", Pattern.CASE_INSENSITIVE);
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private BookmarkImportHttp() { }
    static JsonNode read(HttpServletRequest request, int cap, long deadline) throws IOException {
        if (request.getQueryString() != null) throw new Invalid(400);
        var types = Collections.list(request.getHeaders("Content-Type"));
        if (types.size() != 1 || request.getHeaders("Content-Encoding").hasMoreElements()
                || !types.getFirst().matches("(?i)application/json(?:\\s*;\\s*charset\\s*=\\s*utf-8)?")) throw new Invalid(415);
        if (request.getContentLengthLong() > cap) throw new Invalid(413);
        var task = new FutureTask<byte[]>(() -> request.getInputStream().readNBytes(cap + 1));
        Thread.ofVirtual().name("bookmark-request-body").start(task);
        byte[] bytes;
        try { bytes = task.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (InterruptedException interrupted) { task.cancel(true); Thread.currentThread().interrupt(); throw new Invalid(503); }
        catch (TimeoutException timeout) { task.cancel(true); throw new Invalid(503); }
        catch (ExecutionException failure) { throw new Invalid(400); }
        if (bytes.length > cap) throw new Invalid(413);
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        var root = JSON.readTree(text); if (root == null || !root.isObject()) throw new Invalid(400); return root;
    }
    static String single(JsonNode root, String field, int cap) {
        if (root.size() != 1 || !root.path(field).isString()) throw new Invalid(400);
        String value=root.path(field).stringValue();
        if(value.isBlank()||value.getBytes(StandardCharsets.UTF_8).length>cap)throw new Invalid(400);
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))throw new Invalid(400);}else if(Character.isLowSurrogate(c)||Character.isISOControl(c))throw new Invalid(400);}
        return value;
    }
    static String previewUrl(JsonNode root) {
        if (root.size() != 1 || !root.path("url").isString()) throw new Invalid(400);
        String input = root.path("url").stringValue();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(input)
                || input.chars().anyMatch(c -> Character.isISOControl(c) && !shareSeparator(c))
                || input.getBytes(StandardCharsets.UTF_8).length > 8192) throw new Invalid(400);
        if (input.length() > 2048) throw invalidUrl();

        var scheme = HTTP_SCHEME.matcher(input);
        if (!scheme.find()) throw invalidUrl();
        int start = scheme.start();
        int end = scheme.end();
        if (scheme.find() || !input.startsWith("https://", start)
                || (start > 0 && !shareSeparator(input.charAt(start - 1)))) throw invalidUrl();
        while (end < input.length() && !shareSeparator(input.charAt(end))) end++;
        return input.substring(start, end);
    }

    private static boolean shareSeparator(int c) {
        return c == '\t' || c == '\n' || c == '\r' || c == ' ' || c == 0x00a0 || c == 0x1680
                || (c >= 0x2000 && c <= 0x200a) || c == 0x2028 || c == 0x2029
                || c == 0x202f || c == 0x205f || c == 0x3000;
    }

    private static NaverBookmarkImportUseCase.Rejected invalidUrl() {
        return new NaverBookmarkImportUseCase.Rejected(NaverBookmarkImportUseCase.Code.INVALID_URL);
    }
    static ResponseEntity<byte[]> ok(Object value, int cap) {
        var output = new ByteArrayOutputStream();
        try {
            JSON.writeValue(new OutputStream() {
                public void write(int value) { if (output.size() >= cap) throw new Invalid(502); output.write(value); }
                public void write(byte[] bytes, int offset, int count) { if (count > cap - output.size()) throw new Invalid(502); output.write(bytes, offset, count); }
            }, value);
            return headers(200, "application/json").body(output.toByteArray());
        } catch (RuntimeException failure) { return problem(502, "RESULT_TOO_LARGE", 0); }
    }
    static ResponseEntity<byte[]> failure(Exception failure) {
        if (failure instanceof Invalid invalid) return problem(invalid.status, invalid.status == 413 ? "REQUEST_TOO_LARGE" : "REQUEST_INVALID", 0);
        if (failure instanceof NaverBookmarkImportUseCase.Rejected r) return problem(switch (r.code()) {
            case REQUEST_INVALID, INVALID_URL, UNSUPPORTED_SOURCE, TOKEN_INVALID -> 400;
            case IMPORT_ACCESS_DENIED -> 403; case SNAPSHOT_EXPIRED -> 410;
            case LIST_LIMIT_EXCEEDED -> 422; case RATE_LIMITED -> 429;
            case EPOCH_CHANGED -> 409; case PAYLOAD_TOO_LARGE -> 413;
            default -> 503;
        }, r.code().name(), r.retryAfterSeconds());
        if (failure instanceof NeutralPlaceAccessUseCase.Rejected r) return problem(
                r.code() == NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED ? 409 : 503, r.code().name(), 0);
        if (failure instanceof NaverSelectionProofUseCase.Rejected r) return problem(
                r.code() == NaverSelectionProofUseCase.Code.UNAVAILABLE ? 503 : 409, r.code().name(), 0);
        if (failure instanceof IllegalArgumentException || failure instanceof tools.jackson.core.JacksonException || failure instanceof IOException)
            return problem(400, "REQUEST_INVALID", 0);
        return problem(503, "PROVIDER_UNAVAILABLE", 0);
    }
    static ResponseEntity<byte[]> problem(int status, String code, int retryAfter) {
        var headers = headers(status, "application/problem+json");
        if (retryAfter > 0) headers.header("Retry-After", Integer.toString(retryAfter));
        return headers.body(JSON.writeValueAsBytes(Map.of("status", status, "code", code, "retryable", status >= 500 || status == 429)));
    }
    private static ResponseEntity.BodyBuilder headers(int status, String type) {
        return ResponseEntity.status(status).header("Content-Type", type).header("Cache-Control", "private, no-store")
                .header("Referrer-Policy", "no-referrer").header("X-Content-Type-Options", "nosniff");
    }
    private static final class Invalid extends RuntimeException {
        final int status;
        Invalid(int status) { super("bookmark request rejected"); this.status = status; }
    }
}
