package com.pinpop.savedplacecard.application.port.out.route.walkingv1;

import java.util.Optional;
import java.util.UUID;

@FunctionalInterface
public interface SavedPlaceWalkingRouteDestinationRepository {

	Optional<Destination> findActiveOwnerDestination(UUID ownerId, UUID cardId);

    default Optional<Destination> findActivePrivateDestination(UUID owner,UUID card){return Optional.empty();}
	record Destination(double longitude, double latitude) {

		public Destination {
			coordinate(longitude, -180, 180, "longitude");
			coordinate(latitude, -90, 90, "latitude");
		}

		private static void coordinate(
				double value, double minimum, double maximum, String label) {
			if (!Double.isFinite(value)
					|| Double.doubleToRawLongBits(value)
							== Double.doubleToRawLongBits(-0.0d)
					|| value < minimum || value > maximum) {
				throw new IllegalArgumentException(label + " is invalid");
			}
		}
	}
}
