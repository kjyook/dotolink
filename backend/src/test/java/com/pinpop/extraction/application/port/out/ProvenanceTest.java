package com.pinpop.extraction.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ProvenanceTest {

	@Test
	void acceptsProviderNeutralIdentityAndProfileValues() {
		Provenance provenance = new Provenance(
				"API",
				"another-provider/caption-source",
				"1.2.3",
				"1.2.4",
				"caption-source-v2",
				"2026-08-01T01:02:03.004Z");

		assertThat(provenance.actorId()).isEqualTo("another-provider/caption-source");
	}

	@Test
	void rejectsBlankProviderIdentityValues() {
		assertThatThrownBy(() -> new Provenance(
				"API", "\u00a0", "1.2.3", "1.2.4", "caption-source-v2",
				"2026-08-01T01:02:03.004Z"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("actorId must not be blank");
	}
}
