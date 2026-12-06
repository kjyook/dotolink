package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ExtractionJobSettingsTest {

	@Test
	void defaultOffTupleIsValid() {
		assertThatCode(() -> new ExtractionJobSettings(
				false, false, false, false, false, false, ""))
				.doesNotThrowAnyException();
	}

	@Test
	void rejectsCapabilitiesWhoseDependenciesAreOff() {
		assertThatThrownBy(() -> new ExtractionJobSettings(true, true, false, false, false,
				true, "private-extraction-result-24h-v1"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new ExtractionJobSettings(
				true, false, true, true, false, false, ""))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatCode(() -> new ExtractionJobSettings(
				true, false, false, false, false, false, ""))
				.doesNotThrowAnyException();
		assertThatThrownBy(() -> new ExtractionJobSettings(
				true, false, true, false, false, false, ""))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new ExtractionJobSettings(
				false, false, false, true, false, false, ""))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new ExtractionJobSettings(
				false, false, false, false, true, false, ""))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void retentionAuthorizationRequiresTheExactProfileAndRejectsUnknownProfiles() {
		assertThatThrownBy(() -> new ExtractionJobSettings(
				true, false, false, true, false, true, ""))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new ExtractionJobSettings(
				true, false, false, true, false, true, "private-extraction-result-24h-v2"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatCode(() -> new ExtractionJobSettings(true, false, false, true, false,
				true, "private-extraction-result-24h-v1"))
				.doesNotThrowAnyException();
	}
}
