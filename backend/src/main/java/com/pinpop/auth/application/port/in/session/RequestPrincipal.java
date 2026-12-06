package com.pinpop.auth.application.port.in.session;

import java.util.List;
import java.util.UUID;

/** The only authenticated identity that an auth HTTP boundary may pass inward. */
public record RequestPrincipal(UUID userId, List<String> roles, UUID sessionId) {

	public RequestPrincipal {
		if (userId == null || sessionId == null || roles == null || !roles.equals(List.of("USER"))) {
			throw new IllegalArgumentException("invalid auth request principal");
		}
		roles = List.copyOf(roles);
	}

	public static RequestPrincipal user(UUID userId, UUID sessionId) {
		return new RequestPrincipal(userId, List.of("USER"), sessionId);
	}
}
