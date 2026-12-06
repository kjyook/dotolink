package com.pinpop.extractionjob.benchmark.comparison;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.pinpop.placeidentity.application.port.in.NaverServicePolicy;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Binding;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Source;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonServicePolicyTest {
    private static Binding binding(Source source) {
        var policy=NaverServicePolicy.bind(NeutralPlaceContracts.Source.valueOf(source.name()),
            NaverServicePolicy.fields(NeutralPlaceContracts.Source.valueOf(source.name())));
        return new Binding(source,policy.rightsProfileId(),policy.rightsProfileDigest(),
            policy.effectiveFieldAllowlist(),policy.validUntil(),policy.retentionDeadline());
    }
    @Test void currentLocalAndDiscoveryPolicyBindingsAreAccepted() {
        ComparisonProofHandoff.requireServicePolicy(List.of(binding(Source.NAVER_LOCAL),binding(Source.NAVER_SERP_DISCOVERY)));
    }
    @Test void identityDigestFieldAndSingleEpochMutationsAreRejected() {
        var b=binding(Source.NAVER_SERP_DISCOVERY);
        for(var changed:List.of(
            new Binding(b.source(),"legacy",b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline()),
            new Binding(b.source(),b.rightsProfileId(),"b".repeat(64),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline()),
            new Binding(b.source(),b.rightsProfileId(),b.rightsProfileDigest(),List.of("coordinate"),b.validUntil(),b.retentionDeadline()),
            new Binding(b.source(),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),Instant.now().plusSeconds(3600),b.retentionDeadline()),
            new Binding(b.source(),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),Instant.now().plusSeconds(3600)))) {
            assertThrows(IllegalStateException.class,()->ComparisonProofHandoff.requireServicePolicy(List.of(changed)));
        }
        assertThrows(IllegalStateException.class,()->ComparisonProofHandoff.requireServicePolicy(List.of()));
    }
    @Test void stillActiveFiniteLegacyBindingIsNotCurrentPolicyEvidence() {
        var b=binding(Source.NAVER_LOCAL);var future=Instant.now().plusSeconds(3600);
        var legacy=new Binding(b.source(),"legacy","a".repeat(64),b.effectiveFieldAllowlist(),future,future);
        assertTrue(new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.NAVER_LOCAL,
            legacy.rightsProfileId(),legacy.rightsProfileDigest(),legacy.effectiveFieldAllowlist(),future,future).activeAt(Instant.now()));
        assertThrows(IllegalStateException.class,()->ComparisonProofHandoff.requireServicePolicy(List.of(legacy)));
    }
}
