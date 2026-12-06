package com.pinpop.savedplacecard.application.service.neutral;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.*;
import org.junit.jupiter.api.Test;
class NeutralSharedPlaceSnapshotsTest {
    final Instant now=Instant.parse("2026-10-16T12:00:00Z");final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID(),cachedId=UUID.randomUUID(),newId=UUID.randomUUID();
    final NeutralPlacePersistenceStore store=mock(NeutralPlacePersistenceStore.class);final NeutralPlaceAccessUseCase access=mock(NeutralPlaceAccessUseCase.class);
    final NeutralSharedPlaceSnapshots service=new NeutralSharedPlaceSnapshots(store,access);
    final List<String> fields=NeutralPlaceContracts.PROJECTION_FIELDS.stream().sorted().toList();
    NeutralPlaceAccessUseCase.Binding binding(String digest){return new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,"profile",digest,fields,now.plusSeconds(3600),now.plusSeconds(7200));}
    Observation observation(Instant at,String website){var content=new NaverPlaceObservation.Content("카페든",null,NaverPlaceCandidate.LibraryCategory.OTHER,"saved-place-library-category.v2","대구 중구 동성로4길 113-8",null,null,null,website,null,NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL);return new Observation(content.name(),null,"OTHER",content.categoryPolicyVersion(),content.roadAddress(),null,null,null,null,website,null,"NAVER_LOCAL",content.digest(),at);}
    Right right(NeutralPlaceAccessUseCase.Binding b){return new Right(b.source().name(),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline());}
    NaverPublicPlaceIdentity.Tuple tuple(){return NaverPublicPlaceIdentity.fromProjection("카페든","대구 중구 동성로4길 113-8",null);}
    @Test void fresherWholeProjectionIsReusedWithoutExtendingItsClockOrLeakingPrivateAcquisitionData(){
        var current=observation(now.minusSeconds(30),"https://new.example");var b=binding("a".repeat(64));when(store.currentPublicObservation(tuple().publicId())).thenReturn(Optional.of(new SharedObservation(cachedId,current,right(b))));
        var selected=service.save(owner,epoch,tuple(),observation(now.minusSeconds(60),"https://old.example"),List.of(b),now);
        assertThat(selected.observation()).isEqualTo(current);assertThat(selected.binding().observationId()).isEqualTo(cachedId);assertThat(selected.observation().observedAt()).isEqualTo(now.minusSeconds(30));verify(store,never()).shareObservation(any(),any(),any());verify(access).requireShared(owner,epoch,b,true);verify(access).requireShared(owner,epoch,b,false);
    }
    @Test void freshIncomingObservationNeverGetsReplacedByAnOlderCache(){
        var b=binding("a".repeat(64));var incoming=observation(now,"https://new.example");when(store.currentPublicObservation(tuple().publicId())).thenReturn(Optional.of(new SharedObservation(cachedId,observation(now.minusSeconds(10),"https://old.example"),right(b))));when(store.shareObservation(any(),any(),any())).thenReturn(newId);
        var selected=service.save(owner,epoch,tuple(),incoming,List.of(b),now);assertThat(selected.observation()).isEqualTo(incoming);assertThat(selected.binding().observationId()).isEqualTo(newId);
    }
    @Test void exactTtlAndRightsDeadlineAreClosedAndHitsDoNotRefreshThem(){
        var b=binding("a".repeat(64));var cached=new SharedObservation(cachedId,observation(now.minusSeconds(86400),null),right(b));assertThat(cached.freshAt(now.minusNanos(1))).isTrue();assertThat(cached.freshAt(now)).isFalse();
        assertThat(new SharedObservation(cachedId,observation(now.minusSeconds(10),null),new Right("NAVER_LOCAL","profile",b.rightsProfileDigest(),fields,now,now.plusSeconds(10))).freshAt(now)).isFalse();
        assertThat(new SharedObservation(cachedId,observation(now.minusSeconds(10),null),new Right("NAVER_LOCAL","profile",b.rightsProfileDigest(),fields,now.plusSeconds(10),now)).freshAt(now)).isFalse();
        when(store.currentPublicObservation(tuple().publicId())).thenReturn(Optional.of(cached));when(store.shareObservation(any(),any(),any())).thenReturn(newId);
        assertThat(service.save(owner,epoch,tuple(),observation(now.minusSeconds(86401),"https://incoming.example"),List.of(b),now).binding().observationId()).isEqualTo(newId);
    }
    @Test void aDifferentRightsRevisionCannotAuthorizeReuseOfAnOlderGrant(){
        var old=binding("a".repeat(64));var current=binding("b".repeat(64));when(store.currentPublicObservation(tuple().publicId())).thenReturn(Optional.of(new SharedObservation(cachedId,observation(now,null),right(old))));when(store.shareObservation(any(),any(),any())).thenReturn(newId);
        assertThat(service.save(owner,epoch,tuple(),observation(now.minusSeconds(1),"https://current.example"),List.of(current),now).binding().observationId()).isEqualTo(newId);verify(access,never()).requireShared(owner,epoch,old,false);
    }
    @Test void actualCurrentRightsPermitAFullScopeHitButNeverPromoteFieldsAbsentFromTheIncomingProof() {
        var profile=new PlaceRightsProfile(NeutralPlaceContracts.Source.NAVER_LOCAL,"profile","account","app","synthetic","a".repeat(64),EnumSet.allOf(NeutralPlaceContracts.Capability.class),fields,now.minusSeconds(3600),now.plusSeconds(3600),now.plusSeconds(7200),"purge",false,false);
        var authority=new com.pinpop.placeresolution.application.service.NeutralPlaceAccessService(o->new com.pinpop.placeresolution.application.port.out.neutral.NeutralPlaceAuthorityStore.Snapshot(epoch,0,true,false),()->Map.of(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,new com.pinpop.placeresolution.application.service.NeutralPlaceAccessService.Configuration(profile,"account","app")),()->true,Clock.fixed(now,ZoneOffset.UTC));
        var full=authority.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,fields);var cached=observation(now.minusSeconds(1),"https://cached.example");when(store.currentPublicObservation(tuple().publicId())).thenReturn(Optional.of(new SharedObservation(cachedId,cached,right(full))));
        var real=new NeutralSharedPlaceSnapshots(store,authority);var hit=real.save(owner,epoch,tuple(),observation(now.minusSeconds(2),"https://incoming.example"),List.of(full),now);assertThat(hit.binding().observationId()).isEqualTo(cachedId);assertThat(hit.observation().observedAt()).isEqualTo(now.minusSeconds(1));
        var narrow=authority.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,fields.stream().filter(f->!f.equals("websiteUrl")).toList());when(store.shareObservation(any(),any(),any())).thenReturn(newId);
        var miss=real.save(owner,epoch,tuple(),observation(now.minusSeconds(2),null),List.of(narrow),now);assertThat(miss.binding().observationId()).isEqualTo(newId);assertThat(miss.observation().websiteUrl()).isNull();
    }
    @Test void missingOrRevokedSharedAuthorityFailsBeforeAnyPublicWrite(){
        var b=binding("a".repeat(64));doThrow(new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE)).when(access).requireShared(owner,epoch,b,true);
        assertThatThrownBy(()->service.save(owner,epoch,tuple(),observation(now,null),List.of(b),now)).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);verifyNoInteractions(store);
    }
}
