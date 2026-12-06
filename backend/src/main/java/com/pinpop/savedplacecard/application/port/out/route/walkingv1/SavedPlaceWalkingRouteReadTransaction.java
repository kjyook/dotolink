package com.pinpop.savedplacecard.application.port.out.route.walkingv1;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationRepository.Destination;

@FunctionalInterface
public interface SavedPlaceWalkingRouteReadTransaction {

	Optional<Destination> read(
			Duration remaining, Supplier<Optional<Destination>> work);
}
