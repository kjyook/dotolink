package com.pinpop.savedplacecard.api.visit;

import java.util.Objects;
import java.util.UUID;

/** Visit-owned projection of the authenticated owner identity. */
public record VisitRequestPrincipal(UUID userId) {

	public VisitRequestPrincipal {
		Objects.requireNonNull(userId, "userId");
	}

	@Override
	public String toString() {
		return "VisitRequestPrincipal[userId=<redacted>]";
	}
}
