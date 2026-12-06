package com.pinpop.myhome.api;

import com.pinpop.myhome.application.port.in.MyHomeCommands;
import com.pinpop.myhome.application.port.in.MyHomeModels;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.UUID;
import java.util.function.Function;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.JsonToken;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class MyHomeRequestDecoder {
    static final int BODY_LIMIT = 8192;
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();
    private MyHomeRequestDecoder() {}
    static final String CATALOG_HEADER = "X-PinPop-Home-Catalog";
    private record Body(JsonNode root, String text) {}
    /** Absent selects the existing v3 contract; only one exact v4 value selects v4. Anything else is 400. */
    static MyHomeModels.CatalogContract contract(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders(CATALOG_HEADER));
        if (values.isEmpty()) return MyHomeModels.CatalogContract.MY_HOME_V3;
        if (values.size() == 1 && MyHomeModels.CatalogContract.MY_HOME_V4.version().equals(values.getFirst()))
            return MyHomeModels.CatalogContract.MY_HOME_V4;
        throw new Invalid(400);
    }
    static MyHomeCommands.Customize customize(HttpServletRequest request, UUID owner) {
        var contract = contract(request);
        return decode(request, body -> {
            var root = body.root(); exact(root, "requestId", "catalogVersion", "expectedRevision", "selection");
            var selection = root.get("selection"); exact(selection, "bodyId", "outfitId", "home");
            var home = selection.get("home"); exact(home, "themeId", "slots");
            var slots = home.get("slots"); exact(slots, "resting", "lighting", "greenery", "shelf", "floor");
            return new MyHomeCommands.Customize(owner, requestId(root), string(root.get("catalogVersion")), exactInteger(body, "expectedRevision"),
                new MyHomeModels.Selection(string(selection.get("bodyId")), optional(selection.get("outfitId")),
                    new MyHomeModels.Home(string(home.get("themeId")), new MyHomeModels.Slots(optional(slots.get("resting")),
                        optional(slots.get("lighting")), optional(slots.get("greenery")), optional(slots.get("shelf")), optional(slots.get("floor"))))),
                contract);
        });
    }
    static MyHomeCommands.Attendance attendance(HttpServletRequest request, UUID owner) {
        var contract = contract(request);
        return decode(request, body -> { exact(body.root(), "requestId"); return new MyHomeCommands.Attendance(owner, requestId(body.root()), contract); });
    }
    static MyHomeCommands.Purchase purchase(HttpServletRequest request, UUID owner) {
        var contract = contract(request);
        return decode(request, body -> {
            var root = body.root(); exact(root, "requestId", "itemId", "catalogVersion", "offerVersion", "expectedPrice");
            return new MyHomeCommands.Purchase(owner, requestId(root), string(root.get("itemId")), string(root.get("catalogVersion")),
                string(root.get("offerVersion")), exactInteger(body, "expectedPrice"), contract);
        });
    }
    static MyHomeCommands.QuestClaim claim(HttpServletRequest request, UUID owner) {
        var contract = contract(request);
        return decode(request, body -> {
            var root = body.root(); exact(root, "requestId", "questId", "periodKey", "economyVersion");
            return new MyHomeCommands.QuestClaim(owner, requestId(root), string(root.get("questId")), string(root.get("periodKey")),
                string(root.get("economyVersion")), contract);
        });
    }
    private static <T> T decode(HttpServletRequest request, Function<Body,T> command) {
        envelope(request);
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
                return command.apply(new Body(root, text));
            }
        } catch (Invalid invalid) { throw invalid; }
        catch (IOException | RuntimeException invalid) { throw new Invalid(400); }
    }
    private static UUID requestId(JsonNode root) {
        String id = string(root.get("requestId"));
        if (!id.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) throw new Invalid(400);
        return UUID.fromString(id);
    }
    static void read(HttpServletRequest request) {
        envelope(request);
        try { if (request.getContentLengthLong() > 0 || request.getInputStream().read() != -1) throw new Invalid(400); }
        catch (IOException invalid) { throw new Invalid(400); }
    }
    private static void envelope(HttpServletRequest request) {
        if (request.getQueryString() != null || request.getHeader("Content-Encoding") != null) throw new Invalid(400);
    }
    private static void exact(JsonNode node, String... fields) {
        if (node == null || !node.isObject() || node.size() != fields.length) throw new Invalid(400);
        for (String field : fields) if (!node.has(field)) throw new Invalid(400);
    }
    private static String string(JsonNode node) {
        if (node == null || !node.isString()) throw new Invalid(400);
        return node.stringValue();
    }
    private static String optional(JsonNode node) { return node.isNull() ? null : string(node); }
    private static long exactInteger(Body body, String name) {
        if (!body.root().get(name).isNumber()) throw new Invalid(400);
        // Preserve the original token: a tree can round fractions or underflow them to zero.
        try (var parser = JSON.tokenStreamFactory().createParser(body.text())) {
            parser.nextToken();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName(); parser.nextToken();
                if (name.equals(field)) {
                    String token = parser.getString(); BigDecimal decimal = new BigDecimal(token);
                    if (token.startsWith("-") && decimal.signum() == 0) throw new Invalid(400);
                    return decimal.longValueExact();
                }
                parser.skipChildren();
            }
            throw new Invalid(400);
        }
    }
    static final class Invalid extends RuntimeException {
        final int status;
        Invalid(int status) { super("Invalid home request"); this.status = status; }
    }
}
