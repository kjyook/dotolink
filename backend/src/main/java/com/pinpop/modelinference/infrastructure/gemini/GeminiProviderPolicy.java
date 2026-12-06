package com.pinpop.modelinference.infrastructure.gemini;

/**
 * Auditable provider-policy boundary for post-merge execution approval.
 *
 * <p>These facts are deliberately not advertised as zero retention: {@code store=false} disables
 * project logging for the request, while provider abuse monitoring and the project-isolated
 * implicit cache remain separate conditions that the Approved execution record must inspect. This
 * is a tracked audit manifest verified directly by tests, not a runtime bean or a substitute for
 * live execution evidence.
 */
public record GeminiProviderPolicy(
		boolean paidProjectRequired,
		boolean generalProductImprovementUseAllowed,
		int abuseMonitoringMaximumRetentionDays,
		boolean policyEnforcementModelTrainingPossible,
		boolean storeFalseMeansZeroRetention,
		boolean explicitCacheAllowed) {

	public static final GeminiProviderPolicy APPROVED = new GeminiProviderPolicy(
			true,
			false,
			55,
			true,
			false,
			false);

	public GeminiProviderPolicy {
		if (!paidProjectRequired
				|| generalProductImprovementUseAllowed
				|| abuseMonitoringMaximumRetentionDays != 55
				|| !policyEnforcementModelTrainingPossible
				|| storeFalseMeansZeroRetention
				|| explicitCacheAllowed) {
			throw new IllegalArgumentException("Gemini policy must preserve the approved execution boundary");
		}
	}
}
