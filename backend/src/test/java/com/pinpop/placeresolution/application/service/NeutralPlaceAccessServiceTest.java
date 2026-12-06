package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.*;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralPlaceAuthorityStore;
import com.pinpop.placeidentity.application.port.in.PlaceRightsProfile;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;

class NeutralPlaceAccessServiceTest {
    private static final Instant NOW=Instant.parse("2026-10-15T05:00:00Z");
    @Test void sameProfileIdWithDifferentRevisionAllowlistOrAccountIsRejected() {
        UUID epoch=UUID.randomUUID(),owner=UUID.randomUUID();
        var current=new AtomicReference<>(configuration("a".repeat(64),List.of("name"),"account"));
        var service=new NeutralPlaceAccessService(o->new NeutralPlaceAuthorityStore.Snapshot(epoch,0,true,false),()->Map.of(Source.NAVER_LOCAL,current.get()),()->true,Clock.fixed(NOW,ZoneOffset.UTC));
        var binding=service.bind(owner,epoch,Source.NAVER_LOCAL,List.of("name"));
        assertThat(service.require(owner,epoch,List.of(binding),true).dataEpoch()).isEqualTo(epoch);
        current.set(configuration("b".repeat(64),List.of("name"),"account"));
        assertThatThrownBy(()->service.require(owner,epoch,List.of(binding),false)).isInstanceOfSatisfying(Rejected.class,r->assertThat(r.code()).isEqualTo(Code.PLACE_DATA_RIGHTS_UNAVAILABLE));
        current.set(configuration("a".repeat(64),List.of("lotAddress"),"account"));
        assertThatThrownBy(()->service.require(owner,epoch,List.of(binding),false)).isInstanceOf(Rejected.class);
        current.set(new NeutralPlaceAccessService.Configuration(configuration("a".repeat(64),List.of("name"),"account").profile(),"other-account","app"));
        assertThatThrownBy(()->service.require(owner,epoch,List.of(binding),false)).isInstanceOf(Rejected.class);
    }
    @Test void producerOffStillPermitsCurrentReaderAndEpochChangeRejectsReplay() {
        UUID epoch=UUID.randomUUID(),owner=UUID.randomUUID();var currentEpoch=new AtomicReference<>(epoch);var producer=new AtomicBoolean(true);
        var service=new NeutralPlaceAccessService(o->new NeutralPlaceAuthorityStore.Snapshot(currentEpoch.get(),1,true,true),()->Map.of(Source.NAVER_LOCAL,configuration("a".repeat(64),List.of("name"),"account")),producer::get,Clock.fixed(NOW,ZoneOffset.UTC));
        var binding=service.bind(owner,epoch,Source.NAVER_LOCAL,List.of("name"));producer.set(false);
        assertThat(service.require(owner,epoch,List.of(binding),false).rightsPurged()).isTrue();
        assertThat(service.readableState(owner).producerEnabled()).isFalse();
        assertThatThrownBy(()->service.require(owner,epoch,List.of(binding),true)).isInstanceOfSatisfying(Rejected.class,r->assertThat(r.code()).isEqualTo(Code.PLACE_PRODUCER_UNAVAILABLE));
        currentEpoch.set(UUID.randomUUID());
        assertThatThrownBy(()->service.require(owner,epoch,List.of(binding),false)).isInstanceOfSatisfying(Rejected.class,r->assertThat(r.code()).isEqualTo(Code.PLACE_DATA_EPOCH_CHANGED));
    }
    @Test void expiryAndAnyInvalidSourceBlockTheWholeMixedRead() {
        UUID epoch=UUID.randomUUID(),owner=UUID.randomUUID();
        var service=new NeutralPlaceAccessService(o->new NeutralPlaceAuthorityStore.Snapshot(epoch,1,true,false),()->Map.of(Source.NAVER_LOCAL,configuration("a".repeat(64),List.of("name"),"account")),()->true,Clock.fixed(NOW,ZoneOffset.UTC));
        var valid=service.bind(owner,epoch,Source.NAVER_LOCAL,List.of("name"));
        var missing=new Binding(Source.NAVER_SERP_DISCOVERY,"same-id","a".repeat(64),List.of("name"),NOW.plusSeconds(60),NOW.plusSeconds(60));
        assertThatThrownBy(()->service.require(owner,epoch,List.of(valid,missing),false)).isInstanceOf(Rejected.class);
        var expired=new NeutralPlaceAccessService(o->new NeutralPlaceAuthorityStore.Snapshot(epoch,1,true,false),()->Map.of(Source.NAVER_LOCAL,configuration("a".repeat(64),List.of("name"),"account")),()->true,Clock.fixed(NOW.plusSeconds(3600),ZoneOffset.UTC));
        assertThatThrownBy(()->expired.require(owner,epoch,List.of(valid),false)).isInstanceOf(Rejected.class);
        assertThatThrownBy(()->expired.readableState(owner)).isInstanceOf(Rejected.class);
        assertThatThrownBy(()->service.bind(owner,epoch,Source.NAVER_LOCAL,List.of("coordinate"))).isInstanceOf(Rejected.class);
    }
    @Test void sharedReuseRequiresItsOwnCapabilityEvenForAnOtherwiseReadablePrivateGrant() {
        UUID epoch=UUID.randomUUID(),owner=UUID.randomUUID();var good=configuration("a".repeat(64),List.of("name"),"account");var p=good.profile();var caps=EnumSet.copyOf(p.capabilities());caps.remove(NeutralPlaceContracts.Capability.SHARED_PROJECTION_REUSE);
        var limited=new PlaceRightsProfile(p.source(),p.id(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),caps,p.fieldAllowlist(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),false,false);
        var service=new NeutralPlaceAccessService(o->new NeutralPlaceAuthorityStore.Snapshot(epoch,0,true,false),()->Map.of(Source.NAVER_LOCAL,new NeutralPlaceAccessService.Configuration(limited,"account","app")),()->true,Clock.fixed(NOW,ZoneOffset.UTC));
        var old=limited.bind(List.of("name"),NOW);var binding=new Binding(Source.NAVER_LOCAL,old.rightsProfileId(),old.rightsProfileDigest(),old.effectiveFieldAllowlist(),old.validUntil(),old.retentionDeadline());
        assertThat(service.require(owner,epoch,List.of(binding),false).dataEpoch()).isEqualTo(epoch);
        assertThatThrownBy(()->service.bind(owner,epoch,Source.NAVER_LOCAL,List.of("name"))).isInstanceOf(Rejected.class);
        assertThatThrownBy(()->service.requireShared(owner,epoch,binding,false)).isInstanceOf(Rejected.class);
    }
    static NeutralPlaceAccessService.Configuration configuration(String digest,List<String> fields,String account) {
        var profile=new PlaceRightsProfile(NeutralPlaceContracts.Source.NAVER_LOCAL,"same-id",account,"app","synthetic-evidence",digest,
                EnumSet.allOf(NeutralPlaceContracts.Capability.class),fields,NOW.minusSeconds(1),NOW.plusSeconds(3600),NOW.plusSeconds(7200),"purge-expired",false,false);
        return new NeutralPlaceAccessService.Configuration(profile,account,"app");
    }
}
