package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class SharedEnrichmentPolicyTest {
    static SharedEnrichmentSourceProfile shared(Source source){var grant=new Grant(Use.ENABLED,true,null,new Retention(Mode.NONE,null,null));return new SharedEnrichmentSourceProfile(source,grant,grant);}
    final Instant now=Instant.parse("2026-10-22T00:00:00Z");
    @Test void sharedCodecDoesNotAcceptOrSynthesizeLegacyProfiles(){
        var codec=new SharedEnrichmentJsonCodec();var pin=shared(Source.NAVER_PUBLIC_HTML);String raw=codec.writeProfiles(List.of(pin));assertThat(codec.readProfiles(raw)).containsExactly(pin);
        assertThatThrownBy(()->codec.readProfiles(new NeutralEnrichmentJsonCodec().writeProfiles(List.of(NeutralEnrichmentDatabaseFixture.profile(Source.NAVER_PUBLIC_HTML))))).isInstanceOf(IllegalArgumentException.class);
        for(String invalid:List.of(raw+"{}",raw.replace("\"collect\":true","\"collect\":true,\"collect\":false"),raw.replace("ENABLED","UNKNOWN"),raw.replace("\"mode\":\"NONE\"","\"mode\":\"NONE\",\"seconds\":1")))assertThatThrownBy(()->codec.readProfiles(invalid)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void ninetyDaysControlsRecollectionAndDoesNotEndDisplay(){
        var naver=shared(Source.NAVER_PUBLIC_HTML);var uses=List.of(new SharedEnrichmentPolicy.Use(naver,Set.of("parking"),false,now,null,false));
        Instant end=SharedEnrichmentPolicy.freshUntil(now,uses);assertThat(end).isEqualTo(now.plusSeconds(7776000));
        assertThat(SharedEnrichmentPolicy.decide(false,end,null,true,end.minusSeconds(1))).isEqualTo(SharedEnrichmentPolicy.Decision.CACHE_HIT);
        assertThat(SharedEnrichmentPolicy.decide(false,end,null,true,end)).isEqualTo(SharedEnrichmentPolicy.Decision.SCHEDULED);
        assertThat(SharedEnrichmentPolicy.displayable(uses,List.of(naver),end.plusSeconds(1))).isTrue();assertThat(SharedEnrichmentPolicy.displayUntil(uses)).isNull();
        assertThat(SharedEnrichmentPolicy.rootFreshness(end,List.of(now.minusSeconds(1)))).isEqualTo(end);
    }
    @Test void collectionPauseKeepsExistingContentAndStopsEveryAcquisition(){
        var old=shared(Source.NAVER_PUBLIC_HTML);var paused=new SharedEnrichmentSourceProfile(old.source(),new Grant(Use.ENABLED,false,null,new Retention(Mode.NONE,null,null)),new Grant(Use.ENABLED,false,null,new Retention(Mode.NONE,null,null)));
        assertThat(new SharedEnrichmentPolicy.Use(old,Set.of("parking"),false,now,null,false).displayable(List.of(paused),now)).isTrue();
        for(var op:EnrichmentSourceProfile.Capability.values())assertThat(paused.permits(op,List.of("name"),now)).isFalse();
        assertThat(paused.permitsQuery(List.of("name","address"),now)).isFalse();assertThat(paused.permitsDerived("description",now)).isFalse();
    }
    @Test void jointFieldDisplayChecksTheExecutionAuthorityWithoutRequiringNewCollection(){
        var old=shared(Source.NAVER_PUBLIC_HTML);
        var paused=new SharedEnrichmentSourceProfile(old.source(),new Grant(Use.ENABLED,false,null,new Retention(Mode.NONE,null,null)),old.images());
        var used=new SharedEnrichmentPolicy.Use(old,Set.of("introduction"),false,now,null,false,true);
        assertThat(old.fieldAllowlist()).doesNotContain("introduction");
        assertThat(used.authority().fieldAllowlist()).contains("introduction");
        assertThat(used.displayable(List.of(paused),now)).isTrue();
        assertThat(new SharedJointSourceAuthority(paused).permits(EnrichmentSourceProfile.Capability.MODEL_INPUT,Set.of("introduction"),now)).isFalse();
        assertThat(new SharedEnrichmentPolicy.Use(old,Set.of("invented"),false,now,null,false,true).displayable(List.of(old),now)).isFalse();
        assertThat(new SharedEnrichmentPolicy.Use(old,Set.of("introduction"),true,now,null,false,true).displayable(List.of(old),now)).isFalse();
        assertThat(new SharedEnrichmentPolicy.Use(old,Set.of("introduction"),false,now,null,true,true).displayable(List.of(old),now)).isFalse();
        var stopped=new SharedEnrichmentSourceProfile(old.source(),new Grant(Use.STOPPED,false,null,null),old.images());
        assertThat(used.displayable(List.of(stopped),now)).isFalse();
        var expires=new SharedEnrichmentSourceProfile(old.source(),new Grant(Use.ENABLED,false,now.plusSeconds(1),new Retention(Mode.NONE,null,null)),old.images());
        assertThat(used.displayable(List.of(expires),now)).isTrue();assertThat(used.displayable(List.of(expires),now.plusSeconds(1))).isFalse();
    }
    @Test void actualFiniteBoundAndDurableRevocationOverrideFallback(){
        var old=shared(Source.NAVER_PUBLIC_HTML);var shorter=new Grant(Use.ENABLED,true,now.plusSeconds(10),new Retention(Mode.NONE,null,null));var current=new SharedEnrichmentSourceProfile(old.source(),shorter,shorter);
        var use=new SharedEnrichmentPolicy.Use(old,Set.of("parking"),false,now,null,false);assertThat(use.displayable(List.of(current),now.plusSeconds(9))).isTrue();assertThat(use.displayable(List.of(current),now.plusSeconds(10))).isFalse();
        assertThat(new SharedEnrichmentPolicy.Use(old,Set.of("parking"),false,now,null,true).displayable(List.of(old),now)).isFalse();
        assertThat(use.displayable(List.of(shared(Source.TAVILY_WEB)),now)).isFalse();
    }
    @Test void imageMaxAgeUsesActualFirstReservationAndExpiresAtExactBoundary(){
        var old=shared(Source.NAVER_PUBLIC_HTML);
        var finite=new Grant(Use.ENABLED,true,null,new Retention(Mode.MAX_AGE,null,86400L));
        var source=new SharedEnrichmentSourceProfile(old.source(),old.information(),finite);
        var use=new SharedEnrichmentPolicy.Use(source,Set.of("photoCandidates"),true,now,finite.displayUntil(now),false);
        assertThat(use.displayUntil()).isEqualTo(now.plusSeconds(86400));
        assertThat(use.displayable(List.of(source),now)).isTrue();
        assertThat(use.displayable(List.of(source),now.plusSeconds(86399))).isTrue();
        assertThat(use.displayable(List.of(source),now.plusSeconds(86400))).isFalse();
        assertThat(use.effectiveUntil(List.of(old))).isEqualTo(now.plusSeconds(86400));
    }
    @Test void negativeCooldownIsIndependentOfPhotoSuccess(){
        assertThat(SharedEnrichmentPolicy.cooldown("EMPTY","READY",now)).isEqualTo(now.plusSeconds(86400));assertThat(SharedEnrichmentPolicy.cooldown("EMPTY","FAILED",now)).isEqualTo(now.plusSeconds(60));
        assertThat(SharedEnrichmentPolicy.cooldown("FAILED","READY",now)).isEqualTo(now.plusSeconds(60));assertThat(SharedEnrichmentPolicy.cooldown("READY","FAILED",now)).isEqualTo(now.plusSeconds(60));
        assertThat(SharedEnrichmentPolicy.decide(true,null,null,false,now)).isEqualTo(SharedEnrichmentPolicy.Decision.JOINED);
        assertThat(SharedEnrichmentPolicy.decide(false,null,now.plusSeconds(1),true,now)).isEqualTo(SharedEnrichmentPolicy.Decision.COOLDOWN);assertThat(SharedEnrichmentPolicy.decide(false,null,now,true,now)).isEqualTo(SharedEnrichmentPolicy.Decision.SCHEDULED);
    }
    @Test void failureCooldownOpensAtSixtySecondsWithoutOverridingAuthorityOrEmptyPolicy(){
        var retry=SharedEnrichmentPolicy.cooldown("FAILED","EMPTY",now);
        assertThat(retry).isEqualTo(now.plusSeconds(60));
        assertThat(SharedEnrichmentPolicy.decide(false,null,retry,true,now.plusMillis(59999))).isEqualTo(SharedEnrichmentPolicy.Decision.COOLDOWN);
        assertThat(SharedEnrichmentPolicy.decide(false,null,retry,true,now.plusSeconds(60))).isEqualTo(SharedEnrichmentPolicy.Decision.SCHEDULED);
        assertThat(SharedEnrichmentPolicy.decide(false,null,retry,false,now.plusSeconds(60))).isEqualTo(SharedEnrichmentPolicy.Decision.SKIPPED);
        assertThat(SharedEnrichmentPolicy.cooldown("READY","EMPTY",now)).isEqualTo(now.plusSeconds(86400));
        assertThat(SharedEnrichmentPolicy.cooldown("READY","READY",now)).isNull();
        assertThat(SharedEnrichmentPolicy.cooldown("SKIPPED","SKIPPED",now)).isNull();
    }
}
