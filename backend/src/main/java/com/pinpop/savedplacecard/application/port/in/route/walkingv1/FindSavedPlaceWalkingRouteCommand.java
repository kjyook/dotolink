package com.pinpop.savedplacecard.application.port.in.route.walkingv1;

import java.util.Objects;
import java.util.UUID;

public record FindSavedPlaceWalkingRouteCommand(
		UUID ownerId,
		UUID cardId,
		double originLongitude,
		double originLatitude,
		long deadlineNanos,
		WalkingRouteCancellationSignal cancellation,String placeContract) {
    public FindSavedPlaceWalkingRouteCommand(UUID owner,UUID card,double lng,double lat,long deadline,WalkingRouteCancellationSignal cancellation){this(owner,card,lng,lat,deadline,cancellation,(String)null);}
    /** Preserves the original neutral-v1 meaning for existing in-process callers. */
    public FindSavedPlaceWalkingRouteCommand(UUID owner,UUID card,double lng,double lat,long deadline,WalkingRouteCancellationSignal cancellation,boolean neutral){this(owner,card,lng,lat,deadline,cancellation,neutral?"neutral-v1":null);}
    public boolean neutralContract(){return placeContract!=null;}

	public FindSavedPlaceWalkingRouteCommand {
		if(placeContract!=null&&!"neutral-v1".equals(placeContract)&&!"neutral-v2".equals(placeContract))throw new IllegalArgumentException("unsupported place contract");
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cardId, "cardId");
		Objects.requireNonNull(cancellation, "cancellation");
		coordinate(originLongitude, -180, 180, "origin longitude");
		coordinate(originLatitude, -90, 90, "origin latitude");
	}

	private static void coordinate(double value, double minimum, double maximum, String label) {
		if (!Double.isFinite(value) || negativeZero(value)
				|| value < minimum || value > maximum) {
			throw new IllegalArgumentException(label + " is invalid");
		}
	}

	private static boolean negativeZero(double value) {
		return Double.doubleToRawLongBits(value)
				== Double.doubleToRawLongBits(-0.0d);
	}
}
