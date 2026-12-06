package com.pinpop.savedplacecard.api;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveMapPlaceUseCase.Code;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public final class MapPlaceSaveController {
    private final ObjectProvider<SaveMapPlaceUseCase> saves;private final MapPlaceSaveOwnerResolver owners;
    public MapPlaceSaveController(ObjectProvider<SaveMapPlaceUseCase> saves,MapPlaceSaveOwnerResolver owners){this.saves=saves;this.owners=owners;}
    @PostMapping("/api/v2/saved-place-cards/from-map")
    public ResponseEntity<byte[]> save(HttpServletRequest request,Authentication authentication){
        try{
            if(!"/api/v2/saved-place-cards/from-map".equals(request.getRequestURI())||request.getQueryString()!=null)return problem(Code.MAP_SAVE_REQUEST_INVALID);
            var keys=java.util.Collections.list(request.getHeaders("Idempotency-Key"));
            if(keys.size()!=1||!keys.getFirst().matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))return problem(Code.MAP_SAVE_REQUEST_INVALID);
            var types=java.util.Collections.list(request.getHeaders("Content-Type"));
            if(types.size()!=1||request.getHeaders("Content-Encoding").hasMoreElements())return problem(Code.MAP_SAVE_UNSUPPORTED_MEDIA_TYPE);
            var parts=types.getFirst().split(";",-1);
            if(parts.length>2||!"application/json".equalsIgnoreCase(parts[0].strip())||(parts.length==2&&!parts[1].strip().matches("(?i)charset[ \t]*=[ \t]*utf-8")))return problem(Code.MAP_SAVE_UNSUPPORTED_MEDIA_TYPE);
            if(request.getContentLengthLong()>36864)return problem(Code.MAP_SAVE_REQUEST_TOO_LARGE);
            byte[] bytes=request.getInputStream().readNBytes(36865);if(bytes.length>36864)return problem(Code.MAP_SAVE_REQUEST_TOO_LARGE);
            String proof;String resultId;
            try(var parser=SavedPlaceCardJson.mapper().tokenStreamFactory().createParser(StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString())){
                if(parser.nextToken()==null)return problem(Code.MAP_SAVE_REQUEST_INVALID);
                var root=SavedPlaceCardJson.mapper().readTree(parser);
                if(parser.nextToken()!=null||!root.isObject()||root.size()!=2||!root.has("selectionProof")||!root.has("resultId")
                    ||!root.get("selectionProof").isString()||!root.get("resultId").isString())return problem(Code.MAP_SAVE_REQUEST_INVALID);
                proof=root.get("selectionProof").stringValue();resultId=root.get("resultId").stringValue();
            }
            var owner=owners.owner(authentication);var service=saves.getIfAvailable();
            if(owner==null||service==null)return problem(Code.MAP_SAVE_UNAVAILABLE);
            var result=service.saveMap(new SaveMapPlaceUseCase.Command(owner,proof,resultId,keys.getFirst()));
            if(result instanceof SaveMapPlaceUseCase.Failed rejection)return problem(rejection.code());
            var saved=(SaveMapPlaceUseCase.Saved)result;
            return headers(200,"application/json").body(SavedPlaceCardJson.mapper().writeValueAsBytes(new Success("pinpop-map-place-save.v1",saved.cardId(),saved.outcome())));
        }catch(tools.jackson.core.JacksonException|java.io.IOException|IllegalArgumentException invalid){return problem(Code.MAP_SAVE_REQUEST_INVALID);}
        catch(RuntimeException failure){return problem(Code.MAP_SAVE_INTERNAL_ERROR);}
    }
    private static ResponseEntity<byte[]> problem(Code code){return HttpOutcomeResponse.of(headers(code.status(),"application/problem+json").body(SavedPlaceCardJson.mapper()
        .writeValueAsBytes(new Problem("https://pinpop.example/problems/map-place-save","Map place save failed",code.status(),code.name(),code.retryable()))), code.status() >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);}
    private static ResponseEntity.BodyBuilder headers(int status,String type){return ResponseEntity.status(status).header("Content-Type",type)
        .header("Cache-Control","private, no-store").header("Pragma","no-cache").header("X-Content-Type-Options","nosniff");}
    private record Success(String schemaVersion,java.util.UUID cardId,com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult.Outcome outcome){ }
    private record Problem(String type,String title,int status,String code,boolean retryable){ }
}
