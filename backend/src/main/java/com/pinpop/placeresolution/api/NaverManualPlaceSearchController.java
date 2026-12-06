package com.pinpop.placeresolution.api;
import com.pinpop.placeresolution.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
public final class NaverManualPlaceSearchController {
    private final NaverManualPlaceSearchUseCase searches;private final MapPlaceSearchOwnerResolver owners;private final PlaceResolutionRequestBodyReader reader;private final ValidatePlaceResolutionUrlUseCase urls;
    private final PlaceResolutionSourcePolicy sources;

    public NaverManualPlaceSearchController(NaverManualPlaceSearchUseCase searches,MapPlaceSearchOwnerResolver owners,
            PlaceResolutionRequestBodyReader reader,ValidatePlaceResolutionUrlUseCase urls,PlaceResolutionSourcePolicy sources){
        this.searches=searches;this.owners=owners;this.reader=reader;this.urls=urls;this.sources=sources;
    }
    @PostMapping({"/api/v3/place-searches","/api/v3/place-address-searches"}) public WebAsyncTask<ResponseEntity<byte[]>> search(HttpServletRequest request,Authentication authentication){
        var owner=owners.owner(authentication);boolean address=request.getRequestURI().equals("/api/v3/place-address-searches");long deadline=System.nanoTime()+8_000_000_000L;var cancelled=new AtomicBoolean();
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(8000L,()->{
            try{
                var contract = sources.negotiate(request.getHeaders(sources.contractHeader()));
                if (contract.malformed()) throw NaverHttp.invalid();
                if (contract.wire() != null && !"neutral-v2".equals(request.getHeader("X-PinPop-Place-Contract")))
                    return NaverHttp.problem(409, "PLACE_CONTRACT_REQUIRED", false, null);
                var root = NaverHttp.read(request, reader, 4096, deadline);
                String queryField = address ? "address" : "query";
                boolean withSource = root.has("sourceContext");
                if (withSource) NaverHttp.exact(root, "url", queryField, "sourceContext");
                else NaverHttp.exact(root, "url", queryField);
                String rawUrl=NaverHttp.text(root.get("url"),2048),query=NaverHttp.text(root.get(address?"address":"query"),512).strip();
                // A YouTube result's direct search uses MAP_SEARCH and never issues a source-bound proof here.
                if (sources.classifyYoutubeLink(rawUrl) != PlaceResolutionSourcePolicy.YoutubeLink.NONE) throw NaverHttp.invalid();
                if(query.codePointCount(0,query.length())<2)throw NaverHttp.invalid();
                String url;
                NaverManualPlaceSearchUseCase.SourceContext sourceContext = null;
                if (withSource) {
                    if (!contract.includesTikTok()) throw NaverHttp.invalid();
                    var context = root.get("sourceContext");
                    NaverHttp.exact(context, "jobId", "resultRevision");
                    if (!context.get("resultRevision").isIntegralNumber()
                            || !context.get("resultRevision").canConvertToLong()) throw NaverHttp.invalid();
                    long revision = context.get("resultRevision").asLong();
                    if (revision < 1 || revision > 9_007_199_254_740_991L) throw NaverHttp.invalid();
                    sourceContext = new NaverManualPlaceSearchUseCase.SourceContext(
                            NaverHttp.uuid(context.get("jobId")), revision);
                    url = rawUrl;
                } else {
                    var validation = urls.validate(rawUrl);
                    if (!(validation instanceof ValidatePlaceResolutionUrlUseCase.Accepted valid)) throw NaverHttp.invalid();
                    url = valid.normalizedUrl();
                }
                if(owner==null)return NaverHttp.problem(503,"UNAVAILABLE",false,null);
                var result=searches.search(new NaverManualPlaceSearchUseCase.Command(owner,url,query,address,deadline,cancelled::get,sourceContext));
                if(result instanceof NaverMapPlaceSearchUseCase.Response value){
                    if(address)return projected(NaverHttp.success(new AddressResponse("place-address-search.v2","NAVER_V1",value.dataEpoch(),value.searchId(),value.status(),value.results().stream().map(item->{if(!(item instanceof NaverMapPlaceSearchUseCase.AddressFocus point))throw new IllegalStateException("address response kind");return new Location(point.resultId(),point.address(),point.coordinate().lng().setScale(15).toPlainString(),point.coordinate().lat().setScale(15).toPlainString());}).toList()),65536), contract);
                    return projected(NaverHttp.success(new SearchResponse("manual-place-search.v2","NAVER_V1",value.dataEpoch(),value.searchId(),value.status(),value.results(),value.selectionProof(),value.expiresAt()),65536), contract);
                }
                if(result instanceof NaverMapPlaceSearchUseCase.ProviderRejected p)return NaverHttp.problem(switch(p.problem().code()){case PLACE_PROVIDER_REQUEST_FAILED->502;case PLACE_PROVIDER_UNAVAILABLE->503;case PLACE_PROVIDER_TIMEOUT->504;},p.problem().code().name(),p.problem().retryable(),p.problem().diagnostic());
                var rejected=(NaverMapPlaceSearchUseCase.Rejected)result;return NaverHttp.searchProblem(rejected);
            }catch(java.io.IOException invalid){return NaverHttp.problem(400,"REQUEST_INVALID",false,null);}catch(RuntimeException failure){return NaverHttp.failure(failure);}
        });task.onTimeout(()->{cancelled.set(true);return NaverHttp.problem(504,"SEARCH_TIMED_OUT",true,null);});task.onError(()->{cancelled.set(true);return NaverHttp.problem(503,"UNAVAILABLE",true,null);});task.onCompletion(()->cancelled.set(true));return task;
    }
    private ResponseEntity<byte[]> projected(ResponseEntity<byte[]> result, PlaceResolutionSourcePolicy.Contract contract) {
        if (contract.wire() == null || !result.getStatusCode().is2xxSuccessful()) return result;
        return ResponseEntity.status(result.getStatusCode()).headers(result.getHeaders())
                .header(sources.contractHeader(), contract.wire()).body(result.getBody());
    }
    private record SearchResponse(String schemaVersion,String profile,java.util.UUID dataEpoch,java.util.UUID searchId,String status,java.util.List<NaverMapPlaceSearchUseCase.Item> candidates,String searchProof,java.time.Instant expiresAt) { }
    private record AddressResponse(String schemaVersion,String profile,java.util.UUID dataEpoch,java.util.UUID searchId,String status,java.util.List<Location> locations) { }
    private record Location(String locationId,String address,String longitude,String latitude) { }
}
