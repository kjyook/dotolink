package com.pinpop.community.api;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Strict community request decoding: exact fields and query keys, 8 KiB bodies, canonical identifiers. */
final class CommunityRequestDecoder {
    static final int BODY_LIMIT = 8192;
    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String UUID_V4_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

    private CommunityRequestDecoder() {}

    record Create(UUID requestId, String topic, String body, List<UUID> cardIds) { }
    record Update(long expectedRevision, String topic, String body) { }

    static Create create(HttpServletRequest request) {
        var root = body(request);
        exact(root, "requestId", "topic", "body", "cardIds");
        var cards = root.get("cardIds");
        if (cards == null || !cards.isArray() || cards.size() > 5) throw new Invalid(400); // R1: places are optional (0–5)
        var ids = new ArrayList<UUID>(cards.size());
        for (var card : cards) ids.add(uuid(string(card)));
        return new Create(requestId(root), string(root.get("topic")), string(root.get("body")), List.copyOf(ids));
    }

    static Update update(HttpServletRequest request) {
        var root = body(request);
        exact(root, "expectedRevision", "topic", "body");
        return new Update(integer(root.get("expectedRevision"), 1, 9_007_199_254_740_991L), string(root.get("topic")), string(root.get("body")));
    }

    record CommentCreate(UUID requestId, String body) { }
    record CommentUpdate(long expectedRevision, String body) { }
    record Report(String targetKind, UUID postId, UUID commentId, String reason) { }
    record Target(UUID postId, UUID commentId) { }

    record Moderation(String targetKind, UUID targetId, String action) { }

    static Moderation moderation(HttpServletRequest request) {
        var root = body(request);
        exact(root, "targetKind", "targetId", "action");
        return new Moderation(string(root.get("targetKind")), uuid(string(root.get("targetId"))), string(root.get("action")));
    }

    static CommentCreate commentCreate(HttpServletRequest request) {
        var root = body(request);
        exact(root, "requestId", "body");
        return new CommentCreate(requestId(root), string(root.get("body")));
    }

    static CommentUpdate commentUpdate(HttpServletRequest request) {
        var root = body(request);
        exact(root, "expectedRevision", "body");
        return new CommentUpdate(integer(root.get("expectedRevision"), 1, 9_007_199_254_740_991L), string(root.get("body")));
    }

    /** {@code targetKind}, {@code reason} and exactly one of {@code postId} or {@code commentId}. */
    static Report report(HttpServletRequest request) {
        var root = body(request);
        boolean post = root != null && root.has("postId");
        exact(root, "targetKind", "reason", post ? "postId" : "commentId");
        return new Report(string(root.get("targetKind")), post ? uuid(string(root.get("postId"))) : null,
            post ? null : uuid(string(root.get("commentId"))), string(root.get("reason")));
    }

    /** Exactly one of {@code postId} or {@code commentId}. */
    static Target target(HttpServletRequest request) {
        var root = body(request);
        boolean post = root != null && root.has("postId");
        exact(root, post ? "postId" : "commentId");
        return post ? new Target(uuid(string(root.get("postId"))), null) : new Target(null, uuid(string(root.get("commentId"))));
    }

    static UUID requestOnly(HttpServletRequest request) {
        var root = body(request);
        exact(root, "requestId");
        return requestId(root);
    }

    /** Bodiless request: no body, no query. */
    static void empty(HttpServletRequest request) {
        if (request.getQueryString() != null || request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null) throw new Invalid(400);
        try { if (request.getInputStream().read() != -1) throw new Invalid(400); }
        catch (IOException invalid) { throw new Invalid(400); }
    }

    /** Bodiless request whose query keys are a subset of {@code allowed}; each key at most once and non-empty. */
    static Map<String, String> query(HttpServletRequest request, Set<String> allowed) {
        if (request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null) throw new Invalid(400);
        try { if (request.getInputStream().read() != -1) throw new Invalid(400); }
        catch (IOException invalid) { throw new Invalid(400); }
        var result = new LinkedHashMap<String, String>();
        String raw = request.getQueryString();
        if (raw == null) return result;
        if (raw.isEmpty() || raw.length() > 512) throw new Invalid(400);
        for (String pair : raw.split("&", -1)) {
            int eq = pair.indexOf('=');
            if (eq <= 0) throw new Invalid(400);
            String key = pair.substring(0, eq);
            String value;
            try { value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8); }
            catch (IllegalArgumentException invalid) { throw new Invalid(400); }
            if (!allowed.contains(key) || value.isEmpty() || result.putIfAbsent(key, value) != null) throw new Invalid(400);
        }
        return result;
    }

    static UUID uuid(String value) {
        if (value == null || !value.matches(UUID_PATTERN)) throw new Invalid(400);
        return UUID.fromString(value);
    }

    static int position(String value) {
        if (value == null || !value.matches("[0-4]")) throw new Invalid(400);
        return Integer.parseInt(value);
    }

    private static JsonNode body(HttpServletRequest request) {
        if (request.getQueryString() != null || request.getHeader("Content-Encoding") != null) throw new Invalid(400);
        var media = Collections.list(request.getHeaders("Content-Type"));
        if (media.size() != 1 || !media.getFirst().matches("(?i)application/json(?:[ \\t]*;[ \\t]*charset[ \\t]*=[ \\t]*utf-8)?")) throw new Invalid(400);
        if (request.getContentLengthLong() > BODY_LIMIT) throw new Invalid(413);
        try {
            byte[] bytes = request.getInputStream().readNBytes(BODY_LIMIT + 1);
            if (bytes.length > BODY_LIMIT) throw new Invalid(413);
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            try (var parser = JSON.tokenStreamFactory().createParser(text)) {
                if (parser.nextToken() == null) throw new Invalid(400);
                var root = JSON.readTree(parser);
                if (parser.nextToken() != null) throw new Invalid(400);
                return root;
            }
        } catch (Invalid invalid) { throw invalid; }
        catch (IOException | RuntimeException invalid) { throw new Invalid(400); }
    }

    private static UUID requestId(JsonNode root) {
        String id = string(root.get("requestId"));
        if (!id.matches(UUID_V4_PATTERN)) throw new Invalid(400);
        return UUID.fromString(id);
    }

    private static void exact(JsonNode node, String... fields) {
        if (node == null || !node.isObject() || node.size() != fields.length) throw new Invalid(400);
        for (String field : fields) if (!node.has(field)) throw new Invalid(400);
    }

    private static String string(JsonNode node) {
        if (node == null || !node.isString()) throw new Invalid(400);
        return node.stringValue();
    }

    private static long integer(JsonNode node, long min, long max) {
        if (node == null || !node.isIntegralNumber()) throw new Invalid(400);
        BigDecimal value = node.decimalValue();
        long result;
        try { result = value.longValueExact(); } catch (ArithmeticException invalid) { throw new Invalid(400); }
        if (result < min || result > max) throw new Invalid(400);
        return result;
    }

    static final class Invalid extends RuntimeException {
        final int status;
        Invalid(int status) { super("Invalid community request", null, false, false); this.status = status; }
    }
}
