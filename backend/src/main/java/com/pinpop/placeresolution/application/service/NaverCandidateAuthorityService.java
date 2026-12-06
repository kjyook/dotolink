package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralIdentityLookupStore;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import java.util.*;
import static com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate.IdentitySelection.*;

/** Read-only public tuple -> same-owner card lookup, including unique legacy lazy binding. */
public final class NaverCandidateAuthorityService implements NaverCandidateAuthorityUseCase {
    private final NeutralIdentityLookupStore store;
    private final NeutralPlaceAccessUseCase access;
    public NaverCandidateAuthorityService(NeutralIdentityLookupStore store,NeutralPlaceAccessUseCase access){this.store=Objects.requireNonNull(store);this.access=Objects.requireNonNull(access);}
    @Override public Decision inspect(UUID owner,UUID epoch,NaverPlaceObservation observation,NaverPlaceCandidate.FloorUnitMatch floor,long deadline) {
        if(!access.state(owner).dataEpoch().equals(epoch))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        var content=observation.content();
        if(content.evidenceKind()!=NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL)throw new Rejected(Code.IDENTITY_CONFLICT);
        var tuple=NaverPublicPlaceIdentity.fromProjection(content.name(),content.roadAddress(),content.lotAddress());
        List<NeutralIdentityLookupStore.Identity> identities;
        try{identities=store.find(owner,epoch,tuple,deadline);}
        catch(NeutralIdentityLookupStore.RightsUnavailable denied){throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}
        catch(RuntimeException unavailable){throw new Rejected(Code.IDENTITY_OPTIONS_UNAVAILABLE);}
        if(identities.size()>1)throw new Rejected(Code.IDENTITY_CONFLICT);
        if(identities.isEmpty())return decision(tuple,null);
        var identity=identities.getFirst();
        access.require(owner,epoch,identity.rights().stream().map(b->new NeutralPlaceAccessUseCase.Binding(
                NeutralPlaceAccessUseCase.Source.valueOf(b.source()),b.rightsProfileId(),b.rightsProfileDigest(),
                b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline())).toList(),false);
        var stored=NaverPublicPlaceIdentity.fromProjection(identity.name(),identity.roadAddress(),identity.lotAddress());
        if(!stored.equals(tuple)||identity.publicPlaceId()!=null&&!identity.publicPlaceId().equals(tuple.publicId().value()))throw new Rejected(Code.IDENTITY_CONFLICT);
        if(NaverPublicPlaceIdentity.poiConflict(identity.longitude(),identity.latitude(),identity.coordinateKind(),
                content.coordinate()==null?null:content.coordinate().lng(),content.coordinate()==null?null:content.coordinate().lat(),
                content.coordinate()==null?null:content.coordinate().kind().name()))throw new Rejected(Code.IDENTITY_CONFLICT);
        if(identity.cardId()==null)throw new Rejected(Code.IDENTITY_OPTIONS_UNAVAILABLE);
        return decision(tuple,identity);
    }
    public record Snapshot(UUID publicPlaceId,String tupleDigest,UUID ownerBindingId,UUID boundPublicPlaceId,UUID privateObservationId,String identityScheme,UUID cardId,long revision,String storageState) {
        @Override public String toString(){return "NaverIdentitySnapshot[redacted]";}
    }
    private static Decision decision(NaverPublicPlaceIdentity.Tuple tuple,NeutralIdentityLookupStore.Identity identity) {
        var snapshot=new Snapshot(tuple.publicId().value(),tuple.digest(),identity==null?null:identity.ownerBindingId(),
                identity==null?null:identity.publicPlaceId(),identity==null?null:identity.privateObservationId(),identity==null?null:identity.identityScheme(),identity==null?null:identity.cardId(),identity==null?0:identity.revision(),identity==null?null:identity.storageState());
        String digest=NaverCandidateFactory.digest(RecoveryJson.encode(snapshot,65536));
        return identity==null?new Decision(NEW,null,null,0,List.of(),digest,false)
                :new Decision(EXACT,identity.ownerBindingId(),identity.cardId(),identity.revision(),List.of(),digest,"ACTIVE".equals(identity.storageState()));
    }
}
