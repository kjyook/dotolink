package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import java.time.Instant;
import java.util.*;
import static com.pinpop.savedplacecard.application.service.neutral.SaveNaverMapPlaceService.*;

/** Separates immutable preflight from writes so a batch cannot invalidate its own choice snapshots. */
final class NeutralPlaceSelectionWriter {
    private final NeutralPlacePersistenceStore store;
    private final NaverCandidateAuthorityUseCase identities;
    private final NeutralPlaceAccessUseCase access;
    NeutralPlaceSelectionWriter(NeutralPlacePersistenceStore store,NaverCandidateAuthorityUseCase identities,NeutralPlaceAccessUseCase access){this.store=store;this.identities=identities;this.access=access;}
    record Plan(UUID ownerBindingId,boolean newIdentity,NaverPublicPlaceIdentity.Tuple tuple) {
        Plan{new NaverPublicPlaceIdentity.OwnerBindingId(ownerBindingId);java.util.Objects.requireNonNull(tuple);}
    }
    static NaverPublicPlaceIdentity.Tuple tuple(NaverSelectionProofUseCase.Selected selected){
        var content=selected.observation().observation().content();
        if(content.evidenceKind()!=NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL)throw rejected(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDENTITY_CONFLICT);
        return NaverPublicPlaceIdentity.fromProjection(content.name(),content.roadAddress(),content.lotAddress());
    }
    void lock(List<Plan> plans){store.lockPublicPlaces(plans.stream().map(Plan::tuple).toList());}
    record Written(UUID cardId,long revision,String outcome,UUID sourceId,UUID rightsId,UUID rewardGroupId,boolean newRewardGroup,boolean confirmed,UUID ownerBindingId,UUID observationId,boolean restored,boolean newlyAdoptedObservation) {
        boolean rootEligible(){return !restored && ("CREATED".equals(outcome)||"SOURCE_ATTACHED".equals(outcome));}
    }
    Plan prepare(UUID owner,UUID epoch,NaverSelectionProofUseCase.Selected selected,long deadline){
        var original=selected.observation();var confirmation=selected.identityChoice();
        var decision=identities.inspect(owner,epoch,original.observation(),original.floorUnitMatch(),deadline);
        if(decision.identitySelection()!=original.identitySelection()||!decision.identityOptionsSnapshotDigest().equals(original.identityOptionsSnapshotDigest()))throw rejected(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDENTITY_SELECTION_CHANGED);
        var tuple=tuple(selected);
        if(confirmation!=null||original.identitySelection()==NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW)throw rejected(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDENTITY_SELECTION_CHANGED);
        boolean newIdentity=original.identitySelection()==NaverPlaceCandidate.IdentitySelection.NEW;
        UUID placeId=newIdentity?UUID.randomUUID():decision.exactPlaceId();
        var existing=store.card(owner,placeId);
        if(!newIdentity&&existing.isEmpty())throw rejected(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDENTITY_SELECTION_CHANGED);
        if(existing.isPresent())access.require(owner,epoch,rights(NeutralCardRights.all(store,owner,existing.orElseThrow())),false);
        return new Plan(placeId,newIdentity,tuple);
    }
    Written write(UUID owner,UUID epoch,NaverSelectionProofUseCase.Selected selected,Plan plan,String contextKind,UUID contextId,long contextRevision,String sourceEntryId,NeutralPlacePersistenceStore.Source source,Instant now){
        var original=selected.observation();UUID placeId=plan.ownerBindingId();
        var existing=store.card(owner,placeId);boolean newIdentity=plan.newIdentity()&&existing.isEmpty();
        var content=original.observation().content();var identityKeys=identityKeys(owner,content.name(),content.roadAddress(),content.lotAddress());
        boolean clean=original.floorUnitMatch().floor()!=NaverPlaceCandidate.Match.CONFLICTED&&original.floorUnitMatch().unit()!=NaverPlaceCandidate.Match.CONFLICTED;
        String status=newIdentity?(original.identitySelection()==NaverPlaceCandidate.IdentitySelection.NEW&&!identityKeys.isEmpty()&&clean?"CONFIRMED":"PROVISIONAL"):existing.orElseThrow().status();
        if(!newIdentity&&"PROVISIONAL".equals(status)&&original.identitySelection()==NaverPlaceCandidate.IdentitySelection.EXACT&&clean&&!identityKeys.isEmpty()) {
            var old=existing.orElseThrow().observation();if(identityKeys(owner,old.name(),old.roadAddress(),old.lotAddress()).isEmpty())status="CONFIRMED";
        }
        var rewardKeys="CONFIRMED".equals(status)?rewardKeys(owner,content.name(),identityKeys):List.<NeutralPlacePersistenceStore.Key>of();
        var rewards=store.rewards(owner,epoch,rewardKeys);
        for(var reward:rewards)access.require(owner,epoch,rights(reward.rights()),false);
        var groups=rewards.stream().map(NeutralPlacePersistenceStore.Reward::groupId).distinct().toList();if(groups.size()>1)throw rejected(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDENTITY_CONFLICT);
        UUID group=existing.isEmpty()?null:existing.orElseThrow().rewardGroupId();
        if(group!=null&&!groups.isEmpty()&&!group.equals(groups.getFirst()))throw rejected(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDENTITY_CONFLICT);
        boolean newGroup=false;if("CONFIRMED".equals(status)&&group==null&&!rewardKeys.isEmpty()){group=groups.isEmpty()?UUID.randomUUID():groups.getFirst();newGroup=groups.isEmpty();}
        UUID rightsId=UUID.randomUUID(),observationId=UUID.randomUUID(),cardId=existing.isEmpty()?UUID.randomUUID():existing.orElseThrow().cardId();
        store.rights(rightsId,owner,epoch,original.rightsBindings().stream().map(SaveNaverMapPlaceService::right).toList(),now);
        var observation=new NeutralPlacePersistenceStore.Observation(content.name(),content.providerCategoryRaw(),content.libraryCategory().name(),content.categoryPolicyVersion(),content.roadAddress(),content.lotAddress(),
                content.coordinate()==null?null:content.coordinate().lng(),content.coordinate()==null?null:content.coordinate().lat(),content.coordinate()==null?null:content.coordinate().kind().name(),content.websiteUrl(),content.observedPlaceUrl(),content.evidenceKind().name(),original.observation().observationDigest(),original.observation().observedAt(),content.mapActionEvidenceKind().name());
        var shared=new NeutralSharedPlaceSnapshots(store,access).save(owner,epoch,plan.tuple(),observation,original.rightsBindings(),now);
        observation=shared.observation();
        var written=store.mutate(new NeutralPlacePersistenceStore.Mutation(owner,epoch,placeId,newIdentity,status,group,newGroup,rightsId,observationId,observation,
                "CONFIRMED".equals(status)?identityKeys:List.of(),rewardKeys,content.externalAlias()==null?null:content.externalAlias().externalId(),UUID.randomUUID(),cardId,existing.isEmpty(),existing.isEmpty()?0:existing.orElseThrow().revision(),
                contextKind,contextId,contextRevision,selected.observation().candidateId(),selected.candidateSelectionDigest(),sourceEntryId,original.regionMatch().name(),original.floorUnitMatch().floor().name(),original.floorUnitMatch().unit().name(),now,shared.binding()),source);
        boolean restored=existing.isPresent()&&"REMOVED".equals(existing.orElseThrow().storageState());
        boolean adopted=existing.isEmpty()||!sameEnrichmentInput(existing.orElseThrow().observation(),observation);
        return new Written(written.cardId(),written.revision(),written.outcome(),written.sourceId(),rightsId,group,newGroup,"CONFIRMED".equals(status),placeId,observationId,restored,adopted);
    }
    // New UUIDs, timestamps, URL decoration and rights copies do not constitute a new collection input.
    static boolean sameEnrichmentInput(NeutralPlacePersistenceStore.Observation left,NeutralPlacePersistenceStore.Observation right){
        return normalize(left.name()).equals(normalize(right.name()))&&Objects.equals(left.libraryCategory(),right.libraryCategory())
            &&normalize(left.roadAddress()).equals(normalize(right.roadAddress()))&&normalize(left.lotAddress()).equals(normalize(right.lotAddress()));
    }
    private static String normalize(String value){
        return value==null?"":java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
            .replaceAll("[\\u200B\\u200C\\u200D\\uFEFF]","").replaceAll("[\\p{Z}\\s]+"," ").strip().toLowerCase(Locale.ROOT);
    }
    private static RuntimeException rejected(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code code){return new com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Rejected(code);}
}
