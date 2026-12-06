package com.pinpop.petcompanion.api;

import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase.Code;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase.Rejected;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Exact {@code {requestId, text}} body of at most 1 KiB; no query, no unknown field, no encoding. */
final class PetRequestDecoder {
    static final int MAX_BODY_BYTES = 1024;
    private static final Pattern UUID_V4 = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Pattern JSON_TYPE = Pattern.compile("application/json(?:\\s*;\\s*charset=utf-8)?");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private PetRequestDecoder() { }

    static PetInterpretationUseCase.Request decode(HttpServletRequest request) {
        String type = request.getContentType();
        if (request.getQueryString() != null || type == null || !JSON_TYPE.matcher(type.toLowerCase(Locale.ROOT)).matches()
                || request.getHeader("Content-Encoding") != null)
            throw new Rejected(Code.INVALID_REQUEST);
        if (request.getContentLengthLong() > MAX_BODY_BYTES) throw new Rejected(Code.REQUEST_TOO_LARGE);
        byte[] bytes;
        try {
            bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        } catch (IOException unreadable) {
            throw new Rejected(Code.INVALID_REQUEST);
        }
        if (bytes.length > MAX_BODY_BYTES) throw new Rejected(Code.REQUEST_TOO_LARGE);
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode root = JSON.readTree(decoded);
            if (root == null || !root.isObject() || root.size() != 2 || !root.has("requestId") || !root.has("text")) throw invalid();
            JsonNode id = root.get("requestId");
            JsonNode text = root.get("text");
            if (!id.isString() || !UUID_V4.matcher(id.stringValue()).matches() || !text.isString()) throw invalid();
            return new PetInterpretationUseCase.Request(UUID.fromString(id.stringValue()), text.stringValue());
        } catch (Rejected rejected) {
            throw rejected;
        } catch (CharacterCodingException | RuntimeException malformed) {
            throw invalid();
        }
    }

    private static Rejected invalid() { return new Rejected(Code.INVALID_REQUEST); }
}
