package com.pinpop.extractionjob.api;

import static com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases.*;
import static com.pinpop.extractionjob.domain.RetentionNotificationPolicy.operatorText;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;

@RestController
public final class RetentionNotificationController {

    private static final int BODY_LIMIT = 2048;
    private static final String BATCHES = "/api/v1/ops/retention-notifications/batches";
    private final ObjectProvider<RetentionNotificationUseCases> service;
    private final Environment environment;

    public RetentionNotificationController(ObjectProvider<RetentionNotificationUseCases> service, Environment environment) {
        this.service = service;
        this.environment = environment;
    }

    @PostMapping("/api/v1/native-retention-notifications/resolve")
    public ResponseEntity<?> resolve(HttpServletRequest request, Authentication auth) {
        return response(auth, 200, () -> {
            UUID install = uuid(header(request, "X-PinPop-Installation-Id"));
            String locator = text(body(request, Set.of("locator")), "locator");
            if (!locator.matches("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]")) throw new IllegalArgumentException();
            var result = available().resolve(owner(auth), install, digest(Base64.getUrlDecoder().decode(locator)));
            return result.destination() == Destination.CARD_DETAIL
                ? Map.of("destination", result.destination().name(), "cardId", result.cardId())
                : Map.of("destination", result.destination().name());
        });
    }

    @PostMapping("/api/v1/ops/retention-notifications/previews")
    public ResponseEntity<?> preview(HttpServletRequest request, Authentication auth) {
        return response(auth, 200, () -> {
            var cases = writable();
            var value = body(request, Set.of("audience", "title", "body"));
            return cases.preview(owner(auth), Audience.valueOf(text(value, "audience")),
                operatorText(text(value, "title"), 40), operatorText(text(value, "body"), 120));
        });
    }

    @PostMapping(BATCHES)
    public ResponseEntity<?> confirm(HttpServletRequest request, Authentication auth) {
        return response(auth, 202, () -> {
            var cases = writable();
            String key = header(request, "Idempotency-Key");
            if (!key.matches("[!-~]{1,128}")) throw new IllegalArgumentException();
            return cases.confirm(owner(auth), uuid(text(body(request, Set.of("previewId")), "previewId")),
                digest(key.getBytes(StandardCharsets.US_ASCII)));
        });
    }

    @GetMapping(BATCHES)
    public ResponseEntity<?> batches(HttpServletRequest request, Authentication auth) {
        return response(auth, 200, () -> {
            if (request.getQueryString() != null || request.getContentLengthLong() > 0) throw new IllegalArgumentException();
            return Map.of("batches", available().batches(owner(auth)));
        });
    }

    private RetentionNotificationUseCases available() {
        var cases = this.service.getIfAvailable();
        if (cases == null) throw new Failure(Problem.UNAVAILABLE);
        return cases;
    }

    private RetentionNotificationUseCases writable() {
        if (!Boolean.TRUE.equals(this.environment.getProperty("pinpop.support.ops-writes-enabled", Boolean.class))) {
            throw new Failure(Problem.UNAVAILABLE);
        }
        return available();
    }

    private static JsonNode body(HttpServletRequest request, Set<String> fields) {
        String contentType = request.getContentType();
        if (request.getQueryString() != null || contentType == null
            || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) throw new IllegalArgumentException();
        try {
            byte[] bytes = request.getInputStream().readNBytes(BODY_LIMIT + 1);
            if (bytes.length == 0 || bytes.length > BODY_LIMIT) throw new IllegalArgumentException();
            var json = ExtractionJobJson.mapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(bytes);
            if (json == null || !json.isObject() || json.size() != fields.size() || fields.stream().anyMatch(key -> !json.has(key))) {
                throw new IllegalArgumentException();
            }
            return json;
        }
        catch (IOException | tools.jackson.core.JacksonException ex) {
            throw new IllegalArgumentException();
        }
    }

    private static String text(JsonNode value, String field) {
        var entry = value.get(field);
        if (entry == null || !entry.isString()) throw new IllegalArgumentException();
        return entry.stringValue();
    }

    private static String header(HttpServletRequest request, String name) {
        var values = Collections.list(request.getHeaders(name));
        if (values.size() != 1) throw new IllegalArgumentException();
        return values.getFirst();
    }

    private static UUID uuid(String value) {
        UUID id = UUID.fromString(value);
        if (!id.toString().equals(value)) throw new IllegalArgumentException();
        return id;
    }

    private static UUID owner(Authentication authentication) {
        return ((RequestPrincipal) authentication.getPrincipal()).userId();
    }

    private static byte[] digest(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static ResponseEntity<?> response(Authentication auth, int success, Supplier<?> operation) {
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof RequestPrincipal)) {
            return error(401, "AUTH_REQUIRED");
        }
        try {
            return ResponseEntity.status(success).cacheControl(CacheControl.noStore()).body(operation.get());
        }
        catch (Failure ex) {
            return error(switch (ex.problem()) {
                case NOT_FOUND -> 404;
                case FORBIDDEN -> 403;
                case CONFLICT -> 409;
                case EXPIRED -> 410;
                case RECIPIENT_COUNT -> 422;
                case UNAVAILABLE -> 503;
            }, ex.problem().name());
        }
        catch (IllegalArgumentException ex) {
            return error(400, "INVALID_REQUEST");
        }
        catch (RuntimeException ex) {
            return error(503, "UNAVAILABLE");
        }
    }

    private static ResponseEntity<?> error(int status, String error) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("code", error));
    }
}
