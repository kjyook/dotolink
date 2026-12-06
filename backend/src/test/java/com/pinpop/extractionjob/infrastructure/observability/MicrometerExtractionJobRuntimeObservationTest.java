package com.pinpop.extractionjob.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import com.pinpop.extractionjob.infrastructure.observability.ExtractionJobRuntimeObservation.*;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class MicrometerExtractionJobRuntimeObservationTest {
	@Test
	void prometheusNamesAndHintsPreserveNonBusinessMeaningAndCredentialState() {
		var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
		try {
			var observation = new MicrometerExtractionJobRuntimeObservation(registry,
					Clock.fixed(Instant.ofEpochSecond(123456), ZoneOffset.UTC));
			observation.processed(Outcome.ACK, 1_000_000_000);
			observation.cleanupSucceeded();
			observation.pushed(PushOutcome.CREDENTIAL_REJECTED);
			observation.pushed(PushOutcome.TRANSPORT_UNKNOWN);
			assertThat(registry.get("pinpop.extraction.push.credential.rejected").gauge().value()).isEqualTo(1);
			observation.pushed(PushOutcome.ACCEPTED);
			assertThat(registry.get("pinpop.extraction.push.credential.rejected").gauge().value()).isZero();
			assertThat(registry.scrape()).contains("pinpop_extraction_jobs_processing_duration_seconds_count{outcome=\"ack\"} 1",
					"pinpop_extraction_jobs_cleanup_last_success_timestamp 123456.0", "pinpop_extraction_push_requests_total")
					.doesNotContain("delivered", "business-success", "jobId", "deviceToken");
		}
		finally { registry.close(); }
	}
}
