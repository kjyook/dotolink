package com.pinpop.savedplacecard.api.route.walkingv1;

import java.util.UUID;

import org.springframework.security.core.Authentication;

@FunctionalInterface
public interface SavedPlaceWalkingRouteOwnerResolver {

	UUID resolveOwnerId(Authentication authentication);
}
