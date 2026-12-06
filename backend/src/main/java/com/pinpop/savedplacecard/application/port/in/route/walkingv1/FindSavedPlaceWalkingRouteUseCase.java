package com.pinpop.savedplacecard.application.port.in.route.walkingv1;

@FunctionalInterface
public interface FindSavedPlaceWalkingRouteUseCase {

	FindSavedPlaceWalkingRouteResult find(FindSavedPlaceWalkingRouteCommand command);
}
