package com.pinpop.savedplacecard.application.port.in.route.walkingv1;

public sealed interface FindSavedPlaceWalkingRouteResult {

    record ContractRequired() implements FindSavedPlaceWalkingRouteResult { }
    record DataEpochExpired() implements FindSavedPlaceWalkingRouteResult { }
    record PlaceCapabilityUnavailable() implements FindSavedPlaceWalkingRouteResult { }
	record Found(SavedPlaceWalkingRoute route) implements FindSavedPlaceWalkingRouteResult {
	}

	record NotFound() implements FindSavedPlaceWalkingRouteResult {
	}

	record NoPath() implements FindSavedPlaceWalkingRouteResult {
	}

	record RateLimited(boolean userQuota) implements FindSavedPlaceWalkingRouteResult {
        public RateLimited() { this(true); }
	}

	record ProviderQuotaExceeded() implements FindSavedPlaceWalkingRouteResult {
	}

	record TemporarilyUnavailable() implements FindSavedPlaceWalkingRouteResult {
	}

	record InternalError() implements FindSavedPlaceWalkingRouteResult {
	}
}
