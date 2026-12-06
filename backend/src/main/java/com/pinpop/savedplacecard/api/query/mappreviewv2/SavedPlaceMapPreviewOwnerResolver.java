package com.pinpop.savedplacecard.api.query.mappreviewv2;

import java.util.UUID;

import org.springframework.security.core.Authentication;

/** Keeps the inbound adapter independent of the Auth feature's principal implementation. */
@FunctionalInterface
public interface SavedPlaceMapPreviewOwnerResolver {

	UUID resolveOwnerId(Authentication authentication);
}
