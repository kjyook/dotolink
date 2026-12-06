package com.pinpop.placeresolution.api;

import com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;

@RestController
public final class NaverMapPlaceSearchController {
    private final NaverMapPlaceSearchUseCase searches;private final MapPlaceSearchOwnerResolver owners;private final PlaceResolutionRequestBodyReader reader;
    public NaverMapPlaceSearchController(NaverMapPlaceSearchUseCase searches,MapPlaceSearchOwnerResolver owners,PlaceResolutionRequestBodyReader reader){this.searches=searches;this.owners=owners;this.reader=reader;}
    @PostMapping("/api/v3/map-place-searches")
    public WebAsyncTask<ResponseEntity<byte[]>> search(HttpServletRequest request,Authentication authentication) {
        UUID owner=owners.owner(authentication);long deadline=System.nanoTime()+8_000_000_000L;var cancelled=new AtomicBoolean();
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(8000L,()->process(request,owner,deadline,cancelled));
        task.onTimeout(()->{cancelled.set(true);return NaverHttp.problem(504,"SEARCH_TIMED_OUT",true,null);});
        task.onError(()->{cancelled.set(true);return NaverHttp.problem(500,"INTERNAL_ERROR",false,null);});task.onCompletion(()->cancelled.set(true));return task;
    }
    private ResponseEntity<byte[]> process(HttpServletRequest request,UUID owner,long deadline,AtomicBoolean cancelled) {
        try {
            if(owner==null)return NaverHttp.problem(503,"SEARCH_UNAVAILABLE",true,null);
            var body=NaverHttp.read(request,reader,4096,deadline);NaverHttp.exact(body,"query");
            String query=NaverHttp.text(body.get("query"),512).strip();
            var result=searches.search(new NaverMapPlaceSearchUseCase.Command(owner,query,deadline,cancelled::get));
            if(result instanceof NaverMapPlaceSearchUseCase.ProviderRejected rejected) {
                var problem=rejected.problem();return NaverHttp.problem(switch(problem.code()){case PLACE_PROVIDER_REQUEST_FAILED->502;case PLACE_PROVIDER_UNAVAILABLE->503;case PLACE_PROVIDER_TIMEOUT->504;},problem.code().name(),problem.retryable(),problem.diagnostic());
            }
            if(result instanceof NaverMapPlaceSearchUseCase.Rejected rejected)return NaverHttp.searchProblem(rejected);
            if(cancelled.get()||deadline-System.nanoTime()<=0)return NaverHttp.problem(504,"SEARCH_TIMED_OUT",true,null);
            return NaverHttp.success(result,131072);
        }catch(java.io.IOException invalid){return NaverHttp.problem(400,"REQUEST_INVALID",false,null);}catch(RuntimeException failure){return NaverHttp.failure(failure);}
    }
}
