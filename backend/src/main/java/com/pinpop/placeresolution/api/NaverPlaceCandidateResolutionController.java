package com.pinpop.placeresolution.api;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.paidadmission.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;
import java.util.UUID;

@RestController
public final class NaverPlaceCandidateResolutionController {
    private final java.util.Optional<ResolveNaverPlaceCandidatesUseCase> resolutions;private final PlaceResolutionRequestDecoder decoder;
    private final PlaceResolutionHttpRequestContextFactory contexts;private final SyncExtractionAdmission admission;private final MapPlaceSearchOwnerResolver owners;
    public NaverPlaceCandidateResolutionController(java.util.Optional<ResolveNaverPlaceCandidatesUseCase> resolutions,PlaceResolutionRequestDecoder decoder,PlaceResolutionHttpRequestContextFactory contexts,SyncExtractionAdmission admission,MapPlaceSearchOwnerResolver owners){this.resolutions=resolutions;this.decoder=decoder;this.contexts=contexts;this.admission=admission;this.owners=owners;}
    @PostMapping("/api/v3/place-candidate-resolutions") public WebAsyncTask<ResponseEntity<byte[]>> resolve(HttpServletRequest request,Authentication authentication){
        UUID owner=owners.owner(authentication);String requestId=UUID.randomUUID().toString();var context=contexts.start();
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(context.asyncTimeoutMillis(),()->{
            if(owner==null)return NaverHttp.problem(503,"UNAVAILABLE",false,null);
            var resolution=resolutions.orElse(null);if(resolution==null)return NaverHttp.problem(503,"UNAVAILABLE",false,null);
            try {
                var decoded=decoder.decode(request,context.remainingBudget());
                if(decoded instanceof PlaceResolutionRequestDecoder.Rejected rejected)return PlaceResolutionHttpResponses.problem(rejected.problemCode(),requestId);
                var accepted=(PlaceResolutionRequestDecoder.Accepted)decoded;
                var command=new ResolvePlaceCandidatesCommand(requestId,accepted.rawUrl(),context::isCancelled,context.remainingBudget());
                var unavailable=resolution.preflightUnavailable(owner,command);if(unavailable.isPresent())return response(unavailable.get(),requestId);
                try(var lease=admission.admit(owner,PaidExtractionOperation.NAVER_SOURCE,context::isCancelled);var boundary=lease.enterProviderBoundary()) {return response(resolution.resolveNaver(owner,command),requestId);}
            } catch(SyncExtractionAdmissionException denied){return PlaceResolutionHttpResponses.admissionProblem(denied);}
            catch(RuntimeException failure){return NaverHttp.failure(failure);}
        });
        task.onTimeout(()->{context.cancel();return NaverHttp.problem(504,"REQUEST_DEADLINE_EXCEEDED",true,null);});task.onError(()->{context.cancel();return NaverHttp.problem(503,"UNAVAILABLE",true,null);});task.onCompletion(context::cancel);return task;
    }
    private static ResponseEntity<byte[]> response(ResolveNaverPlaceCandidatesUseCase.Result result,String id){
        if(result instanceof ResolveNaverPlaceCandidatesUseCase.Unavailable unavailable)return NaverHttp.problem(503,"UNAVAILABLE",unavailable.retryable(),null);
        if(result instanceof ResolveNaverPlaceCandidatesUseCase.Rejected rejected)return PlaceResolutionHttpResponses.problem(PlaceResolutionProblemCode.valueOf(rejected.failure().name()),id);
        return NaverHttp.success(((ResolveNaverPlaceCandidatesUseCase.Resolved)result).response(),262144);
    }
}
