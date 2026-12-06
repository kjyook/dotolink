package com.pinpop.savedplacecard.bootstrap.route.walkingv1;

import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteAvailability;

final class SavedPlaceWalkingRouteRuntimeState implements SavedPlaceWalkingRouteAvailability {

	private final SavedPlaceWalkingRouteSettings settings;
	private final AtomicBoolean active = new AtomicBoolean();

	SavedPlaceWalkingRouteRuntimeState(SavedPlaceWalkingRouteSettings settings) {
		this.settings = settings;
	}

	void activate() {
		this.active.set(true);
	}

	@Override
	public boolean available() {
		return this.settings.ready() && this.active.get();
	}
}
