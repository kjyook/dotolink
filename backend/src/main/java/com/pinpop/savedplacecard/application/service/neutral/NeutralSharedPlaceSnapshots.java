package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import java.time.Instant;
import java.util.List;

/** Shared cache reuse only after current source rights and the original proof's field scope agree. */
final class NeutralSharedPlaceSnapshots {
    record Selected(NeutralPlacePersistenceStore.Observation observation,NeutralPlacePersistenceStore.SharedBinding binding) { }
    private final NeutralPlacePersistenceStore store;
    private final NeutralPlaceAccessUseCase access;
    NeutralSharedPlaceSnapshots(NeutralPlacePersistenceStore store,NeutralPlaceAccessUseCase access){this.store=store;this.access=access;}
    Selected save(java.util.UUID owner,java.util.UUID epoch,NaverPublicPlaceIdentity.Tuple tuple,
            NeutralPlacePersistenceStore.Observation incoming,List<NeutralPlaceAccessUseCase.Binding> bindings,Instant now){
        var local=bindings.stream().filter(b->b.source()==NeutralPlaceAccessUseCase.Source.NAVER_LOCAL).findFirst()
            .orElseThrow(()->new NeutralPlacePersistenceStore.RightsUnavailable());
        access.requireShared(owner,epoch,local,true);
        var original=content(incoming);NaverPlaceObservation.requireCoverage(original,bindings);
        var core=original.localCore();
        incoming=stored(core,incoming.observedAt());
        requireCoverage(incoming,local);
        var current=store.currentPublicObservation(tuple.publicId()).orElse(null);
        var chosen=incoming;
        java.util.UUID reused=null;
        if(current!=null&&current.right().identityBinding().activeAt(now)&&sameRights(current.right(),local)){
            // PostgreSQL timestamps are floored to microseconds. The matching profile digest commits
            // the original exact deadlines; never extend those deadlines with the stored approximation.
            var cacheRight=new NeutralPlaceAccessUseCase.Binding(local.source(),local.rightsProfileId(),local.rightsProfileDigest(),
                current.right().effectiveFieldAllowlist(),local.validUntil(),local.retentionDeadline());
            access.requireShared(owner,epoch,cacheRight,false);
            requireCoverage(current.observation(),cacheRight);
            var old=current.observation();
            if(!tuple.equals(NaverPublicPlaceIdentity.fromProjection(old.name(),old.roadAddress(),old.lotAddress())))throw conflict();
            if(NaverPublicPlaceIdentity.poiConflict(old.longitude(),old.latitude(),old.coordinateKind(),incoming.longitude(),incoming.latitude(),incoming.coordinateKind()))throw conflict();
            if(local.effectiveFieldAllowlist().containsAll(current.right().effectiveFieldAllowlist())&&current.freshAt(now)&&(old.observedAt().isAfter(incoming.observedAt())||old.observedAt().equals(incoming.observedAt())&&old.observationDigest().compareTo(incoming.observationDigest())>=0)){
                // A fresh lookup is never replaced by an older cached observation.
                chosen=old;reused=current.observationId();
            }
        }
        if(reused==null)reused=store.shareObservation(tuple,incoming,SaveNaverMapPlaceService.right(local));
        if(original.mapActionEvidenceKind()==NaverPlaceCandidate.EvidenceKind.SERP_ADDRESS_BLOCK&&chosen.observedPlaceUrl()==null){
            var p=content(chosen);
            var linked=new NaverPlaceObservation.Content(p.name(),p.providerCategoryRaw(),p.libraryCategory(),p.categoryPolicyVersion(),p.roadAddress(),p.lotAddress(),p.coordinate(),original.externalAlias(),p.websiteUrl(),original.observedPlaceUrl(),p.evidenceKind(),original.mapActionEvidenceKind());
            NaverPlaceObservation.requireCoverage(linked,bindings);chosen=stored(linked,chosen.observedAt());
        }
        return new Selected(chosen,new NeutralPlacePersistenceStore.SharedBinding(tuple.publicId(),reused));
    }
    private static boolean sameRights(NeutralPlacePersistenceStore.Right old,NeutralPlaceAccessUseCase.Binding current){
        return "NAVER_LOCAL".equals(old.source())&&old.rightsProfileId().equals(current.rightsProfileId())
            &&old.rightsProfileDigest().equals(current.rightsProfileDigest())&&old.validUntil().equals(current.validUntil().truncatedTo(java.time.temporal.ChronoUnit.MICROS))
            &&old.retentionDeadline().equals(current.retentionDeadline().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
    }
    private static void requireCoverage(NeutralPlacePersistenceStore.Observation o,NeutralPlaceAccessUseCase.Binding rights){
        if(!"NAVER_LOCAL".equals(o.evidenceKind())||!"NAVER_LOCAL".equals(o.mapActionEvidenceKind()))throw conflict();
        NaverPlaceObservation.requireCoverage(content(o),List.of(rights));
    }
    static NaverPlaceObservation.Content content(NeutralPlacePersistenceStore.Observation o){
        NaverPlaceCandidate.Coordinate coordinate=o.longitude()==null?null:new NaverPlaceCandidate.Coordinate(o.latitude(),o.longitude(),NaverPlaceCandidate.CoordinateKind.valueOf(o.coordinateKind()));
        NaverPlaceCandidate.Alias alias=null;
        if(o.observedPlaceUrl()!=null){String path=java.net.URI.create(o.observedPlaceUrl()).getPath();alias=new NaverPlaceCandidate.Alias("NAVER",path.startsWith("/p/entry/place/")?path.split("/")[4]:path.split("/")[2]);}
        return new NaverPlaceObservation.Content(o.name(),o.providerCategoryRaw(),NaverPlaceCandidate.LibraryCategory.valueOf(o.libraryCategory()),o.categoryPolicyVersion(),o.roadAddress(),o.lotAddress(),coordinate,alias,o.websiteUrl(),o.observedPlaceUrl(),NaverPlaceCandidate.EvidenceKind.valueOf(o.evidenceKind()),NaverPlaceCandidate.EvidenceKind.valueOf(o.mapActionEvidenceKind()));
    }
    private static NeutralPlacePersistenceStore.Observation stored(NaverPlaceObservation.Content p,Instant observed){
        return new NeutralPlacePersistenceStore.Observation(p.name(),p.providerCategoryRaw(),p.libraryCategory().name(),p.categoryPolicyVersion(),p.roadAddress(),p.lotAddress(),p.coordinate()==null?null:p.coordinate().lng(),p.coordinate()==null?null:p.coordinate().lat(),p.coordinate()==null?null:p.coordinate().kind().name(),p.websiteUrl(),p.observedPlaceUrl(),p.evidenceKind().name(),p.digest(),observed,p.mapActionEvidenceKind().name());
    }
    private static NeutralPlacePersistenceStore.Rejected conflict(){return new NeutralPlacePersistenceStore.Rejected(NeutralPlacePersistenceStore.Code.IDENTITY_CONFLICT);}
}
