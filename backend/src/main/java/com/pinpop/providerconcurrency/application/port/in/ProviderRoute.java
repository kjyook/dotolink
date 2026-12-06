package com.pinpop.providerconcurrency.application.port.in;

public enum ProviderRoute {
	PREVIEW,
    RECOMMENDATION,
    DAY_RECOMMENDATION,
    RECOMMENDATION_EMBEDDING,
	PLACE_RESOLUTION,
	MAP_PLACE_SEARCH,
	MANUAL_PLACE_SEARCH,
	WALKING_ROUTE,
	PLACE_ENRICHMENT,
    /** One pet question interpretation: one Gemini exchange; at most 2 active and 4 waiting per instance. */
    PET_INTERPRETATION
}
