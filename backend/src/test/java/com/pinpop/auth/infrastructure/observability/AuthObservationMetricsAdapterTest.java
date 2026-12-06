package com.pinpop.auth.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;

class AuthObservationMetricsAdapterTest {

	@Test
	void emitsOnlyFiveClosedTagsAndNumericLatency() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		AuthObservationMetricsAdapter adapter = new AuthObservationMetricsAdapter(registry);
		adapter.record(new AuthObservation(Channel.NATIVE, Stage.PROVIDER_POLICY,
				Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE, "kakao",
				Duration.ofMillis(37)));

		var counter = registry.get(AuthObservationMetricsAdapter.OUTCOME_METRIC)
				.tags("channel", "native", "stage", "provider-policy",
						"outcome", "retryable-failure", "reason", "provider-unavailable",
						"provider", "kakao").counter();
		var timer = registry.get(AuthObservationMetricsAdapter.LATENCY_METRIC)
				.tags("channel", "native", "stage", "provider-policy",
						"outcome", "retryable-failure", "reason", "provider-unavailable",
						"provider", "kakao").timer();

		assertThat(counter.count()).isEqualTo(1);
		assertThat(timer.count()).isEqualTo(1);
		assertThat(timer.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS)).isEqualTo(37);
		assertThat(counter.getId().getTags()).extracting(tag -> tag.getKey())
				.containsExactlyInAnyOrderElementsOf(
						Set.of("channel", "stage", "outcome", "reason", "provider"));
		assertThat(timer.getId().getTags()).extracting(tag -> tag.getKey())
				.containsExactlyInAnyOrderElementsOf(
						Set.of("channel", "stage", "outcome", "reason", "provider"));
		for (var meter : List.of(counter, timer)) {
			assertThat(meter.getId().getTags()).noneMatch(tag ->
					Set.of("latency", "subject", "profile", "credential", "tag", "agreed-at")
							.contains(tag.getKey()));
		}
	}

	@Test
	void enumProjectionUsesExactLowercaseKebabVocabulary() {
		assertThat(AuthObservationMetricsAdapter.tag(Channel.WEB)).isEqualTo("web");
		assertThat(AuthObservationMetricsAdapter.tag(Stage.TICKET_EXCHANGE))
				.isEqualTo("ticket-exchange");
		assertThat(AuthObservationMetricsAdapter.tag(Outcome.TERMINAL_FAILURE))
				.isEqualTo("terminal-failure");
		assertThat(AuthObservationMetricsAdapter.tag(Reason.INVALID_CREDENTIAL))
				.isEqualTo("invalid-credential");
	}
}
