package com.pinpop.savedplacecard.api.enrichmentintent;

import com.pinpop.savedplacecard.api.MapPlaceSaveOwnerResolver;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;
import static com.pinpop.savedplacecard.api.bookmarkimport.ImportSaveHttp.*;

@RestController
public final class EnrichmentIntentController {
    private final ObjectProvider<EnrichmentIntentUseCase> providers;private final MapPlaceSaveOwnerResolver owners;
    public EnrichmentIntentController(ObjectProvider<EnrichmentIntentUseCase> providers,MapPlaceSaveOwnerResolver owners){this.providers=providers;this.owners=owners;}
    @PostMapping("/api/v3/saved-place-cards/enrichment-intents/query")
    public WebAsyncTask<ResponseEntity<byte[]>> query(HttpServletRequest request,Authentication authentication){return execute(request,authentication,null);}
    @PostMapping("/api/v3/saved-place-cards/{cardId}/enrichment-intents/retry")
    public WebAsyncTask<ResponseEntity<byte[]>> retry(@PathVariable String cardId,HttpServletRequest request,Authentication authentication){return execute(request,authentication,cardId);}
    private WebAsyncTask<ResponseEntity<byte[]>> execute(HttpServletRequest request,Authentication authentication,String cardId){
        var owner=owners.owner(authentication);long deadline=System.nanoTime()+8_000_000_000L;
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(8000L,()->{
            if(owner==null)return problem(503,"UNAVAILABLE",0);
            try{
                var root=read(request,cardId==null?8192:1024,deadline);var service=providers.getIfAvailable();if(service==null)return problem(503,"UNAVAILABLE",0);
                if(cardId==null){
                    boolean deferred=root.has("projection");
                    if(deferred){exact(root,"cardIds","projection");if(!root.get("projection").isString()||!"deferred-v2".equals(root.get("projection").asString()))throw new Invalid(400);}
                    else exact(root,"cardIds");var nodes=root.get("cardIds");if(!nodes.isArray()||nodes.isEmpty()||nodes.size()>50)throw new Invalid(400);
                    var ids=new ArrayList<UUID>();for(var n:nodes)ids.add(uuid(n));if(new HashSet<>(ids).size()!=ids.size())throw new Invalid(400);
                    return deferred?ok(Map.of("schemaVersion","enrichment-intents.v2","items",service.queryDeferred(owner,ids,deadline).stream().map(EnrichmentIntentController::deferredWire).toList()),65536)
                        :ok(Map.of("schemaVersion","enrichment-intent-status.v1","items",service.query(owner,ids,deadline)),65536);
                }
                if(!cardId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw new Invalid(400);
                String generation=single(root,"expectedGeneration",19);if(!generation.matches("0|[1-9][0-9]{0,18}"))throw new Invalid(400);
                var keys=Collections.list(request.getHeaders("Idempotency-Key"));if(keys.size()!=1)throw new Invalid(400);
                return ok(service.retry(owner,UUID.fromString(cardId),Long.parseLong(generation),keys.getFirst(),deadline),8192);
            }catch(Exception failed){return failure(failed);}
        });task.onTimeout(()->problem(503,"UNAVAILABLE",0));task.onError(()->problem(503,"UNAVAILABLE",0));return task;
    }
    private static Map<String,Object> deferredWire(EnrichmentIntentUseCase.DeferredStatus view){
        var s=view.status();var wire=new LinkedHashMap<String,Object>();
        wire.put("cardId",s.cardId());wire.put("generation",s.generation());wire.put("state",s.state());wire.put("jobState",s.jobState());
        wire.put("textStatus",s.textStatus());wire.put("imageStatus",s.imageStatus());wire.put("reason",s.reason());wire.put("expiresAt",s.expiresAt());
        wire.put("nextCheckAt",s.nextCheckAt());wire.put("retryAfter",s.retryAfter());wire.put("canRetry",s.canRetry());wire.put("evaluatedAt",s.evaluatedAt());
        wire.put("waitState",view.waitState());wire.put("firstAcceptedAt",view.firstAcceptedAt());wire.put("jobAdmittedAt",view.jobAdmittedAt());
        wire.put("executionStartedAt",view.executionStartedAt());wire.put("executionDeadline",view.executionDeadline());wire.put("terminalAt",view.terminalAt());return wire;
    }

}
