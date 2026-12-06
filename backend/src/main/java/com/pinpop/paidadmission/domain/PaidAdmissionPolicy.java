package com.pinpop.paidadmission.domain;

/** Immutable startup-only paid extraction limits. */
public record PaidAdmissionPolicy(
		boolean enabled,
		int syncUserHourlyLimit,
		int syncUserActiveLimit,
		int syncUserCapacity,
		int apifyHourlyLimit,
		int geminiHourlyLimit,
		int kakaoHourlyLimit,
        int naverLocalHourlyLimit,
        int naverGeocodeHourlyLimit,
        int tavilyBasicCreditHourlyLimit) {
    public PaidAdmissionPolicy(boolean enabled, int userHourly, int userActive, int capacity, int apify, int gemini, int kakao) {
        this(enabled, userHourly, userActive, capacity, apify, gemini, kakao, 0, 0, 0);
    }
    public boolean discoveryConfigured() { return naverLocalHourlyLimit != 0 || naverGeocodeHourlyLimit != 0 || tavilyBasicCreditHourlyLimit != 0; }

	public PaidAdmissionPolicy {
		if (syncUserHourlyLimit < 1 || syncUserActiveLimit < 1 || syncUserActiveLimit > 8
				|| syncUserCapacity < 1 || syncUserCapacity > 10_000 || apifyHourlyLimit < 1
				|| geminiHourlyLimit < 1 || kakaoHourlyLimit < 1
                || naverLocalHourlyLimit < 0 || naverGeocodeHourlyLimit < 0 || tavilyBasicCreditHourlyLimit < 0) {
			throw new IllegalArgumentException(
					"paid extraction limits must be positive, active 1..8, and capacity at most 10000");
		}
	}
}
