package com.pinpop.placeenrichment.domain.persistence;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class EnrichmentSourceProfileTest {
    static final Instant FROM=Instant.parse("2026-10-01T00:00:00Z"),UNTIL=FROM.plusSeconds(3600);
    static EnrichmentSourceProfile profile(List<Capability> capabilities,List<String> query,List<String> derived) {
        return new EnrichmentSourceProfile(Source.NAVER_PUBLIC_HTML,"offline-test","account","app","synthetic-evidence","ab".repeat(32),
            FROM,UNTIL,UNTIL.plusSeconds(3600),"operator-delete",capabilities,List.of("menus","name"),query,derived);
    }
    @Test void queryAndDerivedGrantsDoNotImplyOtherCapabilities() {
        var p=profile(List.of(Capability.QUERY_INPUT),List.of("address","name"),List.of());
        assertThat(p.permitsQuery(List.of("name","address"),FROM)).isTrue();
        assertThat(p.modelInput()).isFalse();assertThat(p.rawPersistence()).isFalse();
        assertThat(p.permits(Capability.PERSIST_FACT_PROJECTION,List.of("menus"),FROM)).isFalse();
        assertThat(p.permitsDerived("keywords",FROM)).isFalse();
        assertThat(p.permitsQuery(List.of("selectedUrls"),FROM)).isFalse();
        assertThat(p.permitsQuery(List.of("name"),UNTIL)).isFalse();
        var derived=profile(List.of(Capability.DISPLAY_PROJECTION,Capability.PERSIST_DERIVED_PROJECTION),List.of("address","name"),List.of("keywords"));
        assertThat(derived.permitsDerived("keywords",FROM)).isTrue();assertThat(derived.permitsDerived("description",FROM)).isFalse();
        assertThat(derived.modelInput()).isFalse();
    }
    @Test void listsAndDerivedOutputsAreClosedSortedUniqueAndRevisionBound() {
        var p=profile(List.of(Capability.QUERY_INPUT),List.of("address","name"),List.of());
        var changed=profile(List.of(Capability.QUERY_INPUT),List.of("address","name"),List.of("description"));
        assertThat(changed.revisionDigest()).isNotEqualTo(p.revisionDigest());
        p.requireRevision(p.revisionDigest());
        assertThatThrownBy(()->p.requireRevision(changed.revisionDigest())).isInstanceOf(IllegalArgumentException.class);
        for(List<String> list:List.of(List.of("keywords","description"),List.of("keywords","keywords"),List.of("photoCandidates")))
            assertThatThrownBy(()->profile(List.of(),List.of("address","name"),list)).isInstanceOf(IllegalArgumentException.class);
        for(List<String> query:List.of(List.of("name","address"),List.of("name"),List.of("address","name","selectedUrls")))
            assertThatThrownBy(()->profile(List.of(),query,List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->profile(List.of(Capability.QUERY_INPUT,Capability.QUERY_INPUT),List.of("address","name"),List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
