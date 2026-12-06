package com.pinpop.placeenrichment.application.service.recommendation;

import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentJob;
import com.pinpop.recommendation.application.port.in.*;
import java.util.*;

/** Called only after a successful terminal write in the same transaction. */
public final class RefreshEnrichmentRecommendation {
    private final PrepareRecommendationInputUseCase preparation;
    private final MaintainRecommendationPlacesUseCase places;
    private final EmbedRecommendationPlacesUseCase embedding;
    public RefreshEnrichmentRecommendation(PrepareRecommendationInputUseCase preparation,MaintainRecommendationPlacesUseCase places,EmbedRecommendationPlacesUseCase embedding){this.preparation=preparation;this.places=places;this.embedding=embedding;}
    public void refresh(NeutralEnrichmentJob job){
        var scope=job.scope();
        var ready=preparation.prepare(new PrepareRecommendationInputUseCase.Request(scope.ownerId(),scope.dataEpoch(),scope.ownerBindingId(),job.id()));
        var current=ready.input()==null?places.currentObservation(job.inputObservationId()):places.current(ready.input().publicPlaceId());
        MaintainRecommendationPlacesUseCase.ExpectedCurrent expected=null;
        var candidate=ready.state()==PrepareRecommendationInputUseCase.State.READY?ready.input():null;
        if(current.isPresent()){
            var selected=current.get();
            var verdict=preparation.retained(retained(selected.input()));
            if(verdict.state()==PrepareRecommendationInputUseCase.State.INELIGIBLE||verdict.state()==PrepareRecommendationInputUseCase.State.READY&&!verdict.currentInputValid()){
                var input=selected.input();expected=new MaintainRecommendationPlacesUseCase.ExpectedCurrent(input.observedAt(),input.observationId(),selected.inputHash(),true);
            }
            if(verdict.state()==PrepareRecommendationInputUseCase.State.READY&&(candidate==null||newer(verdict.input(),candidate)))candidate=verdict.input();
        }
        if(candidate!=null){
            var p=candidate;var update=places.accept(new MaintainRecommendationPlacesUseCase.Input("NAVER",p.publicPlaceId(),scope.ownerId(),null,null,
                p.name(),p.address(),p.category(),p.description(),p.keywords(),p.observedAt(),p.observationId(),p.status(),p.resultId(),
                p.permissions().stream().map(v->new MaintainRecommendationPlacesUseCase.Permission(v.source(),v.profileId(),v.revision(),v.validUntil(),v.fields()==null?null:new MaintainRecommendationPlacesUseCase.FieldUse(v.fields().description(),v.fields().keywords()))).toList(),p.permittedUntil()),expected);
            if(update.placeId()!=null)places.linkBinding(scope.ownerId(),scope.dataEpoch(),scope.ownerBindingId(),update.placeId());
            embedding.afterCommit(List.of(update));
        }else if(expected!=null){places.invalidate(current.orElseThrow().input().publicPlaceId(),expected);}
    }
    private static boolean newer(PrepareRecommendationInputUseCase.Prepared a,PrepareRecommendationInputUseCase.Prepared b){
        int time=a.observedAt().compareTo(b.observedAt());return time>0||time==0&&a.observationId().toString().compareTo(b.observationId().toString())>0;
    }
    private static PrepareRecommendationInputUseCase.Prepared retained(MaintainRecommendationPlacesUseCase.Input p){
        return new PrepareRecommendationInputUseCase.Prepared(p.publicPlaceId(),null,null,p.observationId(),p.observedAt(),p.name(),p.address(),p.category(),p.description(),p.keywords(),p.status(),p.resultId(),
            p.permissions().stream().map(v->new PrepareRecommendationInputUseCase.Permission(v.source(),v.profileId(),v.revision(),v.validUntil(),v.fields()==null?null:new PrepareRecommendationInputUseCase.FieldUse(v.fields().description(),v.fields().keywords()))).toList(),p.permittedUntil());
    }
}
