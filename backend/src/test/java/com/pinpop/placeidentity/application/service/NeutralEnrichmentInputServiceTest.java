package com.pinpop.placeidentity.application.service;

import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.port.out.NeutralEnrichmentInputStore;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;
import static com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.*;

class NeutralEnrichmentInputServiceTest {
    static final Instant NOW=Instant.parse("2026-10-17T00:00:00Z");
    static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID(),BINDING=UUID.randomUUID(),INPUT=UUID.randomUUID();
    static final List<String> FIELDS=List.of("categoryPolicyVersion","identityKey","libraryCategory","name","observationDigest","rewardKey","roadAddress","selectionBinding");
    static PlaceRightsProfile profile(boolean query) {
        var caps=EnumSet.of(Capability.DISPLAY,Capability.MAP_DISPLAY,Capability.SELECTED_PROJECTION_PERSISTENCE,Capability.DERIVED_KEY_PERSISTENCE);
        if(query)caps.add(Capability.THIRD_PARTY_EXTRACTION);
        return new PlaceRightsProfile(Source.NAVER_LOCAL,"fixture-input","fixture-account","fixture-app","fixture-evidence","a".repeat(64),caps,FIELDS,NOW.minusSeconds(60),NOW.plusSeconds(3600),NOW.plusSeconds(7200),"fixture-deletion",false,false);
    }
    static NeutralEnrichmentInputStore.Projection projection(UUID id,String name,PlaceRightsProfile profile,boolean covered) {
        var right=profile.bind(FIELDS,NOW);
        return new NeutralEnrichmentInputStore.Projection(id,name,"서울특별시 종로구 종로 1",null,"FOOD","NAVER_LOCAL",List.of(new NeutralEnrichmentInputStore.Right(right.source().name(),right.rightsProfileId(),right.rightsProfileDigest(),right.effectiveFieldAllowlist(),right.validUntil(),right.retentionDeadline())),covered);
    }
    static NeutralEnrichmentInputService service(NeutralEnrichmentInputStore.Inspection data,PlaceRightsProfile current) {
        return new NeutralEnrichmentInputService((o,e,b,i,lock)->data,()->Map.of(Source.NAVER_LOCAL,new NeutralEnrichmentInputService.Configuration(current,"fixture-account","fixture-app")),Clock.fixed(NOW,ZoneOffset.UTC));
    }
    static Request request() { return new Request(OWNER,EPOCH,BINDING,INPUT,true); }
    static NeutralEnrichmentInputStore.Inspection valid(NeutralEnrichmentInputStore.Projection input,NeutralEnrichmentInputStore.Projection current) {
        return new NeutralEnrichmentInputStore.Inspection(true,true,false,input,current,NOW);
    }
    @Test void fixedPolicyInputNeedsNoRegistryAndHasOnlyAFiniteOperationalSnapshotWindow() {
        var b=NaverServicePolicy.bind(Source.NAVER_LOCAL,FIELDS);
        var right=new NeutralEnrichmentInputStore.Right(b.source().name(),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline());
        var p=new NeutralEnrichmentInputStore.Projection(INPUT,"테스트 식당","서울특별시 종로구 종로 1",null,"FOOD","NAVER_LOCAL",List.of(right),true);
        var service=new NeutralEnrichmentInputService((o,e,owner,input,lock)->valid(p,p),Clock.fixed(NOW,ZoneOffset.UTC));
        var result=service.read(request());assertEquals(State.AVAILABLE,result.state());assertEquals(NOW.plusSeconds(86400),result.input().rightsDeadline());
        assertTrue(result.input().permitsQuery(Set.of("name","roadAddress")));assertFalse(result.input().permitsModel(Set.of("name")));
        var finite=projection(INPUT,"테스트 식당",profile(true),true);
        var legacy=new NeutralEnrichmentInputService((o,e,owner,input,lock)->valid(finite,finite),Clock.fixed(NOW,ZoneOffset.UTC));
        assertEquals(State.CAPABILITY_EXPIRED,legacy.read(request()).state());
    }
    @Test void publicWireUuidCannotEnterPrivateSingleOrBatchInput() {
        UUID publicId=NaverPublicPlaceIdentity.fromProjection("샘플카페","서울특별시 중구 세종대로 1",null).publicId().value();
        assertThrows(IllegalArgumentException.class,()->new Request(OWNER,EPOCH,publicId,INPUT,false));
        var service=new NeutralEnrichmentInputService((o,e,b,i,lock)->{throw new AssertionError("public ID reached store");},Map::of,Clock.fixed(NOW,ZoneOffset.UTC));
        assertThrows(IllegalArgumentException.class,()->service.readBatch(OWNER,EPOCH,Map.of(publicId,INPUT)));
    }
    @Test void differentObservationIdWithSameTargetRetainsInputAndNeverGrantsModel() {
        var p=profile(true);var a=projection(INPUT,"테스트 식당",p,true);var b=projection(UUID.randomUUID(),"테스트\u200B 식당",p,true);
        var result=service(valid(a,b),p).read(request());assertEquals(State.AVAILABLE,result.state());
        assertTrue(result.input().permitsQuery(Set.of("name","roadAddress")));assertFalse(result.input().permitsModel(Set.of("name")));
        assertEquals(p.validUntil(),result.input().rightsDeadline());
    }
    @Test void recommendationSelectionUsesOriginalObservationAndOnlyExistingOrMarkedPublicIdentity() {
        var p=profile(true);var original=projection(INPUT,"테스트 식당",p,true);
        UUID publicId=NaverPublicPlaceIdentity.fromProjection(original.name(),original.roadAddress(),original.lotAddress()).publicId().value();
        var latest=projection(UUID.randomUUID(),original.name(),p,true);
        for(boolean cached:List.of(true,false)) {
            var selected=new NeutralEnrichmentInputStore.Projection(original.id(),original.name(),original.roadAddress(),original.lotAddress(),original.category(),original.evidenceKind(),original.rights(),original.covered(),NOW.minusSeconds(30),cached?publicId:null,NaverPublicPlaceIdentity.SCHEME);
            var result=service(valid(selected,latest),p).read(request());
            assertEquals(publicId,result.input().selection().publicPlaceId());
            assertEquals(INPUT,result.input().selection().observationId());
            assertEquals(NOW.minusSeconds(30),result.input().selection().observedAt());
            assertTrue(result.input().permitsRecommendation(Set.of("name","address","category")));
            assertFalse(result.input().permitsModel(Set.of("name")));
        }
        assertNull(service(valid(original,latest),p).read(request()).input().selection());
    }
    @Test void originalQueryGrantIsSeparateFromReadableProjection() {
        var p=profile(false);var a=projection(INPUT,"테스트 식당",p,true);var result=service(valid(a,a),p).read(request());
        assertEquals(State.AVAILABLE,result.state());assertFalse(result.input().permitsQuery(Set.of("name","roadAddress")));
    }
    @Test void realTargetChangeIsStaleEvenWhenObservationIdIsUnchanged() {
        var p=profile(true);var a=projection(INPUT,"테스트 식당",p,true);var b=projection(INPUT,"다른 식당",p,true);
        assertEquals(State.STALE_TARGET,service(valid(a,b),p).read(request()).state());
    }
    @Test void revisionChangeDoesNotReplaceOriginalPin() {
        var old=profile(true);var a=projection(INPUT,"테스트 식당",old,true);
        assertEquals(State.CAPABILITY_EXPIRED,service(valid(a,a),profile(false)).read(request()).state());
    }
    @Test void expiredOriginalBindingSuppressesEvenIfCurrentBindingIsPresent() {
        var p=profile(true);var a=projection(INPUT,"테스트 식당",p,true);
        var data=new NeutralEnrichmentInputStore.Inspection(true,true,false,a,a,p.validUntil());
        assertEquals(State.CAPABILITY_EXPIRED,service(data,p).read(request()).state());
    }
    @Test void incompleteOriginalFieldCoverageIsRejected() {
        var p=profile(true);var a=projection(INPUT,"테스트 식당",p,false);
        assertEquals(State.CAPABILITY_EXPIRED,service(valid(a,a),p).read(request()).state());
    }
    @Test void ownerEpochTombstoneAndRemovedCardHaveDistinctReasons() {
        var p=profile(true);
        assertEquals(State.OWNER_INACTIVE,service(new NeutralEnrichmentInputStore.Inspection(false,false,false,null,null,NOW),p).read(request()).state());
        assertEquals(State.STALE_TARGET,service(new NeutralEnrichmentInputStore.Inspection(true,false,false,null,null,NOW),p).read(request()).state());
        assertEquals(State.CAPABILITY_EXPIRED,service(new NeutralEnrichmentInputStore.Inspection(true,true,true,null,null,NOW),p).read(request()).state());
        assertEquals(State.STALE_TARGET,service(new NeutralEnrichmentInputStore.Inspection(true,true,false,projection(INPUT,"테스트 식당",p,true),null,NOW),p).read(request()).state());
    }
    @Test void databaseFailureIsNotConvertedToAnAbsentResult() {
        var failure=new IllegalStateException("fixture database failure");
        var service=new NeutralEnrichmentInputService((o,e,b,i,lock)->{throw failure;},Map::of,Clock.fixed(NOW,ZoneOffset.UTC));
        assertSame(failure,assertThrows(IllegalStateException.class,()->service.read(request())));
    }
    @Test void invalidStoredCommitmentIsClosedAsRightsFailure() {
        var service=new NeutralEnrichmentInputService((o,e,b,i,lock)->{throw new NeutralEnrichmentInputStore.RightsUnavailable();},Map::of,Clock.fixed(NOW,ZoneOffset.UTC));
        assertEquals(State.CAPABILITY_EXPIRED,service.read(request()).state());
    }
    @Test void wrongAccountBindingIsRejectedAndPrivateInputIsNeverInToString() {
        var p=profile(true);var a=projection(INPUT,"PRIVATE_INPUT_SENTINEL",p,true);
        var service=new NeutralEnrichmentInputService((o,e,b,i,lock)->valid(a,a),()->Map.of(Source.NAVER_LOCAL,new NeutralEnrichmentInputService.Configuration(p,"different","fixture-app")),Clock.fixed(NOW,ZoneOffset.UTC));
        assertEquals(State.CAPABILITY_EXPIRED,service.read(request()).state());
        assertFalse(a.toString().contains("PRIVATE_INPUT_SENTINEL"));assertFalse(request().toString().contains(OWNER.toString()));
    }
}
