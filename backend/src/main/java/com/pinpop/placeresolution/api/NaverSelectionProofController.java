package com.pinpop.placeresolution.api;

import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionSourcePolicy;
import com.pinpop.placeresolution.application.port.in.PlaceSelectionProofAdmission;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;
import tools.jackson.databind.JsonNode;
import static com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.*;

@RestController
public final class NaverSelectionProofController {
    private final NaverSelectionProofUseCase proofs;private final PlaceSelectionProofAdmission admission;private final MapPlaceSearchOwnerResolver owners;private final PlaceResolutionRequestBodyReader reader;
    private final PlaceResolutionSourcePolicy sources;

    public NaverSelectionProofController(NaverSelectionProofUseCase proofs,PlaceSelectionProofAdmission admission,
            MapPlaceSearchOwnerResolver owners,PlaceResolutionRequestBodyReader reader,PlaceResolutionSourcePolicy sources){
        this.proofs=proofs;this.admission=admission;this.owners=owners;this.reader=reader;this.sources=sources;
    }
    @PostMapping("/api/v3/place-selection-proofs")
    public WebAsyncTask<ResponseEntity<byte[]>> compose(HttpServletRequest request,Authentication authentication) {
        var owner=owners.owner(authentication);long deadline=System.nanoTime()+3_000_000_000L;
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(3000L,()->{
            if(owner==null)return NaverHttp.problem(503,"UNAVAILABLE",true,null);
            try(var lease=admission.acquire(owner)) {
                var body = NaverHttp.read(request, reader, 524288, deadline);
                var command = decode(owner, body, deadline);
                var contract = sources.negotiate(request.getHeaders(sources.contractHeader()));
                if (contract.malformed()) throw NaverHttp.invalid();
                boolean youtube = sources.classifyYoutubeLink(command.sourceUrl()) == PlaceResolutionSourcePolicy.YoutubeLink.CANONICAL;
                if (youtube && !contract.includesYoutube()) throw NaverHttp.invalid();
                var result = youtube ? proofs.composeYoutube(command)
                        : contract.includesTikTok() ? proofs.compose(command, true) : proofs.compose(command);
                if(deadline-System.nanoTime()<=0)return NaverHttp.problem(503,"UNAVAILABLE",true,null);
                var response = NaverHttp.success(result, 163840);
                if (contract.wire() != null && response.getStatusCode().is2xxSuccessful()) {
                    var headers = new org.springframework.http.HttpHeaders();
                    headers.putAll(response.getHeaders());
                    headers.set(sources.contractHeader(), contract.wire());
                    response = new ResponseEntity<>(response.getBody(), headers, response.getStatusCode());
                }
                return deadline-System.nanoTime()<=0?NaverHttp.problem(503,"UNAVAILABLE",true,null):response;
            }catch(PlaceSelectionProofAdmission.Rejected rejected){return NaverHttp.problem(rejected.capacity()?503:429,rejected.capacity()?"UNAVAILABLE":"CONCURRENCY_LIMITED",true,null);}
            catch(java.io.IOException invalid){return NaverHttp.problem(400,"REQUEST_INVALID",false,null);}catch(RuntimeException failure){return NaverHttp.failure(failure);}
        });
        task.onTimeout(()->NaverHttp.problem(503,"UNAVAILABLE",true,null));task.onError(()->NaverHttp.problem(503,"UNAVAILABLE",true,null));return task;
    }
    static Command decode(java.util.UUID owner,JsonNode root,long deadline) {
        var context=root.get("selectionContext");if(context==null||!context.isObject())throw NaverHttp.invalid();String kind=NaverHttp.token(context.get("kind"),32);
        Context selectionContext;
        if("MAP_SEARCH".equals(kind)) {
            NaverHttp.exact(root,"selectionContext","selections","mapSearchSelectionProof");NaverHttp.exact(context,"kind","requestId");
            selectionContext=new Context(ContextKind.MAP_SEARCH,NaverHttp.uuid(context.get("requestId")),0);
        }else if("SOURCE_RESULT".equals(kind)) {
            NaverHttp.exact(root,"selectionContext","selections","url","baseSaveProof","manualSearchProofs");NaverHttp.exact(context,"kind","jobId","resultRevision");
            selectionContext=new Context(ContextKind.SOURCE_RESULT,NaverHttp.uuid(context.get("jobId")),NaverHttp.revision(context.get("resultRevision")));
        }else throw NaverHttp.invalid();
        JsonNode array=root.get("selections");if(!array.isArray()||array.isEmpty()||array.size()>(selectionContext.kind()==ContextKind.MAP_SEARCH?1:10))throw NaverHttp.invalid();var selections=new ArrayList<Input>();
        for(var value:array) {
            var fields=new ArrayList<>(List.of("candidateId"));if(selectionContext.kind()==ContextKind.SOURCE_RESULT)fields.addAll(List.of("sourceEntryId","origin"));
            if(value.has("sourceContext"))fields.add("sourceContext");if(value.has("identityChoice"))fields.add("identityChoice");NaverHttp.exact(value,fields.toArray(String[]::new));
            SourceContext nested=null;if(value.has("sourceContext")){if(selectionContext.kind()!=ContextKind.SOURCE_RESULT)throw NaverHttp.invalid();var c=value.get("sourceContext");NaverHttp.exact(c,"jobId","resultRevision","placeContextId");nested=new SourceContext(NaverHttp.uuid(c.get("jobId")),NaverHttp.revision(c.get("resultRevision")),NaverHttp.text(c.get("placeContextId"),1024));}
            Choice choice=value.has("identityChoice")?choice(value.get("identityChoice")):null;
            selections.add(new Input(NaverHttp.text(value.get("candidateId"),1024),selectionContext.kind()==ContextKind.MAP_SEARCH?null:NaverHttp.text(value.get("sourceEntryId"),1024),selectionContext.kind()==ContextKind.MAP_SEARCH?null:NaverHttp.token(value.get("origin"),6),nested,choice));
        }
        if(selectionContext.kind()==ContextKind.MAP_SEARCH)return new Command(owner,selectionContext,null,NaverHttp.token(root.get("mapSearchSelectionProof"),32768),null,List.of(),selections,deadline);
        var manual=root.get("manualSearchProofs");if(!manual.isArray()||manual.size()>10)throw NaverHttp.invalid();var proofs=new ArrayList<String>();for(var token:manual)proofs.add(NaverHttp.token(token,32768));
        return new Command(owner,selectionContext,NaverHttp.text(root.get("url"),2048),null,root.get("baseSaveProof").isNull()?null:NaverHttp.token(root.get("baseSaveProof"),135168),proofs,selections,deadline);
    }
    static Choice choice(JsonNode value) {
        if(value==null||!value.isObject())throw NaverHttp.invalid();String kind=NaverHttp.token(value.get("kind"),8);
        if("NEW".equals(kind)){NaverHttp.exact(value,"kind");return new Choice(kind,null,null,0);}
        if(!"EXISTING".equals(kind))throw NaverHttp.invalid();NaverHttp.exact(value,"kind","placeId","cardId","expectedRevision");return new Choice(kind,NaverHttp.uuid(value.get("placeId")),NaverHttp.uuid(value.get("cardId")),NaverHttp.revision(value.get("expectedRevision")));
    }
}
