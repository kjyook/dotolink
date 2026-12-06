package com.pinpop.placeenrichment.infrastructure.persistence;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;

class NeutralEnrichmentJsonCodecTest {
    final NeutralEnrichmentJsonCodec codec=new NeutralEnrichmentJsonCodec();
    @Test void exactRoundTripAndNoRawFields(){
        var result=NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,Instant.parse("2026-10-17T00:00:00Z"));String json=codec.writeResult(result);
        assertThat(codec.readResult(json)).isEqualTo(result);
        assertThatThrownBy(()->codec.readResult(json.substring(0,json.length()-1)+",\"freshness\":null}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->codec.readResult(json+" {} ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->codec.readResult(json.replace("\"status\":\"FAILED\"","\"status\":\"FAILED\",\"status\":\"FAILED\""))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->codec.readResult(json.replace("\"description\":null","\"description\":{}"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->codec.readResult(json.replace("SOURCE_INCOMPLETE","https://signed.invalid/?token=sentinel"))).hasMessage("invalid neutral enrichment JSON");
    }
    @Test void ProfileDigestAndBudgetAndUnknownCallsRoundTrip(){
        var pins=NeutralEnrichmentDatabaseFixture.pins();String profiles=codec.writeProfiles(pins.prospectiveAuthorizations());
        assertThat(codec.readProfiles(profiles)).isEqualTo(pins.prospectiveAuthorizations());
        assertThatThrownBy(()->codec.readProfiles(profiles.replace("fixture-account","changed-account"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(codec.readBudget(codec.writeBudget(pins.budget()))).isEqualTo(pins.budget());
        var calls=List.of(NeutralEnrichmentCall.reserve(Operation.TAVILY_SEARCH,0,new BigDecimal("0.01"),List.of(UUID.randomUUID())));
        assertThat(codec.readCalls(codec.writeCalls(calls))).isEqualTo(calls);
        assertThatThrownBy(()->codec.readCalls(codec.writeCalls(calls).replace("\"ordinal\":0","\"ordinal\":0.5"))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void explicitlyOptedInElevenCapabilityProfileKeepsItsRevisionAndSortedClosedShape(){
        var profile=NeutralEnrichmentDatabaseFixture.recommendationProfile(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML);
        var legacy=NeutralEnrichmentDatabaseFixture.profile(profile.source());
        assertThat(profile.capabilities()).hasSize(11);
        assertThat(profile.revisionDigest()).isNotEqualTo(legacy.revisionDigest());
        String json=codec.writeProfiles(List.of(profile));
        assertThat(codec.readProfiles(json)).containsExactly(profile);
        assertThat(profile.permitsRecommendation("description",Instant.parse("2026-10-23T00:00:00Z"))).isTrue();
        assertThatThrownBy(()->codec.readProfiles(json.replace("RECOMMENDATION_PUBLIC_INPUT","UNKNOWN_CAPABILITY"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->codec.readProfiles(json.replace("RECOMMENDATION_PUBLIC_INPUT","QUERY_INPUT"))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void legacyAndSharedProfilesDoNotAcquireRecommendationPermission(){
        var p=NeutralEnrichmentDatabaseFixture.pins().prospectiveAuthorizations().getFirst();
        var flag=EnrichmentSourceProfile.Capability.RECOMMENDATION_PUBLIC_INPUT;
        var legacy=new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),
                p.capabilities().stream().filter(c->c!=flag).toList(),p.fieldAllowlist(),p.queryInputFieldAllowlist(),p.derivedOutputFieldAllowlist());
        assertThat(codec.readProfiles(codec.writeProfiles(List.of(legacy)))).containsExactly(legacy);
        assertThat(legacy.permitsRecommendation("keywords",Instant.parse("2026-10-23T00:00:00Z"))).isFalse();
        var grant=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,true,null,
                new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null));
        var shared=new SharedEnrichmentSourceProfile(p.source(),grant,grant);
        assertThat(shared.capabilities()).doesNotContain(flag);
        assertThat(shared.permits(flag,List.of("name"),Instant.parse("2026-10-23T00:00:00Z"))).isFalse();
    }
}
