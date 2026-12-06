package com.pinpop.paidadmission.application.port.in;

/** The closed paid-provider reservation profiles exposed across feature boundaries. */
public enum PaidExtractionOperation {
	PREVIEW,
    RECOMMENDATION,
    DAY_RECOMMENDATION,
    DAY_RECOMMENDATION_SEARCH,
	RESOLUTION,
	ASYNC_WORKER,
	MAP_PLACE_SEARCH,
	MANUAL_PLACE_SEARCH,
    NAVER_SOURCE,
    YOUTUBE_SOURCE,
    NAVER_MAP,
    NAVER_MANUAL,
    NAVER_ADDRESS_FOCUS,
    /** One pet question interpretation: one Gemini unit from the durable hourly budget, no user window. */
    PET_INTERPRETATION
}
