package com.pinpop.savedplacecard.api;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.domain.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.WebAsyncTask;
import tools.jackson.databind.JsonNode;

@RestController
public final class NaverPlaceBatchController {
    private final ObjectProvider<SaveNaverPlaceBatchUseCase> services;private final ObjectProvider<SaveMixedPlaceCardBatchUseCase> privateSaves;private final MapPlaceSaveOwnerResolver owners;
    private final MixedPlaceRequestBodyReader reader=new MixedPlaceRequestBodyReader();
    public NaverPlaceBatchController(ObjectProvider<SaveNaverPlaceBatchUseCase> services,ObjectProvider<SaveMixedPlaceCardBatchUseCase> privateSaves,MapPlaceSaveOwnerResolver owners){this.services=services;this.privateSaves=privateSaves;this.owners=owners;}
    @PostMapping("/api/v3/saved-place-cards/source-information-comparisons") public WebAsyncTask<ResponseEntity<byte[]>> compare(HttpServletRequest request,Authentication authentication){
        UUID owner=owners.owner(authentication);long deadline=System.nanoTime()+8_000_000_000L;
        return task(()->{
            var sourceContract = sourceContract(request);
            var contract=contract(request);if(contract!=com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2)return NeutralSavedPlaceHttp.problem(409,"PLACE_CONTRACT_REQUIRED",false);
            var root=NeutralSavedPlaceHttp.read(request,reader,196608,deadline);NeutralSavedPlaceHttp.exact(root,"url","saveProof","selectedCandidateIds","identityChoices");
            String url=text(root.get("url"),2048),proof=text(root.get("saveProof"),135168);var ids=root.get("selectedCandidateIds");var confirmations=root.get("identityChoices");
            if(!ids.isArray()||ids.isEmpty()||ids.size()>10||!confirmations.isArray()||confirmations.size()>10)throw NeutralSavedPlaceHttp.invalid();
            var names=new ArrayList<String>();for(var id:ids)names.add(text(id,1024));if(new HashSet<>(names).size()!=names.size())throw NeutralSavedPlaceHttp.invalid();
            var choices=new ArrayList<SaveNaverPlaceBatchUseCase.IdentityConfirmation>();int previous=-1;
            for(var value:confirmations){NeutralSavedPlaceHttp.exact(value,"candidateId","identityChoice");String name=text(value.get("candidateId"),1024);int position=names.indexOf(name);if(position<=previous)throw NeutralSavedPlaceHttp.invalid();previous=position;choices.add(new SaveNaverPlaceBatchUseCase.IdentityConfirmation(name,NeutralSavedPlaceHttp.choice(value.get("identityChoice"))));}
            var service=services.getIfAvailable();if(owner==null||service==null)return NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true);
            return NeutralSavedPlaceHttp.success(service.compare(new SaveNaverPlaceBatchUseCase.Comparison(owner,url,proof,names,choices,deadline,contract,sourceContract)),262144,sourceContract);
        });
    }
    @PostMapping("/api/v3/saved-place-cards/batch") public WebAsyncTask<ResponseEntity<byte[]>> save(HttpServletRequest request,Authentication authentication){
        UUID owner=owners.owner(authentication);long deadline=System.nanoTime()+8_000_000_000L;
        return task(()->{
            var sourceContract = sourceContract(request);
            var root=NeutralSavedPlaceHttp.read(request,reader,262144,deadline);NeutralSavedPlaceHttp.exact(root,"url","saveProof","idempotencyKey","selections");
            boolean shared=NeutralSavedPlaceHttp.sharedEnrichment(request);
            String url=text(root.get("url"),2048),proof=root.get("saveProof").isNull()?null:text(root.get("saveProof"),135168),key=NeutralSavedPlaceHttp.uuid(root.get("idempotencyKey")).toString();
            var values=root.get("selections");if(!values.isArray()||values.isEmpty()||values.size()>10)throw NeutralSavedPlaceHttp.invalid();
            var selections=new ArrayList<SaveNaverPlaceBatchUseCase.Selection>();
            for(var v:values){
                String origin=text(v.get("origin"),32);
                if("USER_CONFIRMED".equals(origin)){
                    NeutralSavedPlaceHttp.exact(v,"origin","draftId","name","address","longitude","latitude","note");
                    if(!v.get("note").isNull()&&!v.get("note").isString())throw NeutralSavedPlaceHttp.invalid();
                    selections.add(new SaveNaverPlaceBatchUseCase.Selection(null,null,null,new UserConfirmedPlace(NeutralSavedPlaceHttp.uuid(v.get("draftId")),text(v.get("name"),1024),text(v.get("address"),1024),text(v.get("longitude"),32),text(v.get("latitude"),32),v.get("note").isNull()?null:v.get("note").stringValue())));continue;
                }
                if(!"NAVER_VERIFIED".equals(origin))throw NeutralSavedPlaceHttp.invalid();
                if(v.has("identityChoice"))NeutralSavedPlaceHttp.exact(v,"origin","candidateId","identityChoice","sourceInformationChoice");else NeutralSavedPlaceHttp.exact(v,"origin","candidateId","sourceInformationChoice");
                selections.add(new SaveNaverPlaceBatchUseCase.Selection(text(v.get("candidateId"),1024),v.has("identityChoice")?NeutralSavedPlaceHttp.choice(v.get("identityChoice")):null,informationChoice(v.get("sourceInformationChoice"))));
            }
            boolean onlyPrivate=selections.stream().allMatch(s->s.privatePlace()!=null);
            if(onlyPrivate){
                if(proof!=null)throw NeutralSavedPlaceHttp.invalid();var service=privateSaves.getIfAvailable();if(owner==null||service==null)return NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true);
                var result=service.save(new SaveMixedPlaceCardBatchUseCase.Command(owner,url,null,key,selections.stream().map(s->(SaveMixedPlaceCardBatchUseCase.Selection)new SaveMixedPlaceCardBatchUseCase.PrivatePlace(s.privatePlace())).toList(),deadline,()->Thread.currentThread().isInterrupted()||System.nanoTime()>=deadline,false));
                if(result instanceof SavePlaceCardBatchResult.Saved saved)return SavedPlaceCardHttpResponses.success(saved);
                return SavedPlaceCardHttpResponses.problem(SavedPlaceCardBatchController.problem(((SavePlaceCardBatchResult.Failed)result).reason()));
            }
            if(proof==null)throw NeutralSavedPlaceHttp.invalid();var service=services.getIfAvailable();if(owner==null||service==null)return NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true);
            var result=service.save(new SaveNaverPlaceBatchUseCase.Command(owner,url,proof,key,selections,deadline,contract(request),shared,sourceContract));
            if("saved-place-card-batch.v3".equals(result.schemaVersion()))return NeutralSavedPlaceHttp.success(new LegacySaved(result.schemaVersion(),result.dataEpoch(),result.items().stream().map(i->new LegacyItem(i.selectionIndex(),i.cardId(),i.outcome(),i.revision())).toList()),262144);
            return NeutralSavedPlaceHttp.success(result,262144,sourceContract);
        });
    }
    private record LegacySaved(String schemaVersion,UUID dataEpoch,List<LegacyItem> items) { }
    private record LegacyItem(int selectionIndex,UUID cardId,String outcome,long revision) { }
    private static SocialSourceContract sourceContract(HttpServletRequest request) {
        var selector = SocialSourceContract.parse(request.getHeaders(SocialSourceContract.HEADER));
        if (selector == SocialSourceContract.LEGACY) return selector;
        if (selector == SocialSourceContract.MALFORMED) throw NeutralSavedPlaceHttp.invalid();
        if (contract(request) != com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2)
            throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.PLACE_CONTRACT_REQUIRED);
        return selector;
    }
    private static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision contract(HttpServletRequest request){
        return NeutralSavedPlaceHttp.contract(request);
    }
    private static SourceInformationChoice informationChoice(JsonNode value){
        NeutralSavedPlaceHttp.exact(value,"expectedCardId","expectedRevision","decision");UUID card=value.get("expectedCardId").isNull()?null:NeutralSavedPlaceHttp.cardUuid(value.get("expectedCardId"));var r=value.get("expectedRevision");
        if(!r.isNull()&&(!r.isIntegralNumber()||!r.canConvertToLong()))throw NeutralSavedPlaceHttp.invalid();return new SourceInformationChoice(card,r.isNull()?null:r.longValue(),SourceInformationChoice.Decision.valueOf(text(value.get("decision"),16)));
    }
    private static String text(JsonNode value,int cap){return NeutralSavedPlaceHttp.text(value,cap);}
    private static WebAsyncTask<ResponseEntity<byte[]>> task(java.util.concurrent.Callable<ResponseEntity<byte[]>> action){var task=new WebAsyncTask<ResponseEntity<byte[]>>(8000L,()->{try{return action.call();}catch(java.io.IOException invalid){return NeutralSavedPlaceHttp.problem(400,"REQUEST_INVALID",false);}catch(RuntimeException failure){return NeutralSavedPlaceHttp.failure(failure);}});task.onTimeout(()->NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true));task.onError(()->NeutralSavedPlaceHttp.problem(503,"UNAVAILABLE",true));return task;}
}
