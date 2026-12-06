package com.pinpop.savedplacecard.bootstrap.recommendation;
import com.pinpop.savedplacecard.application.port.out.recommendation.SavedRecommendationProjection;
import com.pinpop.recommendation.application.port.in.*;
import java.util.*;
public final class SavedRecommendationProjectionAdapter implements SavedRecommendationProjection {
    private final MaintainRecommendationPlacesUseCase places;private final EmbedRecommendationPlacesUseCase embedding;
    public SavedRecommendationProjectionAdapter(MaintainRecommendationPlacesUseCase places,EmbedRecommendationPlacesUseCase embedding){this.places=places;this.embedding=embedding;}
    @Override public Optional<Current> current(UUID publicId){return places.current(publicId).map(SavedRecommendationProjectionAdapter::current);}
    @Override public Update accept(UUID owner,UUID card,Payload p,Current ineligible){
        var result=places.accept(new MaintainRecommendationPlacesUseCase.Input("NAVER",p.publicId(),owner,card,null,p.name(),p.address(),p.category(),p.description(),p.keywords(),p.observedAt(),p.observationId(),p.status(),p.resultId(),
            p.permissions().stream().map(v->new MaintainRecommendationPlacesUseCase.Permission(v.source(),v.profileId(),v.revision(),v.validUntil(),v.fields()==null?null:new MaintainRecommendationPlacesUseCase.FieldUse(v.fields().description(),v.fields().keywords()))).toList(),p.permittedUntil()),expected(ineligible));
        return new Update(result.placeId(),result.inputHash(),result.document(),result.needsEmbedding(),result.applied());
    }
    @Override public boolean link(UUID owner,UUID card,UUID place){return places.linkCard(owner,card,place);}
    @Override public void invalidate(Current c){places.invalidate(c.input().publicId(),expected(c));}
    @Override public int embed(List<Update> updates,boolean afterCommit){
        var mapped=updates.stream().map(u->new MaintainRecommendationPlacesUseCase.Update(u.placeId(),u.hash(),u.document(),u.needsEmbedding(),u.applied())).toList();
        if(afterCommit){embedding.afterCommit(mapped);return 0;}return embedding.embed(mapped);
    }
    @Override public List<Current> publicRepairs(UUID after,int limit){return places.publicRepairs(after,limit).stream().map(SavedRecommendationProjectionAdapter::current).toList();}
    private static MaintainRecommendationPlacesUseCase.ExpectedCurrent expected(Current c){return c==null?null:new MaintainRecommendationPlacesUseCase.ExpectedCurrent(c.input().observedAt(),c.input().observationId(),c.hash(),true);}
    private static Current current(MaintainRecommendationPlacesUseCase.Current c){var p=c.input();return new Current(c.placeId(),new Payload(p.publicPlaceId(),p.observationId(),p.observedAt(),p.name(),p.address(),p.category(),p.description(),p.keywords(),p.status(),p.resultId(),
        p.permissions().stream().map(v->new Permission(v.source(),v.profileId(),v.revision(),v.validUntil(),v.fields()==null?null:new FieldUse(v.fields().description(),v.fields().keywords()),v.shared())).toList(),p.permittedUntil()),c.inputHash(),c.vectorReady());}
}
