package com.pinpop.myhome.api;

import com.pinpop.myhome.application.port.in.PlaygroundRankingUseCase;
import com.pinpop.myhome.application.port.in.PlaygroundUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Strict playground request decoding: exact fields, bounded bodies, canonical identifiers. */
final class PlaygroundRequestDecoder {
    static final int BODY_LIMIT = 8192;
    static final int FINISH_BODY_LIMIT = 32768;
    private static final String UUID_PATTERN = "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String UUID_V4_PATTERN = "(?i)[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

    private PlaygroundRequestDecoder() {}

    record OddEven(UUID requestId, UUID chainId, Integer stake, String guess) {}
    record Finish(UUID requestId, List<PlaygroundUseCase.Move> moves) {}

    static UUID requestOnly(HttpServletRequest request) {
        var root = body(request, BODY_LIMIT);
        exact(root, "requestId");
        return requestId(root);
    }

    static Finish finish(HttpServletRequest request) {
        var root = body(request, FINISH_BODY_LIMIT);
        exact(root, "requestId", "moves");
        var moves = root.get("moves");
        if (!moves.isArray() || moves.size() > 800) throw new Invalid(400);
        var result = new ArrayList<PlaygroundUseCase.Move>(moves.size());
        for (var move : moves) {
            if (!move.isArray() || move.size() != 6) throw new Invalid(400);
            long board = integer(move.get(0), Integer.MIN_VALUE, 0xffff_ffffL);
            int[] values = new int[5];
            for (int i = 1; i < 6; i++) values[i - 1] = (int) integer(move.get(i), Integer.MIN_VALUE, Integer.MAX_VALUE);
            result.add(new PlaygroundUseCase.Move(board, values[0], values[1], values[2], values[3], values[4]));
        }
        return new Finish(requestId(root), List.copyOf(result));
    }

    static OddEven oddEven(HttpServletRequest request) {
        var root = body(request, BODY_LIMIT);
        if (root.has("chainId")) {
            exact(root, "requestId", "chainId", "guess");
            return new OddEven(requestId(root), uuid(string(root.get("chainId"))), null, guess(root));
        }
        exact(root, "requestId", "stake", "guess");
        int stake = (int) integer(root.get("stake"), 0, 1000);
        if (stake != 5 && stake != 10 && stake != 20) throw new Invalid(400);
        return new OddEven(requestId(root), null, stake, guess(root));
    }

    static boolean settings(HttpServletRequest request) {
        var root = body(request, BODY_LIMIT);
        exact(root, "rankingVisible");
        if (!root.get("rankingVisible").isBoolean()) throw new Invalid(400);
        return root.get("rankingVisible").booleanValue();
    }

    /** Body-less request: no query, no encoding, no content. */
    static void empty(HttpServletRequest request) {
        if (request.getQueryString() != null || request.getHeader("Content-Encoding") != null) throw new Invalid(400);
        try { if (request.getContentLengthLong() > 0 || request.getInputStream().read() != -1) throw new Invalid(400); }
        catch (IOException invalid) { throw new Invalid(400); }
    }

    static PlaygroundRankingUseCase.Board board(HttpServletRequest request) {
        if (request.getHeader("Content-Encoding") != null) throw new Invalid(400);
        String query = request.getQueryString();
        if (query == null || !query.matches("board=(LEAGUE|TEN_WEEK|TEN_LAST_WEEK|TEN_ALL_TIME|RICH_WEEK|RICH_TOTAL)")) throw new Invalid(400);
        try { if (request.getContentLengthLong() > 0 || request.getInputStream().read() != -1) throw new Invalid(400); }
        catch (IOException invalid) { throw new Invalid(400); }
        return PlaygroundRankingUseCase.Board.valueOf(query.substring("board=".length()));
    }

    static UUID uuid(String value) {
        if (value == null || !value.matches(UUID_PATTERN)) throw new Invalid(400);
        return UUID.fromString(value);
    }

    static LocalDate weekKey(String value) {
        try {
            if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2}")) throw new Invalid(400);
            var date = LocalDate.parse(value);
            if (date.getDayOfWeek() != DayOfWeek.MONDAY) throw new Invalid(400);
            return date;
        } catch (DateTimeParseException invalid) { throw new Invalid(400); }
    }

    private static String guess(JsonNode root) {
        String guess = string(root.get("guess"));
        if (!guess.equals("ODD") && !guess.equals("EVEN")) throw new Invalid(400);
        return guess;
    }

    private static JsonNode body(HttpServletRequest request, int limit) {
        if (request.getQueryString() != null || request.getHeader("Content-Encoding") != null) throw new Invalid(400);
        var media = Collections.list(request.getHeaders("Content-Type"));
        if (media.size() != 1 || !media.getFirst().matches("(?i)application/json(?:[ \\t]*;[ \\t]*charset[ \\t]*=[ \\t]*utf-8)?")) throw new Invalid(400);
        if (request.getContentLengthLong() > limit) throw new Invalid(413);
        try {
            byte[] bytes = request.getInputStream().readNBytes(limit + 1);
            if (bytes.length > limit) throw new Invalid(413);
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

    /** Integral JSON numbers only (no fractions, exponents that leave a fraction, or -0). */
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
        Invalid(int status) { super("Invalid playground request"); this.status = status; }
    }
}
