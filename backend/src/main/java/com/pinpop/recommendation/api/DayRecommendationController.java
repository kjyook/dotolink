package com.pinpop.recommendation.api;

import com.pinpop.recommendation.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
public final class DayRecommendationController {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final ObjectProvider<DayRecommendationUseCase> useCases;private final RecommendationIdentity identity;
    public DayRecommendationController(ObjectProvider<DayRecommendationUseCase> useCases,RecommendationIdentity identity){this.useCases=useCases;this.identity=identity;}
    @PostMapping("/api/v2/recommendations") public ResponseEntity<byte[]> recommend(HttpServletRequest request,Authentication authentication){
        long deadline=System.nanoTime()+Duration.ofSeconds(75).toNanos();
        try{
            UUID owner=identity.owner(authentication==null?null:authentication.getPrincipal());var service=useCases.getIfAvailable();if(service==null)throw new RecommendationUseCase.Unavailable();
            return response(200,service.recommend(DayRecommendationDecoder.decode(request,owner,deadline)),null);
        }catch(RecommendationUseCase.Rejected denied){return response(429,Map.of("code",denied.code().name(),"retryable",true),denied.retryAfter());}
        catch(RecommendationDecoder.Invalid invalid){return problem(invalid.status,invalid.status==413?"RECOMMENDATION_REQUEST_TOO_LARGE":"RECOMMENDATION_INVALID_REQUEST");}
        catch(RecommendationUseCase.Invalid invalid){return problem(400,"RECOMMENDATION_INVALID_REQUEST");}
        catch(RuntimeException failed){return problem(503,"RECOMMENDATION_UNAVAILABLE");}
    }
    private static ResponseEntity<byte[]> problem(int status,String code){return response(status,Map.of("code",code,"retryable",status==503),null);}
    private static ResponseEntity<byte[]> response(int status,Object value,Integer retry){
        byte[] bytes=JSON.writeValueAsBytes(value);if(bytes.length>262144)throw new RecommendationUseCase.Unavailable();
        var response=ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).header("Cache-Control","private, no-store").header("Vary","Authorization, Cookie");
        if(retry!=null)response.header("Retry-After",Integer.toString(retry));return response.body(bytes);
    }
}
