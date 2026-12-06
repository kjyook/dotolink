package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.simple.JdbcClient;

class ExtractionJobKeyReferenceHealthIndicatorTest {

	@Test
	void referencedRetiringDataKeyCannotBeRemovedFromReadinessKeyring() {
		JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
		when(jdbc.sql(anyString()).query(String.class).list())
				.thenReturn(List.of("data-retired"), List.of("digest-v1"), List.of("digest-v1"));
		ExtractionDataCipher cipher = mock(ExtractionDataCipher.class);
		ExtractionDigestKeys digests = mock(ExtractionDigestKeys.class);
		when(cipher.keyIds()).thenReturn(Set.of("data-v1"));
		when(digests.keyIds()).thenReturn(Set.of("digest-v1"));

		var health = new ExtractionJobKeyReferenceHealthIndicator(
				jdbc, cipher, digests).health();

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails())
				.containsEntry("reason", "referenced-data-key-unavailable");
	}

	@Test
	void everyRetainedReferenceAvailableReportsUpWithoutExposingKeyIdentifiers() {
		JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
		when(jdbc.sql(anyString()).query(String.class).list())
				.thenReturn(List.of("data-v1"), List.of("digest-v1"), List.of("digest-v1"));
		ExtractionDataCipher cipher = mock(ExtractionDataCipher.class);
		ExtractionDigestKeys digests = mock(ExtractionDigestKeys.class);
		when(cipher.keyIds()).thenReturn(Set.of("data-v1"));
		when(digests.keyIds()).thenReturn(Set.of("digest-v1"));

		var health = new ExtractionJobKeyReferenceHealthIndicator(
				jdbc, cipher, digests).health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(health.getDetails()).isEmpty();
	}
}
