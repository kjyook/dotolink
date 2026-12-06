package com.pinpop.savedplacecard.api.bookmarkimport;

import com.pinpop.savedplacecard.api.MapPlaceSaveOwnerResolver;
import com.pinpop.savedplacecard.application.port.in.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;
import tools.jackson.databind.JsonNode;
import static com.pinpop.savedplacecard.api.bookmarkimport.ImportSaveHttp.*;

@RestController
public final class NaverBookmarkImportSaveController {
    private final ObjectProvider<SaveNaverBookmarkImportBatchUseCase> providers;private final MapPlaceSaveOwnerResolver owners;
    public NaverBookmarkImportSaveController(ObjectProvider<SaveNaverBookmarkImportBatchUseCase> providers,MapPlaceSaveOwnerResolver owners){this.providers=providers;this.owners=owners;}
    @PostMapping("/api/v3/naver-bookmark-imports/save-batches")
    public WebAsyncTask<ResponseEntity<byte[]>> save(HttpServletRequest request,Authentication authentication) {
        var owner=owners.owner(authentication);long deadline=System.nanoTime()+30_000_000_000L;
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(30000L,()->{
            if(owner==null)return problem(503,"UNAVAILABLE",0);
            try {
                var root=read(request,2_097_152,deadline);exact(root,"schemaVersion","rows");
                if(!"naver-bookmark-save-batch.v1".equals(text(root.get("schemaVersion"),64)))throw new Invalid(400);
                var values=root.get("rows");if(!values.isArray()||values.isEmpty()||values.size()>10)throw new Invalid(400);
                var rows=new ArrayList<SaveNaverBookmarkImportBatchUseCase.Row>();
                for(var row:values){
                    exact(row,"itemId","idempotencyKey","saveAuthorizationToken","saveRequest");var save=row.get("saveRequest");exact(save,"saveProof","selectedCandidateIds","identityChoices");
                    var ids=save.get("selectedCandidateIds");var choices=save.get("identityChoices");
                    if(!ids.isArray()||ids.size()!=1||!choices.isArray()||choices.size()>1)throw new Invalid(400);
                    String candidate=text(ids.get(0),1024);SaveNaverMapPlaceUseCase.Choice choice=null;
                    if(!choices.isEmpty()){var selected=choices.get(0);exact(selected,"candidateId","identityChoice");if(!candidate.equals(text(selected.get("candidateId"),1024)))throw new Invalid(400);choice=choice(selected.get("identityChoice"));}
                    rows.add(new SaveNaverBookmarkImportBatchUseCase.Row(uuid(row.get("itemId")),text(row.get("idempotencyKey"),36),text(row.get("saveAuthorizationToken"),32768),text(save.get("saveProof"),135168),candidate,choice));
                }
                var service=providers.getIfAvailable();if(service==null)return problem(503,"UNAVAILABLE",0);
                var result=service.save(owner,rows,deadline);var output=new ArrayList<Map<String,Object>>();
                for(var item:result.rows()){
                    var wire=new LinkedHashMap<String,Object>();wire.put("itemId",item.itemId());wire.put("state",item.state());
                    if(item.cardId()!=null){wire.put("cardId",item.cardId());wire.put("placeId",item.placeId());wire.put("revision",item.revision());}
                    if(item.reason()!=null)wire.put("reason",item.reason());if(item.enrichment()!=null)wire.put("enrichment",item.enrichment());output.add(wire);
                }
                return ok(Map.of("schemaVersion",result.schemaVersion(),"rows",output),65536);
            }catch(Exception failed){return failure(failed);}
        });task.onTimeout(()->problem(503,"UNAVAILABLE",0));task.onError(()->problem(503,"UNAVAILABLE",0));return task;
    }
    private static SaveNaverMapPlaceUseCase.Choice choice(JsonNode value){
        if(value==null||!value.isObject())throw new Invalid(400);String kind=text(value.get("kind"),8);
        if("NEW".equals(kind)){exact(value,"kind");return new SaveNaverMapPlaceUseCase.Choice(kind,null,null,0);}
        if(!"EXISTING".equals(kind))throw new Invalid(400);exact(value,"kind","placeId","cardId","expectedRevision");var revision=value.get("expectedRevision");
        if(!revision.isIntegralNumber()||!revision.canConvertToLong()||revision.longValue()<1||revision.longValue()>9007199254740991L)throw new Invalid(400);
        return new SaveNaverMapPlaceUseCase.Choice(kind,uuid(value.get("placeId")),uuid(value.get("cardId")),revision.longValue());
    }
}
