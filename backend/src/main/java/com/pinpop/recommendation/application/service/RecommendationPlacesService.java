package com.pinpop.recommendation.application.service;

import com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase;
import com.pinpop.recommendation.application.port.out.RecommendationStore;
import com.pinpop.recommendation.domain.RecommendationDocument;
import com.pinpop.recommendation.domain.Vector768;
import java.time.Clock;
import java.util.*;

/** Projection changes join a caller-owned transaction; no executor or provider dispatch occurs here. */
public final class RecommendationPlacesService implements MaintainRecommendationPlacesUseCase {
    private final RecommendationStore store;
    private final Clock clock;
    private com.pinpop.recommendation.application.port.in.LinkRecommendationCardsUseCase links=(e,p,id)->{};
    public RecommendationPlacesService withLinks(com.pinpop.recommendation.application.port.in.LinkRecommendationCardsUseCase value){links=value;return this;}
    public RecommendationPlacesService(RecommendationStore store, Clock clock) { this.store=store; this.clock=clock; }
    @Override public Update accept(Input input, ExpectedCurrent replacement) {
        var origin = RecommendationDocument.Origin.valueOf(input.origin());
        if (origin == RecommendationDocument.Origin.USER_CONFIRMED && (input.manualDraftId()==null || replacement!=null)) throw new IllegalArgumentException("Invalid private recommendation binding");
        var provenance = new RecommendationDocument.Provenance(input.status(),input.resultId(),input.permissions().stream()
                .map(p -> new RecommendationDocument.SourcePermission(p.source(),p.profileId(),p.revision(),p.validUntil(),p.fields()==null?null:new RecommendationDocument.FieldUse(p.fields().description(),p.fields().keywords()),p.shared())).toList(),input.permittedUntil());
        if (!provenance.validAt(clock.instant())) return new Update(null,null,null,false,false);
        var document = RecommendationDocument.compose(origin==RecommendationDocument.Origin.NAVER ? input.publicPlaceId() : UUID.randomUUID(),origin,
                input.publicPlaceId(),origin==RecommendationDocument.Origin.NAVER?null:input.ownerId(),origin==RecommendationDocument.Origin.NAVER?null:input.cardId(),
                input.name(),input.address(),input.category(),input.description(),input.keywords(),input.observedAt(),input.observationId(),provenance);
        if(replacement!=null&&!replacement.ineligible()&&!provenance.shared())throw new IllegalArgumentException("Legacy replacement requires ineligibility");
        var saved = store.upsert(document,selection(replacement));
        // Even when an older candidate is rejected, link the new owner's card to the shared current place.
        var current = saved.isPresent() ? saved : origin==RecommendationDocument.Origin.NAVER ? store.publicCurrent(input.publicPlaceId()) : Optional.<RecommendationStore.Stored>empty();
        if (current.isEmpty()) return new Update(null,null,null,false,false);
        var value=current.get();
        if (input.cardId()!=null && !store.link(input.ownerId(),input.cardId(),value.document().placeId(),input.manualDraftId())) throw new IllegalArgumentException("Recommendation card ownership mismatch");
        return new Update(value.document().placeId(),value.document().inputHash(),value.document().text(),saved.isPresent()&&!value.ready(clock.instant()),saved.isPresent());
    }
    @Override public Optional<Current> current(UUID publicPlaceId) { return store.publicCurrent(publicPlaceId).map(this::view); }
    @Override public Optional<Update> pending(UUID publicId){return store.publicCurrent(publicId).map(s->new Update(s.document().placeId(),s.document().inputHash(),s.document().text(),!s.ready(clock.instant()),false));}
    @Override public Optional<Current> currentObservation(UUID observationId){return store.currentObservation(observationId).map(this::view);}
    @Override public boolean linkCard(UUID owner,UUID card,UUID place){return store.link(owner,card,place,null);}
    @Override public void linkPublic(UUID epoch,UUID publicId,UUID place){store.linkPublic(epoch,publicId,place);links.link(epoch,publicId,place);}
    @Override public boolean remove(UUID publicId,ExpectedCurrent expected){return store.remove(publicId,selection(expected));}
    @Override public boolean linkBinding(UUID owner,UUID epoch,UUID binding,UUID placeId){return store.linkBinding(owner,epoch,binding,placeId);}
    @Override public boolean invalidate(UUID publicPlaceId, ExpectedCurrent expected) { return store.invalidate(publicPlaceId,selection(Objects.requireNonNull(expected))); }
    @Override public boolean storeVector(UUID placeId,String hash,List<Float> vector) { return store.storeVector(placeId,hash,Vector768.from(vector),clock.instant()); }
    @Override public List<Current> publicRepairs(UUID after,int limit) {
        if(limit<1||limit>20)throw new IllegalArgumentException("Recommendation batch limit must be 1..20");
        return store.publicRepairs(after,limit,clock.instant()).stream().map(this::view).toList();
    }
    public List<Current> savedPublicDocuments(UUID owner, UUID after, int limit) {
        return store.savedPublicDocuments(owner, after, limit).stream().map(this::view).toList();
    }
    private static RecommendationDocument.Selection selection(ExpectedCurrent expected) {
        return expected==null?null:new RecommendationDocument.Selection(expected.observedAt(),expected.observationId(),expected.inputHash());
    }
    private Current view(RecommendationStore.Stored stored) {
        var d=stored.document();var p=d.provenance();
        return new Current(d.placeId(),new Input(d.origin().name(),d.publicPlaceId(),d.ownerId(),d.sourceCardId(),null,d.name(),d.address(),d.category(),d.description(),d.keywords(),d.observedAt(),d.observationId(),p.status(),p.resultId(),p.sources().stream()
                .map(s->new Permission(s.source(),s.profileId(),s.revision(),s.validUntil(),s.fields()==null?null:new FieldUse(s.fields().description(),s.fields().keywords()),s.shared())).toList(),p.permittedUntil()),d.inputHash(),stored.ready(clock.instant()));
    }
}
