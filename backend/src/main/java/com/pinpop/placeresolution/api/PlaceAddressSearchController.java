package com.pinpop.placeresolution.api;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import com.pinpop.placeresolution.application.port.in.PlaceAddressSearchUseCase;
import com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase.Code;
import com.pinpop.placeresolution.application.port.in.ValidatePlaceResolutionUrlUseCase;
import java.nio.charset.StandardCharsets;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;

/** Auth filters run before this bounded decoder; provider admission happens after decoding. */
@RestController
public final class PlaceAddressSearchController {
    private final PlaceAddressSearchUseCase searches;
    private final ValidatePlaceResolutionUrlUseCase urls;
    private final SyncExtractionAdmission admission;
    private final PlaceResolutionRequestBodyReader reader;
    public PlaceAddressSearchController(PlaceAddressSearchUseCase searches,
            ValidatePlaceResolutionUrlUseCase urls, SyncExtractionAdmission admission,
            PlaceResolutionRequestBodyReader reader) {
        this.searches = searches; this.urls = urls; this.admission = admission; this.reader = reader;
    }
    @PostMapping("/api/v2/place-address-searches")
    public WebAsyncTask<ResponseEntity<byte[]>> search(HttpServletRequest request) {
        UUID ownerId = principal();
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        AtomicBoolean cancelled = new AtomicBoolean();
        WebAsyncTask<ResponseEntity<byte[]>> task = new WebAsyncTask<>(8000L,
                () -> process(request, ownerId, deadline, cancelled));
        task.onTimeout(() -> { cancelled.set(true); return problem(Code.KAKAO_TIMED_OUT); });
        task.onError(() -> { cancelled.set(true); return problem(Code.KAKAO_UNAVAILABLE); });
        task.onCompletion(() -> cancelled.set(true));
        return task;
    }
    private ResponseEntity<byte[]> process(HttpServletRequest request, UUID ownerId,
            long deadline, AtomicBoolean cancelled) {
        try {
            admission.earlyCheck();
            if (request.getContentLengthLong() > 4096) return problem(Code.REQUEST_TOO_LARGE);
            if (request.getContentType() == null) return problem(Code.INVALID_INPUT);
            MediaType type = MediaType.parseMediaType(request.getContentType());
            if (!"application".equalsIgnoreCase(type.getType()) || !"json".equalsIgnoreCase(type.getSubtype()))
                return problem(Code.INVALID_INPUT);
            var body = reader.read(request.getInputStream(), request.getContentLengthLong(), 4096,
                    Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
            if (body instanceof PlaceResolutionRequestBodyReader.TooLarge) return problem(Code.REQUEST_TOO_LARGE);
            if (body instanceof PlaceResolutionRequestBodyReader.TimedOut) return problem(Code.KAKAO_TIMED_OUT);
            if (!(body instanceof PlaceResolutionRequestBodyReader.Accepted accepted)) return problem(Code.INVALID_INPUT);
            String normalizedUrl;
            String query;
            try (var parser = PlaceResolutionJson.mapper().tokenStreamFactory().createParser(accepted.bytes())) {
                if (parser.nextToken() == null) return problem(Code.INVALID_INPUT);
                var json = PlaceResolutionJson.mapper().readTree(parser);
                if (parser.nextToken() != null || !json.isObject() || json.size() != 2
                        || !json.has("url") || !json.get("url").isString()
                        || !json.has("address") || !json.get("address").isString()) return problem(Code.INVALID_INPUT);
                var validation = urls.validate(json.get("url").stringValue());
                if (!(validation instanceof ValidatePlaceResolutionUrlUseCase.Accepted valid)) return problem(Code.INVALID_INPUT);
                normalizedUrl = valid.normalizedUrl();
                String rawQuery = json.get("address").stringValue();
                for (int i = 0; i < rawQuery.length(); i++) {
                    char c = rawQuery.charAt(i);
                    if (Character.isHighSurrogate(c)) {
                        if (++i >= rawQuery.length() || !Character.isLowSurrogate(rawQuery.charAt(i))) return problem(Code.INVALID_INPUT);
                    } else if (Character.isLowSurrogate(c)) return problem(Code.INVALID_INPUT);
                }
                if (rawQuery.codePoints().anyMatch(Character::isISOControl)) return problem(Code.INVALID_INPUT);
                query = rawQuery.strip();
                if (query.isBlank() || query.getBytes(StandardCharsets.UTF_8).length > 1024) return problem(Code.INVALID_INPUT);
            } catch (RuntimeException invalid) { return problem(Code.INVALID_INPUT); }
            if (!searches.available()) return problem(Code.SEARCH_DISABLED);
            if (cancelled.get() || System.nanoTime() >= deadline) return problem(Code.KAKAO_TIMED_OUT);
            try (var lease = admission.admit(ownerId, PaidExtractionOperation.MANUAL_PLACE_SEARCH,
                    () -> cancelled.get() || System.nanoTime() >= deadline);
                    var boundary = lease.enterProviderBoundary()) {
                var result = searches.search(new PlaceAddressSearchUseCase.Command(ownerId,
                        normalizedUrl, query, deadline, cancelled::get));
                if (result instanceof PlaceAddressSearchUseCase.Rejected rejected) return problem(rejected.code());
                var encoded = PlaceResolutionJson.serializeBounded(result, 65536);
                if (!(encoded instanceof PlaceResolutionJson.Serialized bytes)) return problem(Code.SEARCH_RESULT_TOO_LARGE);
                return headers(200, MediaType.APPLICATION_JSON).body(bytes.bytes());
            }
        } catch (SyncExtractionAdmissionException rejected) {
            return PlaceResolutionHttpResponses.admissionProblem(rejected);
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            return problem(Code.INVALID_INPUT);
        } catch (RuntimeException failure) {
            return problem(Code.KAKAO_UNAVAILABLE);
        }
    }
    static ResponseEntity<byte[]> problem(Code code) {
        var body = new Problem("https://pinpop.example/problems/place-manual-search", code.title(),
                code.status(), code.name(), code.retryable());
        var encoded = (PlaceResolutionJson.Serialized) PlaceResolutionJson.serializeBounded(body, 1024);
        var builder = headers(code.status(), MediaType.APPLICATION_PROBLEM_JSON);
        if (code == Code.KAKAO_RATE_LIMITED) builder.header("Retry-After", "1");
        return HttpOutcomeResponse.of(builder.body(encoded.bytes()), switch (code) {
            case INVALID_INPUT, REQUEST_TOO_LARGE -> com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.EXCLUDED;
            default -> com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD;
        });
    }
    private static ResponseEntity.BodyBuilder headers(int status, MediaType type) {
        return ResponseEntity.status(status).contentType(type).header("Cache-Control", "private, no-store")
                .header("Pragma", "no-cache").header("X-Content-Type-Options", "nosniff");
    }
    private static UUID principal() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof RequestPrincipal principal)
            return principal.userId();
        throw new IllegalStateException("authenticated search principal missing");
    }
    private record Problem(String type, String title, int status, String code, boolean retryable) { }
}
