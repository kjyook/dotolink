package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class GeminiProviderPolicyTest {

	@Test
	void approvedManifestRecordsTheAuditedProviderBoundary() {
		GeminiProviderPolicy policy = GeminiProviderPolicy.APPROVED;

		assertThat(policy.paidProjectRequired()).isTrue();
		assertThat(policy.generalProductImprovementUseAllowed()).isFalse();
		assertThat(policy.abuseMonitoringMaximumRetentionDays()).isEqualTo(55);
		assertThat(policy.policyEnforcementModelTrainingPossible()).isTrue();
		assertThat(policy.storeFalseMeansZeroRetention()).isFalse();
		assertThat(policy.explicitCacheAllowed()).isFalse();
	}

	@Test
	void rejectsAManifestThatWeakensTheApprovedBoundary() {
		assertThatThrownBy(() -> new GeminiProviderPolicy(true, false, 55, true, true, false))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("approved execution boundary");
		assertThatThrownBy(() -> new GeminiProviderPolicy(true, false, 30, true, false, false))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new GeminiProviderPolicy(true, true, 55, true, false, false))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
