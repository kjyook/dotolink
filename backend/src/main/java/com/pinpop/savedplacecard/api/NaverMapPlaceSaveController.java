package com.pinpop.savedplacecard.api;

import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;

@RestController
public final class NaverMapPlaceSaveController {
    private final ObjectProvider<SaveNaverMapPlaceUseCase> providers;private final MapPlaceSaveOwnerResolver owners;private final MixedPlaceRequestBodyReader reader=new MixedPlaceRequestBodyReader();
    public NaverMapPlaceSaveController(ObjectProvider<SaveNaverMapPlaceUseCase> providers,MapPlaceSaveOwnerResolver owners){this.providers=providers;this.owners=owners;}
    @PostMapping("/api/v3/saved-place-cards/from-map") public WebAsyncTask<ResponseEntity<byte[]>> save(HttpServletRequest request,Authentication authentication){
        var owner=owners.owner(authentication);long deadline=System.nanoTime()+8_000_000_000L;
        var task=new WebAsyncTask<ResponseEntity<byte[]>>(8000L,()->{
            if(owner==null)return NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true);
            try {
                var contract=NeutralSavedPlaceHttp.contract(request);
                var keys=Collections.list(request.getHeaders("Idempotency-Key"));if(keys.size()!=1||!keys.getFirst().matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw NeutralSavedPlaceHttp.invalid();
                var root=NeutralSavedPlaceHttp.read(request,reader,196608,deadline);NeutralSavedPlaceHttp.exact(root,"saveProof","selectedCandidateIds","identityChoices");
                String proof=NeutralSavedPlaceHttp.text(root.get("saveProof"),135168);var ids=root.get("selectedCandidateIds");var choices=root.get("identityChoices");
                if(!ids.isArray()||ids.size()!=1||!choices.isArray()||choices.size()>1)throw NeutralSavedPlaceHttp.invalid();String candidate=NeutralSavedPlaceHttp.text(ids.get(0),1024);
                SaveNaverMapPlaceUseCase.Choice choice=null;if(!choices.isEmpty()){var confirm=choices.get(0);NeutralSavedPlaceHttp.exact(confirm,"candidateId","identityChoice");if(!candidate.equals(NeutralSavedPlaceHttp.text(confirm.get("candidateId"),1024)))throw NeutralSavedPlaceHttp.invalid();choice=NeutralSavedPlaceHttp.choice(confirm.get("identityChoice"));}
                var service=providers.getIfAvailable();if(service==null)return NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true);
                var result=service.save(new SaveNaverMapPlaceUseCase.Command(owner,proof,candidate,keys.getFirst(),choice,deadline,contract,NeutralSavedPlaceHttp.sharedEnrichment(request)));
                if(contract==com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V1)return NeutralSavedPlaceHttp.success(new LegacyResponse("map-save.v2",result.dataEpoch(),result.cardId(),result.outcome().name(),result.revision()),4096);
                return NeutralSavedPlaceHttp.success(new Response("map-save.v3",result.dataEpoch(),result.cardId(),result.outcome().name(),result.revision(),result.placeId(),result.identityScheme()),4096);
            }catch(java.io.IOException invalid){return NeutralSavedPlaceHttp.problem(400,"REQUEST_INVALID",false);}catch(RuntimeException failure){return NeutralSavedPlaceHttp.failure(failure);}
        });task.onTimeout(()->NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true));task.onError(()->NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true));return task;
    }
    private record LegacyResponse(String schemaVersion,java.util.UUID dataEpoch,java.util.UUID cardId,String outcome,long revision) { }
    private record Response(String schemaVersion,java.util.UUID dataEpoch,java.util.UUID cardId,String outcome,long revision,java.util.UUID placeId,String identityScheme) { }
}
