package com.pinpop.savedplacecard.api.query;

import java.util.UUID;

import org.springframework.security.core.Authentication;

/** Resolves the authenticated owner without coupling this API to another feature's principal type. */
@FunctionalInterface
public interface SavedPlaceCardQueryOwnerResolver {

	UUID resolveOwnerId(Authentication authentication);
}
