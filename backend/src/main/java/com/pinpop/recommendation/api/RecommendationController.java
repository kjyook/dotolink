package com.pinpop.recommendation.api;

import com.pinpop.recommendation.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public final class RecommendationController {
    private final ObjectProvider<RecommendationUseCase> useCases;
    private final RecommendationIdentity identity;
    public RecommendationController(ObjectProvider<RecommendationUseCase> useCases,RecommendationIdentity identity){this.useCases=useCases;this.identity=identity;}
    @GetMapping("/api/v1/recommendation-preferences") public ResponseEntity<?> preference(HttpServletRequest request,Authentication auth){
        return execute(()->{RecommendationDecoder.empty(request);return Map.of("preferenceText",useCase().preference(owner(auth)));});
    }
    @PutMapping("/api/v1/recommendation-preferences") public ResponseEntity<?> preferencePut(HttpServletRequest request,Authentication auth){
        return execute(()->{String text=RecommendationDecoder.preference(request);return Map.of("preferenceText",useCase().preference(owner(auth),text));});
    }
    @PostMapping("/api/v1/recommendations/my-places") public ResponseEntity<?> my(HttpServletRequest request,Authentication auth){return recommend(request,auth,RecommendationUseCase.Scope.MY_PLACES);}
    @PostMapping("/api/v1/recommendations/places") public ResponseEntity<?> all(HttpServletRequest request,Authentication auth){return recommend(request,auth,RecommendationUseCase.Scope.ALL_PLACES);}
    private ResponseEntity<?> recommend(HttpServletRequest request,Authentication auth,RecommendationUseCase.Scope scope){
        long deadline=System.nanoTime()+Duration.ofSeconds(40).toNanos();
        return execute(()->{var input=RecommendationDecoder.recommendation(request,owner(auth),scope,deadline);var result=useCase().recommend(input);
            var body=new LinkedHashMap<String,Object>();body.put("status",result.status());body.put("scope",result.scope());body.put("mode",result.mode());
            if(result.method()!=null)body.put("method",result.method());body.put("items",result.items());return body;});
    }
    private UUID owner(Authentication auth){return identity.owner(auth==null?null:auth.getPrincipal());}
    private RecommendationUseCase useCase(){var service=useCases.getIfAvailable();if(service==null)throw new RecommendationUseCase.Unavailable();return service;}
    private ResponseEntity<?> execute(java.util.function.Supplier<Object> action){
        try{return response(200,action.get());}
        catch(RecommendationUseCase.Rejected failure){return ResponseEntity.status(429).header("Cache-Control","no-store").header("Retry-After",Integer.toString(failure.retryAfter())).body(Map.of("code",failure.code().name(),"retryable",true));}
        catch(RecommendationDecoder.Invalid invalid){return problem(invalid.status,invalid.status==413?"RECOMMENDATION_REQUEST_TOO_LARGE":"RECOMMENDATION_INVALID_REQUEST");}
        catch(RecommendationUseCase.Invalid invalid){return problem(400,"RECOMMENDATION_INVALID_REQUEST");}
        catch(RuntimeException unavailable){return problem(503,"RECOMMENDATION_UNAVAILABLE");}
    }
    private static ResponseEntity<?> problem(int status,String code){return response(status,Map.of("code",code,"retryable",status==503));}
    private static ResponseEntity<?> response(int status,Object body){return ResponseEntity.status(status).header("Cache-Control","no-store").body(body);}
}
