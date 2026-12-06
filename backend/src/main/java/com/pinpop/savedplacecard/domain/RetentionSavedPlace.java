package com.pinpop.savedplacecard.domain;

import java.util.UUID;

/** A notification-safe projection of the latest visible saved place. */
public record RetentionSavedPlace(UUID cardId, String publicDisplayName) {}
