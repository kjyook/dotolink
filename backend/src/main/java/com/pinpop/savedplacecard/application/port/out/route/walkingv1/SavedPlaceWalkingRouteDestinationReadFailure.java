package com.pinpop.savedplacecard.application.port.out.route.walkingv1;

public final class SavedPlaceWalkingRouteDestinationReadFailure extends RuntimeException {

	private final Kind kind;

	public SavedPlaceWalkingRouteDestinationReadFailure(Kind kind, Throwable cause) {
		super("walking route destination read failed", cause);
		this.kind = kind;
	}

	public Kind kind() {
		return this.kind;
	}

	public enum Kind {
		TEMPORARY,
		INTERNAL,
        CONTRACT_REQUIRED,PLACE_CAPABILITY_UNAVAILABLE,PLACE_DATA_EPOCH_EXPIRED
	}
}
