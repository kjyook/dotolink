package com.pinpop.extractionjob.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation.Operation;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation.Outcome;
import com.pinpop.opsobservability.bootstrap.ProductionMetricsTestRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;

class MicrometerNativeExtractionAccessObservationTest {

	@Test
	void closedGrantMutationLabelsSurviveTheProductionFilterUnderTheKeptPrometheusName() {
		var registry = ProductionMetricsTestRegistry.filtered(new PrometheusMeterRegistry(PrometheusConfig.DEFAULT));
		try {
			var observation = new MicrometerNativeExtractionAccessObservation(registry);
			observation.grantMutation(Operation.ISSUE, Outcome.REJECTED, "grant_generation_conflict", true, "unbound");
			observation.grantMutation(Operation.ISSUE, Outcome.RELIEVED, "none", true, "bound");
			observation.grantMutation(Operation.REVOKE, Outcome.REVOKED, "none", false, "none");
			// Unknown values are dropped instead of exported.
			observation.grantMutation(Operation.ISSUE, Outcome.REJECTED, "private-owner-id", true, "unbound");
			observation.grantMutation(Operation.ISSUE, Outcome.REJECTED, "none", true, "private-channel");

			String scrape = registry.scrape();
			assertThat(scrape).contains("pinpop_extraction_native_grant_mutations_total",
					"role=\"api\"", "operation=\"issue\"", "outcome=\"rejected\"",
					"reason=\"grant_generation_conflict\"", "state=\"expected_zero\"", "channel=\"unbound\"",
					"outcome=\"relieved\"", "operation=\"revoke\"", "state=\"expected_positive\"")
					.doesNotContain("private-owner-id", "private-channel");
		}
		finally {
			registry.close();
		}
	}
}
