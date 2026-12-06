package com.pinpop.savedplacecard.api;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.MixedPlaceSaveAdmission;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;

@RestController
public final class MixedPlaceCardBatchController {
    private final ObjectProvider<SaveMixedPlaceCardBatchUseCase> useCases;
    private final MixedPlaceSaveAdmission admission = new MixedPlaceSaveAdmission();
    private final MixedPlaceRequestBodyReader reader = new MixedPlaceRequestBodyReader();
    public MixedPlaceCardBatchController(ObjectProvider<SaveMixedPlaceCardBatchUseCase> useCases) { this.useCases=useCases; }
    @PostMapping("/api/v2/saved-place-cards/batch")
    public WebAsyncTask<ResponseEntity<byte[]>> save(HttpServletRequest request, Authentication authentication) {
        long deadline = System.nanoTime() + 8_000_000_000L;
        AtomicBoolean cancelled = new AtomicBoolean();
        var task = new WebAsyncTask<ResponseEntity<byte[]>>(8000L, () -> process(request, authentication, deadline, cancelled));
        task.onTimeout(() -> { cancelled.set(true); return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE); });
        task.onError(() -> { cancelled.set(true); return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE); });
        task.onCompletion(() -> cancelled.set(true));
        return task;
    }
    private ResponseEntity<byte[]> process(HttpServletRequest request, Authentication authentication, long deadline, AtomicBoolean cancelled) {
        if (authentication == null || !(authentication.getPrincipal() instanceof RequestPrincipal principal))
            return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
        try {
            if (request.getContentLengthLong() > 262144) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);
            if (request.getQueryString() != null) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
            if (request.getContentType() == null) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE);
            MediaType type = MediaType.parseMediaType(request.getContentType());
            if (!"application".equalsIgnoreCase(type.getType()) || !"json".equalsIgnoreCase(type.getSubtype()))
                return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE);
            try (var lease = admission.acquire(principal.userId())) {
                var body = reader.read(request.getInputStream(), request.getContentLengthLong(), 262144,
                        Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
                if (body instanceof MixedPlaceRequestBodyReader.TooLarge) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);
                if (body instanceof MixedPlaceRequestBodyReader.TimedOut) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE);
                if (!(body instanceof MixedPlaceRequestBodyReader.Accepted accepted)) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
                var decoded = MixedPlaceCardRequestDecoder.parse(accepted.bytes());
                var useCase = useCases.getIfAvailable();
                if (useCase == null) return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
                var result = useCase.save(new SaveMixedPlaceCardBatchUseCase.Command(principal.userId(), decoded.url(), decoded.proof(),
                        decoded.key(), decoded.selections(), deadline, cancelled::get));
                if (result instanceof SavePlaceCardBatchResult.Saved saved && saved.items().size() == decoded.selections().size())
                    return SavedPlaceCardHttpResponses.success(saved);
                if (result instanceof SavePlaceCardBatchResult.Failed failed) return problem(SavedPlaceCardBatchController.problem(failed.reason()));
                return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE);
            }
        } catch (MixedPlaceSaveAdmission.Rejected rejected) {
            var response = problem(rejected.rateLimited ? SavedPlaceCardProblemCode.SAVED_PLACE_CARD_RATE_LIMITED
                    : SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
            return HttpOutcomeResponse.preserve(ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                    .header("Retry-After", Integer.toString(rejected.retryAfterSeconds)).body(response.getBody()), response);
        } catch (IllegalArgumentException | java.io.IOException invalid) { return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID); }
        catch (RuntimeException failure) { return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE); }
    }
    private static ResponseEntity<byte[]> problem(SavedPlaceCardProblemCode code) { return SavedPlaceCardHttpResponses.problem(code); }
}
