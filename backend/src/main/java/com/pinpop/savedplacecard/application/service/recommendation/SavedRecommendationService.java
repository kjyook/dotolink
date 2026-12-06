package com.pinpop.savedplacecard.application.service.recommendation;

import com.pinpop.savedplacecard.application.port.in.recommendation.BackfillRecommendationPlacesUseCase;
import com.pinpop.savedplacecard.application.port.out.recommendation.*;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Preparation;
import java.time.Duration;
import java.util.*;

public final class SavedRecommendationService implements RefreshSavedRecommendation,BackfillRecommendationPlacesUseCase {
    private com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase shared;
    public SavedRecommendationService withShared(com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase value){shared=value;return this;}
    private final RecommendationAssociations associations;private final PrepareRecommendationInputUseCase prepare;
    private final SavedRecommendationProjection projection;private final NeutralPlaceTransactions tx;
    private com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore cards;
    public SavedRecommendationService withCards(com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore value){cards=value;return this;}
    public SavedRecommendationService(RecommendationAssociations associations,PrepareRecommendationInputUseCase prepare,SavedRecommendationProjection projection,NeutralPlaceTransactions tx){this.associations=associations;this.prepare=prepare;this.projection=projection;this.tx=tx;}
    @Override public void refresh(UUID owner,UUID card){
        var association=associations.card(owner,card);if(association.isEmpty())return;
        var collected=new ArrayList<SavedRecommendationProjection.Update>();prepare(association.get(),collected,Preparation.SAVED);
        projection.embed(collected,true);
    }
    @Override public Page run(int limit,String cursor){
        if(limit<1||limit>20)throw new IllegalArgumentException("Expected limit 1..20");
        boolean publicPhase=cursor!=null&&cursor.startsWith("p:");
        boolean sharedPhase=cursor!=null&&cursor.startsWith("s:");
        if(cursor!=null&&!cursor.matches("[aps]:(?:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})?"))throw new IllegalArgumentException("Invalid recommendation cursor");
        UUID after=cursor==null||cursor.length()==2?null:UUID.fromString(cursor.substring(2));
        var updates=new ArrayList<SavedRecommendationProjection.Update>();
        var page=tx.write(System.nanoTime()+Duration.ofSeconds(10).toNanos(),()->{
            int processed=0,waiting=0,missing=0,failed=0;String next=null;
            if(sharedPhase){
                var rows=shared==null?List.<UUID>of():shared.page(after,limit);
                for(var id:rows){var update=shared.prepare(id,Preparation.MANUAL);if(update.placeId()==null)missing++;else{updates.add(update(update));processed++;}}
                if(rows.size()==limit)next="s:"+rows.getLast();
            }else if(!publicPhase){
                var rows=associations.page(after,limit);
                for(var row:rows){String state=prepare(row,updates,Preparation.MANUAL);switch(state){case "READY"->processed++;case "WAITING"->waiting++;case "UNAVAILABLE"->failed++;default->missing++;}}
                next=rows.size()==limit?"a:"+rows.getLast().cardId():"p:";
            }else{
                var rows=projection.publicRepairs(after,limit);
                for(var row:rows){
                    if(row.input().permissions().stream().anyMatch(p->p.shared()!=null))continue;
                    var result=prepare.retained(retained(row.input()));
                    if(result.state()==PrepareRecommendationInputUseCase.State.READY){
                        var update=projection.accept(null,null,payload(result.input()),result.currentInputValid()?null:row);updates.add(update);processed++;
                    }else if(result.state()==PrepareRecommendationInputUseCase.State.INELIGIBLE){projection.invalidate(row);missing++;}
                    else failed++;
                }
                next=rows.size()==limit?"p:"+rows.getLast().placeId():shared!=null&&shared.enabled()?"s:":null;
            }
            return new Page(next,processed,waiting,missing,failed);
        });
        int expected=(int)updates.stream().filter(SavedRecommendationProjection.Update::needsEmbedding).map(SavedRecommendationProjection.Update::placeId).distinct().count();
        int stored=0;try{stored=projection.embed(updates,false);}catch(RuntimeException deferred){/* Counts only; next manual run can repair. */}
        return new Page(page.cursor(),page.processed(),page.waiting(),page.missing(),page.failed()+Math.max(0,expected-stored));
    }
    private String prepare(RecommendationAssociations.Association association,List<SavedRecommendationProjection.Update> collected,Preparation purpose){
        // V26 direct cards have no neutral enrichment link. Preserve the save and skip embedding.
        if(!"NAVER".equals(association.origin())||association.binding()==null)return "INELIGIBLE";
        if(shared!=null&&shared.enabled()){
            UUID id=association.publicId();
            if(id==null&&cards!=null)id=cards.cardById(association.owner(),association.cardId()).filter(c->c.identityScheme()!=null).map(c->c.wirePlaceId()).orElse(null);
            if(id==null)return "INELIGIBLE";
            var update=shared.prepare(id,purpose);
            if(update.placeId()==null)return "WAITING";
            projection.link(association.owner(),association.cardId(),update.placeId());collected.add(update(update));return "READY";
        }
        var result=prepare.prepare(new PrepareRecommendationInputUseCase.Request(association.owner(),association.epoch(),association.binding()));
        UUID publicId=result.input()!=null?result.input().publicPlaceId():association.publicId();
        if(publicId==null&&cards!=null)publicId=cards.cardById(association.owner(),association.cardId()).filter(c->c.identityScheme()!=null).map(c->c.wirePlaceId()).orElse(null);
        var current=publicId==null?Optional.<SavedRecommendationProjection.Current>empty():projection.current(publicId);
        if(current.isPresent()&&current.get().input().permissions().stream().anyMatch(p->p.shared()!=null)){
            projection.link(association.owner(),association.cardId(),current.get().placeId());return "WAITING";
        }
        SavedRecommendationProjection.Current ineligible=null;
        var retained=current.isPresent()?prepare.retained(retained(current.get().input())):null;
        if(retained!=null&&(retained.state()==PrepareRecommendationInputUseCase.State.INELIGIBLE||retained.state()==PrepareRecommendationInputUseCase.State.READY&&!retained.currentInputValid()))ineligible=current.get();
        var candidate=result.state()==PrepareRecommendationInputUseCase.State.READY?result.input():null;
        if(retained!=null&&retained.state()==PrepareRecommendationInputUseCase.State.READY&&(candidate==null||newer(retained.input(),candidate)))candidate=retained.input();
        if(candidate!=null)collected.add(projection.accept(association.owner(),association.cardId(),payload(candidate),ineligible));
        else if(ineligible!=null)projection.invalidate(ineligible);
        return result.state().name();
    }
    private static SavedRecommendationProjection.Update update(com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Update u){return new SavedRecommendationProjection.Update(u.placeId(),u.inputHash(),u.document(),u.needsEmbedding(),u.applied());}
    private static boolean newer(PrepareRecommendationInputUseCase.Prepared a,PrepareRecommendationInputUseCase.Prepared b){
        int time=a.observedAt().compareTo(b.observedAt());return time>0||time==0&&a.observationId().toString().compareTo(b.observationId().toString())>0;
    }
    private static SavedRecommendationProjection.Payload payload(PrepareRecommendationInputUseCase.Prepared p){return new SavedRecommendationProjection.Payload(p.publicPlaceId(),p.observationId(),p.observedAt(),p.name(),p.address(),p.category(),p.description(),p.keywords(),p.status(),p.resultId(),
        p.permissions().stream().map(v->new SavedRecommendationProjection.Permission(v.source(),v.profileId(),v.revision(),v.validUntil(),v.fields()==null?null:new SavedRecommendationProjection.FieldUse(v.fields().description(),v.fields().keywords()))).toList(),p.permittedUntil());}
    private static PrepareRecommendationInputUseCase.Prepared retained(SavedRecommendationProjection.Payload p){return new PrepareRecommendationInputUseCase.Prepared(p.publicId(),null,null,p.observationId(),p.observedAt(),p.name(),p.address(),p.category(),p.description(),p.keywords(),p.status(),p.resultId(),
        p.permissions().stream().map(v->new PrepareRecommendationInputUseCase.Permission(v.source(),v.profileId(),v.revision(),v.validUntil(),v.fields()==null?null:new PrepareRecommendationInputUseCase.FieldUse(v.fields().description(),v.fields().keywords()))).toList(),p.permittedUntil());}
}
