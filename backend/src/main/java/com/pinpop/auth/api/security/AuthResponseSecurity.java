package com.pinpop.auth.api.security;

import jakarta.servlet.http.HttpServletResponse;

/** Applies the exact cache and browser hardening headers owned by the auth boundary. */
public final class AuthResponseSecurity {

	private AuthResponseSecurity() {
	}

	public static void noStore(HttpServletResponse response) {
		response.setHeader("Cache-Control", "no-store");
	}

	public static void credentialMutation(HttpServletResponse response) {
		noStore(response);
		response.setHeader("Pragma", "no-cache");
	}

	public static void providerBoundary(HttpServletResponse response) {
		credentialMutation(response);
		response.setHeader("Referrer-Policy", "no-referrer");
		response.setHeader("Content-Security-Policy", "default-src 'none'");
	}
}
