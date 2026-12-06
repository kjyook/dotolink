package com.pinpop.extraction.infrastructure.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CaptionStatus;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.DerivedPersistenceAuthorization;
import org.junit.jupiter.api.Test;

class CurrentPublicDerivedPersistenceAuthorizationTest {

	private final CurrentPublicDerivedPersistenceAuthorization policy =
			new CurrentPublicDerivedPersistenceAuthorization();

	@Test
	void isAlwaysReadyAndAuthorizesArbitrarySupportedTargetsWithoutRegistryState() {
		assertThat(this.policy.ready()).isTrue();
		for (String route : List.of("POST", "REEL", "REELS")) {
			for (String shortcode : List.of("ABCde", "DemoPlace0X", "another_123")) {
				assertThat(this.policy.authorize(command(
						route, shortcode, "3.1.24", "3.1.24",
						CurrentPublicDerivedPersistenceAuthorization.REQUIRED_PROFILE_VERSION,
						AcquisitionStatus.SUCCEEDED, CleanupStatus.SUCCEEDED,
						CaptionStatus.COLLECTED))).isEqualTo(
						DerivedPersistenceAuthorization.Decision
								.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED);
			}
		}
		assertThat(this.policy.toString())
				.contains(DerivedPersistenceAuthorization.POLICY_VERSION)
				.doesNotContain("ABCde", "DemoPlace0X");
	}

	@Test
	void rejectsAnythingExceptTheExactCurrentPublicCompleteCaptionTuple() {
		assertThat(this.policy.authorize(null)).isEqualTo(
				DerivedPersistenceAuthorization.Decision.NOT_AUTHORIZED);
		assertRejected("3.1.24", "3.1.24", "apify-instagram-caption-v1",
				AcquisitionStatus.SUCCEEDED, CleanupStatus.SUCCEEDED, CaptionStatus.COLLECTED);
		assertRejected("3.1.24", "3.1.24",
				CurrentPublicDerivedPersistenceAuthorization.REQUIRED_PROFILE_VERSION,
				AcquisitionStatus.FAILED, CleanupStatus.SUCCEEDED, CaptionStatus.COLLECTED);
		assertRejected("3.1.24", "3.1.24",
				CurrentPublicDerivedPersistenceAuthorization.REQUIRED_PROFILE_VERSION,
				AcquisitionStatus.SUCCEEDED, CleanupStatus.FAILED, CaptionStatus.COLLECTED);
		assertRejected("3.1.24", "3.1.24",
				CurrentPublicDerivedPersistenceAuthorization.REQUIRED_PROFILE_VERSION,
				AcquisitionStatus.SUCCEEDED, CleanupStatus.SUCCEEDED, CaptionStatus.TRUNCATED);
		assertRejected("3.1.24", "3.1.25",
				CurrentPublicDerivedPersistenceAuthorization.REQUIRED_PROFILE_VERSION,
				AcquisitionStatus.SUCCEEDED, CleanupStatus.SUCCEEDED, CaptionStatus.COLLECTED);
		assertRejected("build-3", "build-3",
				CurrentPublicDerivedPersistenceAuthorization.REQUIRED_PROFILE_VERSION,
				AcquisitionStatus.SUCCEEDED, CleanupStatus.SUCCEEDED, CaptionStatus.COLLECTED);
	}

	private void assertRejected(
			String configuredBuild,
			String returnedBuild,
			String profile,
			AcquisitionStatus acquisition,
			CleanupStatus cleanup,
			CaptionStatus caption) {
		assertThat(this.policy.authorize(command(
				"POST", "ABCde", configuredBuild, returnedBuild, profile,
				acquisition, cleanup, caption))).isEqualTo(
				DerivedPersistenceAuthorization.Decision.NOT_AUTHORIZED);
	}

	private static DerivedPersistenceAuthorization.Command command(
			String route,
			String shortcode,
			String configuredBuild,
			String returnedBuild,
			String profile,
			AcquisitionStatus acquisition,
			CleanupStatus cleanup,
			CaptionStatus caption) {
		return new DerivedPersistenceAuthorization.Command(
				route, shortcode, configuredBuild, returnedBuild, profile,
				acquisition, cleanup, caption);
	}
}
