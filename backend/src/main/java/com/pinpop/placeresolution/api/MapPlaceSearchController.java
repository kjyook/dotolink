package com.pinpop.placeresolution.api;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import com.pinpop.placeresolution.application.port.in.MapPlaceSearchUseCase;
import com.pinpop.placeresolution.application.port.in.MapPlaceSearchUseCase.Code;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;

@RestController
public final class MapPlaceSearchController {
    private final MapPlaceSearchUseCase searches;private final MapPlaceSearchOwnerResolver owners;private final PlaceResolutionRequestBodyReader reader;
    public MapPlaceSearchController(MapPlaceSearchUseCase searches,MapPlaceSearchOwnerResolver owners,PlaceResolutionRequestBodyReader reader){this.searches=searches;this.owners=owners;this.reader=reader;}
    @PostMapping("/api/v2/map-place-searches")
    public WebAsyncTask<ResponseEntity<byte[]>> search(HttpServletRequest request,Authentication authentication){
        UUID owner=owners.owner(authentication);long deadline=System.nanoTime()+Duration.ofSeconds(8).toNanos();var cancelled=new AtomicBoolean();
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(8000L,()->process(request,owner,deadline,cancelled));
        task.onTimeout(()->{cancelled.set(true);return problem(Code.MAP_SEARCH_TIMED_OUT,0);});
        task.onError(()->{cancelled.set(true);return problem(Code.MAP_SEARCH_INTERNAL_ERROR,0);});
        task.onCompletion(()->cancelled.set(true));return task;
    }
    private ResponseEntity<byte[]> process(HttpServletRequest request,UUID owner,long deadline,AtomicBoolean cancelled){
        try{
            if(!"/api/v2/map-place-searches".equals(request.getRequestURI())||request.getQueryString()!=null)return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);
            if(!jsonType(request))return problem(Code.MAP_SEARCH_UNSUPPORTED_MEDIA_TYPE,0);
            var read=reader.read(request.getInputStream(),request.getContentLengthLong(),4096,Duration.ofNanos(Math.max(0,deadline-System.nanoTime())));
            if(read instanceof PlaceResolutionRequestBodyReader.TooLarge)return problem(Code.MAP_SEARCH_REQUEST_TOO_LARGE,0);
            if(read instanceof PlaceResolutionRequestBodyReader.TimedOut)return problem(Code.MAP_SEARCH_TIMED_OUT,0);
            if(!(read instanceof PlaceResolutionRequestBodyReader.Accepted accepted))return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);
            String raw;
            try(var parser=PlaceResolutionJson.mapper().tokenStreamFactory().createParser(StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(accepted.bytes())).toString())){
                if(parser.nextToken()==null)return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);
                var root=PlaceResolutionJson.mapper().readTree(parser);
                if(parser.nextToken()!=null||!root.isObject()||root.size()!=1||!root.has("query")||!root.get("query").isString())return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);
                raw=root.get("query").stringValue();
            }
            for(int i=0;i<raw.length();i++){
                char c=raw.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=raw.length()||!Character.isLowSurrogate(raw.charAt(i)))return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);}
                else if(Character.isLowSurrogate(c))return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);
            }
            if(raw.codePoints().anyMatch(Character::isISOControl))return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);
            String query=raw.strip();
            if(query.codePointCount(0,query.length())<2||query.getBytes(StandardCharsets.UTF_8).length>512)return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);
            if(owner==null)return problem(Code.MAP_SEARCH_UNAVAILABLE,0);
            var result=searches.search(new MapPlaceSearchUseCase.Command(owner,query,deadline,cancelled::get));
            if(result instanceof MapPlaceSearchUseCase.Rejected rejection)return rejection.userQuota() ? HttpOutcomeResponse.of(problem(rejection.code(),rejection.retryAfterSeconds()),
                com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.EXCLUDED) : problem(rejection.code(),rejection.retryAfterSeconds());
            var encoded=PlaceResolutionJson.serializeBounded(result,65536);
            if(!(encoded instanceof PlaceResolutionJson.Serialized bytes))return problem(Code.MAP_SEARCH_RESULT_TOO_LARGE,0);
            return headers(200,"application/json").body(bytes.bytes());
        }catch(tools.jackson.core.JacksonException|java.io.IOException|IllegalArgumentException invalid){return problem(Code.MAP_SEARCH_REQUEST_INVALID,0);}
        catch(RuntimeException failure){return problem(Code.MAP_SEARCH_INTERNAL_ERROR,0);}
    }
    private static boolean jsonType(HttpServletRequest request){
        var types=java.util.Collections.list(request.getHeaders("Content-Type"));
        if(types.size()!=1||request.getHeaders("Content-Encoding").hasMoreElements())return false;
        var parts=types.getFirst().split(";",-1);
        return parts.length<=2&&"application/json".equalsIgnoreCase(parts[0].strip())&&(parts.length==1||parts[1].strip().matches("(?i)charset[ \t]*=[ \t]*utf-8"));
    }
    private static ResponseEntity<byte[]> problem(Code code,int retryAfter){
        var body=new Problem("https://pinpop.example/problems/map-place-search","Map place search failed",code.status(),code.name(),code.retryable());
        var encoded=(PlaceResolutionJson.Serialized)PlaceResolutionJson.serializeBounded(body,1024);
        var builder=headers(code.status(),"application/problem+json");if(code.status()==429)builder.header("Retry-After",Integer.toString(Math.max(1,Math.min(3600,retryAfter))));
        return HttpOutcomeResponse.of(builder.body(encoded.bytes()), switch (code) {
            case MAP_SEARCH_REQUEST_INVALID, MAP_SEARCH_REQUEST_TOO_LARGE, MAP_SEARCH_UNSUPPORTED_MEDIA_TYPE
                -> com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.EXCLUDED;
            default -> com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD;
        });
    }
    private static ResponseEntity.BodyBuilder headers(int status,String type){return ResponseEntity.status(status).header("Content-Type",type)
        .header("Cache-Control","private, no-store").header("Pragma","no-cache").header("X-Content-Type-Options","nosniff");}
    private record Problem(String type,String title,int status,String code,boolean retryable){ }
}
