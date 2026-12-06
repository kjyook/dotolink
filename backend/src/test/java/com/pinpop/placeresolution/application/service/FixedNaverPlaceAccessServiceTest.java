package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralPlaceAuthorityStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.*;

class FixedNaverPlaceAccessServiceTest {
    @Test void policyNeedsNoJsonButOwnerEpochProducerAndSignatureBindingsAreStillMandatory() {
        UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID();var producer=new AtomicBoolean(true);
        var access=new NeutralPlaceAccessService(who->{assertThat(who).isEqualTo(owner);return new NeutralPlaceAuthorityStore.Snapshot(epoch,1,producer.get(),false);},producer::get,Clock.systemUTC());
        var b=access.bind(owner,epoch,Source.NAVER_LOCAL,List.of("name"));
        assertThat(access.requireShared(owner,epoch,b,true).dataEpoch()).isEqualTo(epoch);
        var finite=new Binding(b.source(),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),Instant.now().plusSeconds(30),Instant.now().plusSeconds(60));
        assertThatThrownBy(()->access.require(owner,epoch,List.of(finite),false)).isInstanceOfSatisfying(Rejected.class,e->assertThat(e.code()).isEqualTo(Code.PLACE_DATA_RIGHTS_UNAVAILABLE));
        assertThatThrownBy(()->access.require(owner,UUID.randomUUID(),List.of(b),false)).isInstanceOfSatisfying(Rejected.class,e->assertThat(e.code()).isEqualTo(Code.PLACE_DATA_EPOCH_CHANGED));
        producer.set(false);assertThat(access.readableState(owner).producerEnabled()).isFalse();assertThat(access.require(owner,epoch,List.of(b),false).dataEpoch()).isEqualTo(epoch);
        assertThatThrownBy(()->access.bind(owner,epoch,Source.NAVER_LOCAL,List.of("name"))).isInstanceOfSatisfying(Rejected.class,e->assertThat(e.code()).isEqualTo(Code.PLACE_PRODUCER_UNAVAILABLE));
    }
}
