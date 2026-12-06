package com.pinpop.providerconcurrency.application.service;

record ProviderConcurrencyProfile(
		int admissionCapacity,
		int admissionWaiterBound,
		int apifyCapacity,
		int geminiCapacity,
		int naverDirectCapacity,
		int kakaoCapacity,
		int providerWaiterBound) {

	static ProviderConcurrencyProfile forMode(ProviderConcurrencyMode mode) {
		return switch (mode) {
			case PROVIDER_SCOPED -> new ProviderConcurrencyProfile(8, 8, 2, 2, 2, 4, 8);
			case CURRENT_GLOBAL_FAIL_FAST ->
					new ProviderConcurrencyProfile(1, 0, 2, 2, 2, 4, 0);
		};

	}

    ProviderConcurrencyProfile withWorkerApifyCapacity(int capacity) {
        if (capacity < 1 || capacity > 4) throw new IllegalArgumentException("Worker Apify capacity must be 1..4");
        return new ProviderConcurrencyProfile(admissionCapacity, admissionWaiterBound, capacity,
                geminiCapacity, naverDirectCapacity, kakaoCapacity, providerWaiterBound);
    }

    ProviderConcurrencyProfile withWorkerCapacity(com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity capacity) {
        return new ProviderConcurrencyProfile(admissionCapacity, admissionWaiterBound, apifyCapacity,
                capacity.gemini(), capacity.naver(), kakaoCapacity, providerWaiterBound);
    }

	int stageCapacity(com.pinpop.providerconcurrency.application.port.in.ProviderStage stage) {
		return switch (stage) {
			case APIFY -> this.apifyCapacity;
			case GEMINI -> this.geminiCapacity;
			case KAKAO -> this.kakaoCapacity;
			case TAVILY, NAVER_GEOCODE, NAVER_SERP_DISCOVERY -> 2;
            case NAVER_DIRECT_HTTP -> naverDirectCapacity;
            case NAVER_LOCAL -> 4;
		};
	}
}
