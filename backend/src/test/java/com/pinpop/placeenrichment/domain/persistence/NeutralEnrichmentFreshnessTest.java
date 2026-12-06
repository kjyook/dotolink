package com.pinpop.placeenrichment.domain.persistence;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class NeutralEnrichmentFreshnessTest {
    @Test void exactThirtyDayBoundaryUsesPublishedDateAndDoesNotChangeReady()throws Exception{
        var fixture=JsonMapper.builder().build().readTree(Files.readString(Path.of("..","frontend","packages","shared","src","saved-place-card-query","fixtures","naver-direct-result-cases.json"))).get("ready");
        var graph=new NeutralEnrichmentJsonCodec().readResult(fixture.toString());var citation=graph.citations().getFirst();Instant now=graph.researchedAt();
        for(long age:List.of(2591999L,2592000L,2592001L)){
            var dated=new NeutralEnrichmentResult.Citation(citation.id(),citation.sourceKind(),citation.retrievalMethod(),citation.sourceOrigin(),citation.pageDigest(),now,now.minusSeconds(age));
            var value=new NeutralEnrichmentResult(graph.status(),graph.policyVersion(),now,graph.reason(),graph.fields(),graph.facts(),List.of(dated),graph.keywords(),graph.conflicts(),graph.warnings(),graph.description());
            var freshness=NeutralEnrichmentFreshness.evaluate(value,now);assertThat(freshness.staleCitationIds()).hasSize(age>=2592000?1:0);assertThat(value.status()).isEqualTo(NeutralEnrichmentResult.Status.READY);assertThat(value.researchedAt()).isEqualTo(now);
        }
        assertThat(NeutralEnrichmentFreshness.evaluate(graph,now.minusSeconds(30)).evaluatedAt()).isEqualTo(now);
        assertThat(NeutralEnrichmentFreshness.evaluate(NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.PENDING,null,null),now)).isNull();
        assertThat(NeutralEnrichmentFreshness.evaluate(NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.SKIPPED,NeutralEnrichmentResult.Reason.CAPABILITY_EXPIRED,null),now)).isNull();
    }
}
