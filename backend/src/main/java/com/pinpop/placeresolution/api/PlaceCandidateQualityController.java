package com.pinpop.placeresolution.api;

import java.util.UUID;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;

/** Auth and bounded decoding precede paid admission; the quality envelope is serialized before write. */
@RestController
@RequestMapping("/api/v2/place-candidate-resolutions/quality")
public final class PlaceCandidateQualityController {
    private final ResolveQualityPlaceCandidatesUseCase useCase;
    private final PlaceResolutionRequestDecoder decoder;
    private final PlaceResolutionHttpRequestContextFactory contexts;
    private final SyncExtractionAdmission admission;
    public PlaceCandidateQualityController(ResolveQualityPlaceCandidatesUseCase useCase, PlaceResolutionRequestDecoder decoder,
            PlaceResolutionHttpRequestContextFactory contexts, SyncExtractionAdmission admission) {
        this.useCase = useCase; this.decoder = decoder; this.contexts = contexts; this.admission = admission;
    }
    @PostMapping public WebAsyncTask<ResponseEntity<byte[]>> resolve(HttpServletRequest request) {
        UUID owner = ((RequestPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).userId();
        String id = UUID.randomUUID().toString(); var context = contexts.start();
        try { admission.earlyCheck(); }
        catch (SyncExtractionAdmissionException failure) { return new WebAsyncTask<>(() -> PlaceResolutionHttpResponses.admissionProblem(failure)); }
        var task = new WebAsyncTask<ResponseEntity<byte[]>>(context.asyncTimeoutMillis(), () -> {
            try {
                var decoded = decoder.decode(request, context.remainingBudget());
                if (decoded instanceof PlaceResolutionRequestDecoder.Rejected rejected) return PlaceResolutionHttpResponses.problem(rejected.problemCode(), id);
                if (!(decoded instanceof PlaceResolutionRequestDecoder.Accepted accepted)) return PlaceResolutionHttpResponses.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, id);
                var command = new ResolvePlaceCandidatesCommand(id, accepted.rawUrl(), context::isCancelled, context.remainingBudget());
                var unavailable = useCase.preflightUnavailable(owner, command);
                if (unavailable.isPresent()) return response(unavailable.get(), id);
                try (var lease = admission.admit(owner, PaidExtractionOperation.RESOLUTION, context::isCancelled);
                     var boundary = lease.enterProviderBoundary()) {
                    return response(useCase.resolveQuality(owner, command), id);
                }
            } catch (SyncExtractionAdmissionException failure) { return PlaceResolutionHttpResponses.admissionProblem(failure); }
            catch (RuntimeException failure) { context.cancel(); return PlaceResolutionHttpResponses.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, id); }
        });
        task.onTimeout(() -> { context.cancel(); return PlaceResolutionHttpResponses.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, id); });
        task.onError(() -> { context.cancel(); return PlaceResolutionHttpResponses.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, id); });
        task.onCompletion(context::cancel);
        return task;
    }
    private static ResponseEntity<byte[]> response(ResolveQualityPlaceCandidatesUseCase.Result result, String id) {
        if (result instanceof ResolveQualityPlaceCandidatesUseCase.Rejected rejected)
            return PlaceResolutionHttpResponses.problem(PlaceResolutionProblemCode.valueOf(rejected.failure().name()), id);
        return PlaceResolutionHttpResponses.success(((ResolveQualityPlaceCandidatesUseCase.Resolved) result).response(), id);
    }
}
