package com.pinpop.placeresolution.api;

import com.pinpop.placeresolution.application.port.in.NaverCandidateAuthorityUseCase;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceProviderDiagnostic;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/** Shared strict v3 JSON boundary. Application services never see an HTTP request or provider body. */
final class NaverHttp {
    private NaverHttp() { }
    static JsonNode read(HttpServletRequest request,PlaceResolutionRequestBodyReader reader,int cap,long deadline) throws java.io.IOException {
        var contracts=Collections.list(request.getHeaders("X-PinPop-Place-Contract"));
        // Keep the transport grammar local to this inbound boundary; do not import another feature's reader port.
        for(String value:contracts)if(value==null||value.isEmpty()||!value.matches("[A-Za-z0-9-]+(?:[ \t]*,[ \t]*[A-Za-z0-9-]+)*"))throw invalid();
        if(contracts.size()!=1||!"neutral-v2".equals(contracts.getFirst()))throw new Rejected(409,"PLACE_CONTRACT_REQUIRED",false);
        if(request.getQueryString()!=null)throw new Rejected(400,"REQUEST_INVALID",false);
        var types=Collections.list(request.getHeaders("Content-Type"));
        if(types.size()!=1||request.getHeaders("Content-Encoding").hasMoreElements())throw new Rejected(415,"UNSUPPORTED_MEDIA_TYPE",false);
        var parts=types.getFirst().split(";",-1);
        if(parts.length>2||!"application/json".equalsIgnoreCase(parts[0].strip())||parts.length==2&&!parts[1].strip().matches("(?i)charset[ \\t]*=[ \\t]*utf-8"))throw new Rejected(415,"UNSUPPORTED_MEDIA_TYPE",false);
        if(request.getContentLengthLong()>cap)throw new Rejected(413,"REQUEST_TOO_LARGE",false);
        var result=reader.read(request.getInputStream(),request.getContentLengthLong(),cap,Duration.ofNanos(Math.max(0,deadline-System.nanoTime())));
        if(result instanceof PlaceResolutionRequestBodyReader.TooLarge)throw new Rejected(413,"REQUEST_TOO_LARGE",false);
        if(result instanceof PlaceResolutionRequestBodyReader.TimedOut)throw new Rejected(503,"UNAVAILABLE",true);
        if(!(result instanceof PlaceResolutionRequestBodyReader.Accepted accepted))throw new Rejected(400,"REQUEST_INVALID",false);
        String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(accepted.bytes())).toString();
        try(var parser=PlaceResolutionJson.mapper().tokenStreamFactory().createParser(text)) {
            if(parser.nextToken()==null)throw invalid();var root=PlaceResolutionJson.mapper().readTree(parser);
            if(parser.nextToken()!=null||!root.isObject())throw invalid();return root;
        }
    }
    static void exact(JsonNode value,String... fields) {
        if(value==null||!value.isObject()||value.size()!=fields.length)throw invalid();for(String field:fields)if(!value.has(field))throw invalid();
    }
    static String text(JsonNode value,int cap) {
        if(value==null||!value.isString()||value.stringValue().isBlank()||value.stringValue().getBytes(StandardCharsets.UTF_8).length>cap)throw invalid();
        String text=value.stringValue();for(int i=0;i<text.length();i++){char c=text.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=text.length()||!Character.isLowSurrogate(text.charAt(i)))throw invalid();}else if(Character.isLowSurrogate(c)||Character.isISOControl(c))throw invalid();}return text;
    }
    static String token(JsonNode value,int cap) {String token=text(value,cap);if(!token.chars().allMatch(c->c>32&&c<127))throw invalid();return token;}
    static java.util.UUID uuid(JsonNode value) {String text=token(value,36);if(!text.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();return java.util.UUID.fromString(text);}
    static long revision(JsonNode value) {if(value==null||!value.isIntegralNumber()||!value.canConvertToLong()||value.longValue()<1||value.longValue()>9007199254740991L)throw invalid();return value.longValue();}
    static ResponseEntity<byte[]> success(Object response,int cap) {
        var encoded=PlaceResolutionJson.serializeBounded(response,cap);if(!(encoded instanceof PlaceResolutionJson.Serialized bytes))return problem(502,"RESULT_TOO_LARGE",false,null);
        return HttpOutcomeResponse.of(headers(200,"application/json").body(bytes.bytes()),
            response instanceof com.pinpop.placeresolution.application.port.in.NaverPlaceCandidateResolutionResponse value
                ? PlaceResolutionHttpOutcomes.of(value) : com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.GOOD);
    }
    static ResponseEntity<byte[]> failure(RuntimeException failure) {
        if(failure instanceof Rejected r)return problem(r.status,r.code,r.retryable,null);
        if(failure instanceof NeutralPlaceAccessUseCase.Rejected r)return problem(r.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?410:503,
                r.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?"PLACE_DATA_EPOCH_EXPIRED":"PLACE_CAPABILITY_UNAVAILABLE",false,null);
        if(failure instanceof NaverCandidateAuthorityUseCase.Rejected r)return problem(r.code()==NaverCandidateAuthorityUseCase.Code.IDENTITY_OPTIONS_UNAVAILABLE?503:409,r.code().name(),false,null);
        if(failure instanceof NaverSelectionProofUseCase.Rejected r)return problem(switch(r.code()){case PROOF_INVALID->422;case PROOF_EXPIRED,IDENTITY_SELECTION_CHANGED,CATEGORY_POLICY_CHANGED->409;case PAYLOAD_TOO_LARGE->413;case UNAVAILABLE->503;},r.code().name(),r.code()==NaverSelectionProofUseCase.Code.UNAVAILABLE,null);
        if(failure instanceof IllegalArgumentException||failure instanceof tools.jackson.core.JacksonException)return problem(400,"REQUEST_INVALID",false,null);
        return problem(500,"INTERNAL_ERROR",false,null);
    }
    static ResponseEntity<byte[]> problem(int status,String code,boolean retryable,PlaceProviderDiagnostic diagnostic) {
        var body=new Problem("https://pinpop.example/problems/place-resolution","Place request failed",status,code,retryable,diagnostic);
        var bytes=(PlaceResolutionJson.Serialized)PlaceResolutionJson.serializeBounded(body,2048);
        return HttpOutcomeResponse.of(headers(status,"application/problem+json").body(bytes.bytes()),
            status < 500 && status != 429 && diagnostic == null
                ? com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.EXCLUDED
                : com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD);
    }
    static ResponseEntity<byte[]> searchProblem(com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase.Rejected rejected) {
        var response = problem(switch (rejected.code()) {
            case REQUEST_INVALID -> 400; case SEARCH_CONCURRENCY_LIMITED -> 429; case SEARCH_TIMED_OUT -> 504;
            case SEARCH_PROOF_TOO_LARGE -> 502; case SEARCH_UNAVAILABLE -> 503;
        }, rejected.code().name(), rejected.code() != com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase.Code.REQUEST_INVALID, null);
        return rejected.userQuota() ? HttpOutcomeResponse.of(response,
            com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.EXCLUDED) : response;
    }

    private static ResponseEntity.BodyBuilder headers(int status,String type){return ResponseEntity.status(status).header("Content-Type",type).header("Cache-Control","private, no-store").header("Pragma","no-cache").header("X-Content-Type-Options","nosniff");}
    static Rejected invalid(){return new Rejected(400,"REQUEST_INVALID",false);}
    static final class Rejected extends RuntimeException {
        final int status;final String code;final boolean retryable;
        Rejected(int status,String code,boolean retryable){super("Naver HTTP request rejected");this.status=status;this.code=code;this.retryable=retryable;}
    }
    private record Problem(String type,String title,int status,String code,boolean retryable,PlaceProviderDiagnostic diagnostic) { }
}
