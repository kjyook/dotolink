package com.pinpop.auth.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.ProviderPolicyResult;

import org.junit.jupiter.api.Test;

class AuthObservationInventoryTest {

	@Test
	void continuationInventoryIsChannelExplicitAndKeepsCurrentGetSilent() throws IOException {
		String text;
		try (var stream = getClass().getResourceAsStream(
				"/auth/operations/continuation-observations.tsv")) {
			text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
		assertThat(text).doesNotContain("web|native");
		List<String[]> rows = text.lines().skip(1).map(line -> line.split("\t", -1)).toList();
		assertThat(rows).allSatisfy(row -> assertThat(row).hasSize(5));

		List<String[]> emitted = rows.stream().filter(row -> !"-".equals(row[1])).toList();
		for (String[] row : emitted) {
			new AuthObservation(enumValue(AuthObservation.Channel.class, row[1]),
					enumValue(AuthObservation.Stage.class, row[2]),
					enumValue(AuthObservation.Outcome.class, row[3]),
					enumValue(AuthObservation.Reason.class, row[4]),
					"kakao", java.time.Duration.ZERO);
		}

		assertThat(rows).filteredOn(row -> "current-get".equals(row[0]))
				.singleElement().satisfies(row -> assertThat(Arrays.asList(row).subList(1, 5))
						.containsOnly("-"));
		assertThat(emitted).filteredOn(row -> row[0].startsWith("non-active-"))
				.hasSize(4);
		assertThat(emitted).filteredOn(row -> "wrong-verifier".equals(row[0]))
				.singleElement().satisfies(row -> assertThat(row[1]).isEqualTo("native"));
	}

	@Test
	void providerPolicyInventoryIsExhaustivelyProjectedWithoutProofMetadata() {
		assertThat(Arrays.stream(ProviderPolicyResult.values())
				.map(result -> AuthObservationMapper.providerPolicy(
						result, java.time.Duration.ofMillis(7)))
				.toList())
				.extracting(AuthObservation::outcome, AuthObservation::reason)
				.containsExactly(
						tuple("success", "none"),
						tuple("rejected", "policy-required"),
						tuple("retryable-failure", "provider-unavailable"),
						tuple("retryable-failure", "unexpected"));
		assertThat(Arrays.stream(AuthObservation.class.getRecordComponents())
				.map(java.lang.reflect.RecordComponent::getName))
				.containsExactly("channel", "stage", "outcome", "reason", "provider", "latency");
	}

	private static org.assertj.core.groups.Tuple tuple(String outcome, String reason) {
		return org.assertj.core.groups.Tuple.tuple(
				enumValue(AuthObservation.Outcome.class, outcome),
				enumValue(AuthObservation.Reason.class, reason));
	}

	private static <T extends Enum<T>> T enumValue(Class<T> type, String value) {
		return Enum.valueOf(type, value.toUpperCase(Locale.ROOT).replace('-', '_'));
	}
}
