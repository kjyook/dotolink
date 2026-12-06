package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import static org.assertj.core.api.Assertions.*;

class NaverMinimalAuthorityTest {
    @Test void rawRequiresAnExplicitNaverModelGrantAndCannotBecomeQueryOrPersistenceAuthority(){
        var original=NaverJointIntroductionTest.profile(Source.NAVER_PUBLIC_HTML,true,true);var fields=new TreeSet<>(original.fieldAllowlist());fields.add("htmlDocument");
        var raw=new EnrichmentSourceProfile(original.source(),original.profileId(),original.accountBinding(),original.appBinding(),original.evidenceReference(),original.evidenceDigest(),original.validFrom(),original.validUntil(),original.retentionDeadline(),original.deletionObligation(),original.capabilities(),List.copyOf(fields),original.queryInputFieldAllowlist(),original.derivedOutputFieldAllowlist());
        var now=NaverJointIntroductionTest.NOW;
        assertThat(original.permits(Capability.MODEL_INPUT,Set.of("htmlDocument"),now)).isFalse();
        assertThat(raw.permits(Capability.MODEL_INPUT,Set.of("htmlDocument"),now)).isTrue();
        for(var capability:Capability.values())if(capability!=Capability.MODEL_INPUT)assertThat(raw.permits(capability,Set.of("htmlDocument"),now)).isFalse();
        assertThat(raw.rawPersistence()).isFalse();
        assertThatThrownBy(()->new EnrichmentSourceProfile(Source.TAVILY_WEB,raw.profileId(),raw.accountBinding(),raw.appBinding(),raw.evidenceReference(),raw.evidenceDigest(),raw.validFrom(),raw.validUntil(),raw.retentionDeadline(),raw.deletionObligation(),raw.capabilities(),raw.fieldAllowlist(),List.of("address","name"),raw.derivedOutputFieldAllowlist())).isInstanceOf(IllegalArgumentException.class);
        var request=new NeutralEnrichmentDispatch(Operation.MODEL_MAP,Map.of(Source.NAVER_PUBLIC_HTML,Set.of("htmlDocument")),Set.of(),Set.of("name","address"),Set.of(),NeutralEnrichmentDispatch.Purpose.JOINT_NAVER);
        assertThat(request.permits(Map.of(Source.NAVER_PUBLIC_HTML,raw),now)).isTrue();assertThat(request.permits(Map.of(Source.NAVER_PUBLIC_HTML,original),now)).isFalse();
        assertThat(SharedJointExecution.version(null)).isEqualTo(NaverParserVersion.V2);
        assertThat(SharedJointExecution.version(SharedJointExecution.LEGACY_PROFILE)).isEqualTo(NaverParserVersion.V3);
        assertThat(SharedJointExecution.version(SharedJointExecution.MINIMAL_PROFILE)).isEqualTo(NaverParserVersion.V4);
        assertThat(SharedJointExecution.version(SharedJointExecution.PROFILE)).isEqualTo(NaverParserVersion.V5);
        assertThatThrownBy(()->SharedJointExecution.version("unknown")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void onlyTheNewSharedExecutionAuthorityAddsRawWithoutChangingThePolicyCodecOrDigest()throws Exception{
        var codec=new com.pinpop.placeenrichment.infrastructure.persistence.SharedEnrichmentJsonCodec();
        String fixture;
        try(var in=getClass().getResourceAsStream("/place-enrichment/shared-v1/presets/team-shared-v1.json")){fixture=new String(java.util.Objects.requireNonNull(in).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}
        var policy=codec.readPolicy(fixture);String digest=policy.digest(),encoded=codec.writePolicy(policy);
        for(var source:policy.sources()){
            var old=SharedJointExecution.authority(source,SharedJointExecution.LEGACY_PROFILE);
            var current=SharedJointExecution.authority(source,SharedJointExecution.PROFILE);
            assertThat(old.permits(Capability.MODEL_INPUT,Set.of("htmlDocument"),NaverJointIntroductionTest.NOW)).isFalse();
            assertThat(current.permits(Capability.MODEL_INPUT,Set.of("htmlDocument"),NaverJointIntroductionTest.NOW)).isEqualTo(source.source()==Source.NAVER_PUBLIC_HTML);
            assertThat(current.permits(Capability.PERSIST_FACT_PROJECTION,Set.of("htmlDocument"),NaverJointIntroductionTest.NOW)).isFalse();
        }
        assertThat(policy.digest()).isEqualTo(digest);assertThat(codec.writePolicy(policy)).isEqualTo(encoded);
    }
}
