package com.pinpop.placeenrichment.api;

import static com.pinpop.placeenrichment.application.port.in.photorepair.OperatorPhotoRepairUseCase.*;

import com.pinpop.placeenrichment.application.port.in.photorepair.OperatorPhotoRepairUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@ConditionalOnProperty(name = "pinpop.place-photo-repair-ops.enabled", havingValue = "true")
public final class OperatorPhotoRepairController {
    public static final String ROUTE = "/api/v1/ops/place-photo-repairs";
    private static final String KEY_PATTERN =
            "support-v1\\.[0-9]{13}\\.[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final int BODY_BYTES = 16 * 1024;
    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(5).maxStringLength(128).build())
            .build()).build();

    @FunctionalInterface
    public interface Actor { UUID current(); }

    private final ObjectProvider<OperatorPhotoRepairUseCase> services;
    private final Actor principal;

    public OperatorPhotoRepairController(ObjectProvider<OperatorPhotoRepairUseCase> services, Actor principal) {
        this.services = services;
        this.principal = principal;
    }

    @GetMapping(ROUTE)
    public ResponseEntity<?> list(HttpServletRequest request) {
        var actor = actor();
        var service = service();
        var raw = request.getQueryString();
        if (raw != null && !raw.matches("cursor=" + UUID_PATTERN)) throw invalid();
        return response(200, service.list(actor, raw == null ? null : UUID.fromString(raw.substring(7))));
    }

    @PostMapping(ROUTE)
    public ResponseEntity<?> submit(HttpServletRequest request) {
        var actor = actor();
        var service = service();
        var keys = Collections.list(request.getHeaders("Idempotency-Key"));
        if (keys.size() != 1 || !keys.getFirst().matches(KEY_PATTERN))
            throw new WireFailure(400, "INVALID_IDEMPOTENCY_KEY");
        var body = body(request);
        if (!exact(body, "selections") || !body.get("selections").isArray()
                || body.get("selections").isEmpty() || body.get("selections").size() > PAGE_SIZE)
            throw invalid();
        var selections = new ArrayList<Selection>();
        var ids = new HashSet<UUID>();
        for (var item : body.get("selections")) {
            if (!exact(item, "publicPlaceId", "selectionVersion")) throw invalid();
            var rawId = text(item, "publicPlaceId");
            var version = text(item, "selectionVersion");
            if (!rawId.matches(UUID_PATTERN) || !version.matches("[0-9a-f]{64}")) throw invalid();
            var id = UUID.fromString(rawId);
            if (!ids.add(id)) throw invalid();
            selections.add(new Selection(id, version));
        }
        return response(200, Map.of("items", service.submit(actor, keys.getFirst(), selections).stream()
                .map(result -> new Outcome(result.publicPlaceId(), result.status(), result.reason(),
                        result.retryAt() == null ? null : result.retryAt().toString())).toList()));
    }

    private OperatorPhotoRepairUseCase service() {
        var service = services.getIfAvailable();
        if (service == null) throw new WireFailure(404, "NOT_FOUND");
        return service;
    }

    private UUID actor() {
        UUID actor = principal.current();
        if (actor == null) throw new WireFailure(401, "AUTH_ACCESS_MISSING");
        return actor;
    }

    private static JsonNode body(HttpServletRequest request) {
        var types = Collections.list(request.getHeaders("Content-Type"));
        if (request.getQueryString() != null || request.getHeader("Content-Encoding") != null
                || types.size() != 1 || !types.getFirst().matches("(?i)application/json(?:; ?charset=utf-8)?")
                || request.getContentLengthLong() > BODY_BYTES) throw invalid();
        try {
            byte[] bytes = request.getInputStream().readNBytes(BODY_BYTES + 1);
            if (bytes.length > BODY_BYTES) throw invalid();
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            try (var parser = JSON.createParser(text)) {
                var node = JSON.readTree(parser);
                if (node == null || parser.nextToken() != null) throw invalid();
                return node;
            }
        } catch (WireFailure rejected) {
            throw rejected;
        } catch (IOException | RuntimeException failure) {
            throw invalid();
        }
    }

    private static boolean exact(JsonNode node, String... fields) {
        return node.isObject() && Set.copyOf(node.propertyNames()).equals(Set.of(fields));
    }

    private static String text(JsonNode node, String field) {
        var value = node.get(field);
        if (!value.isTextual()) throw invalid();
        return value.asText();
    }

    private static WireFailure invalid() { return new WireFailure(400, "INVALID_REQUEST"); }

    private static final class WireFailure extends RuntimeException {
        private final int status;
        private final String code;

        WireFailure(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }
    }

    private record Outcome(UUID publicPlaceId, String status, Reason reason, String retryAt) { }
    private record Problem(int schemaVersion, String code, String field) { }

    @ExceptionHandler(WireFailure.class)
    public ResponseEntity<?> wireFailure(WireFailure failure) {
        return response(failure.status, new Problem(1, failure.code, null));
    }

    @ExceptionHandler(Rejected.class)
    public ResponseEntity<?> rejected(Rejected failure) {
        return switch (failure.failure()) {
            case FORBIDDEN -> response(403, new Problem(1, "OPERATOR_FORBIDDEN", null));
            case NOT_READY -> response(404, new Problem(1, "NOT_FOUND", null));
            case INVALID_KEY -> response(400, new Problem(1, "INVALID_IDEMPOTENCY_KEY", null));
            case KEY_CONFLICT -> response(409, new Problem(1, "IDEMPOTENCY_CONFLICT", null));
            case KEY_EXPIRED -> response(409, new Problem(1, "IDEMPOTENCY_EXPIRED", null));
            case UNAVAILABLE -> response(503, new Problem(1, "TEMPORARILY_UNAVAILABLE", null));
        };
    }

    private static ResponseEntity<?> response(int status, Object body) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store")
                .header("Referrer-Policy", "no-referrer").body(body);
    }
}
