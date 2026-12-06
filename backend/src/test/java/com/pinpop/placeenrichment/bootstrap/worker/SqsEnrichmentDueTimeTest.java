package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SqsEnrichmentDueTimeTest {
    @Test void visibilityRoundsUpWithoutRestartingBusinessDue() {
        var now = Instant.parse("2026-10-24T00:00:00Z");
        var due = now.plusSeconds(300).plusMillis(1);
        assertThat(SqsEnrichmentDueTime.remaining(now, due)).isEqualTo(301);
        assertThat(SqsEnrichmentDueTime.remaining(now.plusSeconds(60), due)).isEqualTo(241);
        assertThat(SqsEnrichmentDueTime.remaining(due, due)).isZero();
        assertThat(SqsEnrichmentDueTime.remaining(now, null)).isZero();
    }
}
