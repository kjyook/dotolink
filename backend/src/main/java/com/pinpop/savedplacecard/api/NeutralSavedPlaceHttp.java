package com.pinpop.savedplacecard.api;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Collections;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;
import tools.jackson.databind.JsonNode;

/** Exact neutral save/comparison boundary. Reuses the feature's bounded body reader and strict JSON codec. */
final class NeutralSavedPlaceHttp {
    private NeutralSavedPlaceHttp() { }
    static boolean sharedEnrichment(HttpServletRequest request){
        var values=Collections.list(request.getHeaders("X-PinPop-Enrichment-Contract"));
        if(values.isEmpty())return false;
        if(values.size()!=1 || !"shared-place-v1".equals(values.getFirst()))throw invalid();
        if(contract(request)!=com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2)
            throw new Rejected(409,"PLACE_CONTRACT_REQUIRED",false);
        return true;
    }
    static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision contract(HttpServletRequest request) {
        var header=com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.parse(
                Collections.list(request.getHeaders(com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NAME)));
        if(header==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.MALFORMED)throw invalid();
        if(!header.negotiated())throw new Rejected(409,"PLACE_CONTRACT_REQUIRED",false);
        return header==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NEUTRAL_V2
                ?com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2
                :com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V1;
    }
    static JsonNode read(HttpServletRequest request,MixedPlaceRequestBodyReader reader,int cap,long deadline)throws java.io.IOException {
        if(request.getQueryString()!=null)throw invalid();var types=Collections.list(request.getHeaders("Content-Type"));
        if(types.size()!=1||request.getHeaders("Content-Encoding").hasMoreElements())throw new Rejected(415,"UNSUPPORTED_MEDIA_TYPE",false);
        var parts=types.getFirst().split(";",-1);
        if(parts.length>2||!"application/json".equalsIgnoreCase(parts[0].strip())||parts.length==2&&!parts[1].strip().matches("(?i)charset[ \\t]*=[ \\t]*utf-8"))throw new Rejected(415,"UNSUPPORTED_MEDIA_TYPE",false);
        var bytes=reader.read(request.getInputStream(),request.getContentLengthLong(),cap,Duration.ofNanos(Math.max(0,deadline-System.nanoTime())));
        if(bytes instanceof MixedPlaceRequestBodyReader.TooLarge)throw new Rejected(413,"REQUEST_TOO_LARGE",false);
        if(bytes instanceof MixedPlaceRequestBodyReader.TimedOut)throw new Rejected(503,"UNAVAILABLE",true);
        if(!(bytes instanceof MixedPlaceRequestBodyReader.Accepted accepted))throw invalid();return SavedPlaceCardRequestDecoder.parseSingleDocument(accepted.bytes());
    }
    static void exact(JsonNode node,String... keys){if(node==null||!node.isObject()||node.size()!=keys.length)throw invalid();for(String key:keys)if(!node.has(key))throw invalid();}
    static String text(JsonNode node,int cap){if(node==null||!node.isString()||node.stringValue().isBlank()||node.stringValue().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>cap)throw invalid();String text=node.stringValue();for(int i=0;i<text.length();i++){char c=text.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=text.length()||!Character.isLowSurrogate(text.charAt(i)))throw invalid();}else if(Character.isLowSurrogate(c)||Character.isISOControl(c))throw invalid();}return text;}
    static UUID uuid(JsonNode node){String value=text(node,36);if(!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw invalid();return UUID.fromString(value);}
    static UUID cardUuid(JsonNode node){String value=text(node,36);if(!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();return UUID.fromString(value);}
    static SaveNaverMapPlaceUseCase.Choice choice(JsonNode value){
        if(value==null||!value.isObject())throw invalid();String kind=text(value.get("kind"),8);
        if("NEW".equals(kind)){exact(value,"kind");return new SaveNaverMapPlaceUseCase.Choice(kind,null,null,0);}
        if(!"EXISTING".equals(kind))throw invalid();exact(value,"kind","placeId","cardId","expectedRevision");var revision=value.get("expectedRevision");
        if(!revision.isIntegralNumber()||!revision.canConvertToLong()||revision.longValue()<1||revision.longValue()>9007199254740991L)throw invalid();
        return new SaveNaverMapPlaceUseCase.Choice(kind,uuid(value.get("placeId")),cardUuid(value.get("cardId")),revision.longValue());
    }
    static ResponseEntity<byte[]> success(Object value,int cap){return success(value, cap, false);}
    static ResponseEntity<byte[]> success(Object value, int cap, boolean tiktok) {
        return success(value, cap, SocialSourceContract.tiktok(tiktok));
    }
    static ResponseEntity<byte[]> success(Object value, int cap, SocialSourceContract contract) {
        byte[] bytes = SavedPlaceCardJson.mapper().writeValueAsBytes(value);
        if (bytes.length > cap) return problem(502, "RESULT_TOO_LARGE", false);
        var response = headers(200, "application/json");
        if (contract.wire() != null) response.header(SocialSourceContract.HEADER, contract.wire());
        return response.body(bytes);
    }
    static ResponseEntity<byte[]> failure(RuntimeException failure){
        if(failure instanceof Rejected r)return problem(r.status,r.code,r.retryable);
        if(failure instanceof SaveNaverMapPlaceUseCase.Rejected r)return problem(switch(r.code()){case REQUEST_INVALID->400;case PLACE_CONTRACT_REQUIRED,IDEMPOTENCY_CONFLICT,SOURCE_INFORMATION_CHANGED,IDENTITY_SELECTION_CHANGED,IDENTITY_CONFLICT,PROOF_EXPIRED,CATEGORY_POLICY_CHANGED->409;case PLACE_DATA_EPOCH_EXPIRED->410;case PROOF_INVALID->422;case PAYLOAD_TOO_LARGE->413;case PLACE_CAPABILITY_UNAVAILABLE,UNAVAILABLE->503;},r.code()==SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED?"SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE":r.code().name(),r.code()==SaveNaverMapPlaceUseCase.Code.UNAVAILABLE);
        if(failure instanceof IllegalArgumentException||failure instanceof tools.jackson.core.JacksonException)return problem(400,"REQUEST_INVALID",false);
        return problem(503,"UNAVAILABLE",true);
    }
    static ResponseEntity<byte[]> problem(int status,String code,boolean retryable){return HttpOutcomeResponse.of(headers(status,"application/problem+json").body(SavedPlaceCardJson.mapper().writeValueAsBytes(new Problem("https://pinpop.example/problems/saved-place-card",code.equals("SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE")?"Saved place information changed":"Saved place card request failed",status,code,retryable))), switch (code) {
        case "REQUEST_INVALID", "PLACE_CONTRACT_REQUIRED", "IDEMPOTENCY_CONFLICT", "SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE",
            "IDENTITY_SELECTION_CHANGED", "IDENTITY_CONFLICT", "PROOF_EXPIRED", "CATEGORY_POLICY_CHANGED",
            "PLACE_DATA_EPOCH_EXPIRED", "PROOF_INVALID", "PAYLOAD_TOO_LARGE", "REQUEST_TOO_LARGE", "UNSUPPORTED_MEDIA_TYPE" -> HttpOutcome.Result.EXCLUDED;
        default -> HttpOutcome.Result.BAD;
    });}
    private static ResponseEntity.BodyBuilder headers(int status,String type){return ResponseEntity.status(status).header("Content-Type",type).header("Cache-Control","private, no-store").header("Pragma","no-cache").header("X-Content-Type-Options","nosniff");}
    static Rejected invalid(){return new Rejected(400,"REQUEST_INVALID",false);}
    static final class Rejected extends RuntimeException {final int status;final String code;final boolean retryable;Rejected(int status,String code,boolean retryable){super("neutral saved request rejected");this.status=status;this.code=code;this.retryable=retryable;}}
    private record Problem(String type,String title,int status,String code,boolean retryable) { }
}
