package com.pinpop.savedplacecard.api;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.CompareSourceInformationUseCase;
import com.pinpop.savedplacecard.application.service.MixedPlaceSaveAdmission;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;
import tools.jackson.databind.json.JsonMapper;

@RestController
public final class SourceInformationComparisonController {
    private static final Logger LOGGER = LoggerFactory.getLogger(SourceInformationComparisonController.class);
    private final ObjectProvider<CompareSourceInformationUseCase> useCases;
    // Deliberately a separate quota from saves and searches.
    private final MixedPlaceSaveAdmission admission = new MixedPlaceSaveAdmission();
    private final MixedPlaceRequestBodyReader reader = new MixedPlaceRequestBodyReader();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    public SourceInformationComparisonController(ObjectProvider<CompareSourceInformationUseCase> useCases) { this.useCases=useCases; }
    @PostMapping("/api/v2/saved-place-cards/source-information-comparisons")
    public WebAsyncTask<ResponseEntity<byte[]>> compare(HttpServletRequest request, Authentication authentication) {
        long deadline = System.nanoTime() + 8_000_000_000L;
        var cancelled = new AtomicBoolean();
        var task = new WebAsyncTask<ResponseEntity<byte[]>>(8000L, () -> process(request, authentication, deadline, cancelled));
        task.onTimeout(() -> { cancelled.set(true); LOGGER.warn("source_information_comparison outcome=REJECTED reason=TIMEOUT"); return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE); });
        task.onError(() -> { cancelled.set(true); LOGGER.warn("source_information_comparison outcome=REJECTED reason=ASYNC_ERROR"); return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE); });
        task.onCompletion(() -> cancelled.set(true));
        return task;
    }
    private ResponseEntity<byte[]> process(HttpServletRequest request, Authentication authentication, long deadline, AtomicBoolean cancelled) {
        if (authentication == null || !(authentication.getPrincipal() instanceof RequestPrincipal principal))
            return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
        try {
            if (request.getContentLengthLong() > 196608) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);
            if (request.getQueryString() != null) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
            if (request.getContentType() == null) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE);
            var type = MediaType.parseMediaType(request.getContentType());
            if (!"application".equalsIgnoreCase(type.getType()) || !"json".equalsIgnoreCase(type.getSubtype()))
                return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE);
            try (var lease = admission.acquire(principal.userId())) {
                var body = reader.read(request.getInputStream(), request.getContentLengthLong(), 196608,
                        Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
                if (body instanceof MixedPlaceRequestBodyReader.TooLarge) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);
                if (body instanceof MixedPlaceRequestBodyReader.TimedOut) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
                if (!(body instanceof MixedPlaceRequestBodyReader.Accepted accepted)) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
                var value = SavedPlaceCardRequestDecoder.parseSingleDocument(accepted.bytes());
                if (!value.isObject() || value.size() != 3 || !value.path("url").isString() || !value.path("saveProof").isString()
                        || !SavedPlaceCardRequestDecoder.validProof(value.get("saveProof").stringValue()) || !value.path("selectedCandidateIds").isArray()
                        || value.get("selectedCandidateIds").isEmpty() || value.get("selectedCandidateIds").size() > 10)
                    return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
                var ids = new ArrayList<String>();
                for (var id : value.get("selectedCandidateIds")) {
                    if (!id.isString()) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
                    ids.add(id.stringValue());
                }
                var useCase = useCases.getIfAvailable();
                if (useCase == null) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
                var result = useCase.compare(new CompareSourceInformationUseCase.Command(principal.userId(), value.get("url").stringValue(),
                        value.get("saveProof").stringValue(), ids, deadline, cancelled::get));
                if (result instanceof CompareSourceInformationUseCase.Failed failed) {
                    LOGGER.warn("source_information_comparison outcome=REJECTED reason={} selections={}", failed.reason(), ids.size());
                    return problem(SavedPlaceCardBatchController.problem(failed.reason()));
                }
                if (!(result instanceof CompareSourceInformationUseCase.Compared compared) || compared.items().size() != ids.size())
                    return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
                byte[] bytes;
                try { bytes = JSON.writeValueAsBytes(compared); }
                catch (RuntimeException invalidStoredData) { return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE); }
                if (bytes.length > 262144 || cancelled.get() || System.nanoTime() >= deadline) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
                LOGGER.info("source_information_comparison outcome=COMPARED selections={} conflicts={} response_bytes={}", ids.size(),
                        compared.items().stream().filter(item -> "CHOOSE".equals(item.action())).count(), bytes.length);
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).header("Cache-Control", "private, no-store").header("X-Content-Type-Options", "nosniff").contentLength(bytes.length).body(bytes);
            }
        } catch (MixedPlaceSaveAdmission.Rejected rejected) {
            LOGGER.warn("source_information_comparison outcome=REJECTED reason={}", rejected.rateLimited ? "RATE_LIMITED" : "UNAVAILABLE");
            var response = problem(rejected.rateLimited ? SavedPlaceCardProblemCode.SAVED_PLACE_CARD_RATE_LIMITED : SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
            return HttpOutcomeResponse.preserve(ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders()).header("Retry-After", Integer.toString(rejected.retryAfterSeconds)).body(response.getBody()), response);
        } catch (IllegalArgumentException | java.io.IOException invalid) {
            LOGGER.warn("source_information_comparison outcome=REJECTED reason=REQUEST_INVALID failure={}", invalid.getClass().getSimpleName());
            return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
        }
        catch (RuntimeException unavailable) {
            LOGGER.warn("source_information_comparison outcome=REJECTED reason=UNAVAILABLE failure={}", unavailable.getClass().getSimpleName());
            return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
        }
    }
    private static ResponseEntity<byte[]> problem(SavedPlaceCardProblemCode code) {
        var response = SavedPlaceCardHttpResponses.problem(code);
        return HttpOutcomeResponse.preserve(ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                .headers(headers -> headers.setCacheControl("private, no-store")).body(response.getBody()), response);
    }
}
