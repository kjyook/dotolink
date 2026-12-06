package com.pinpop.auth.api.security;

import java.util.Optional;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.http.HttpServletRequest;

/** Origin, Fetch Metadata and double-submit checks that run before credential lookup. */
public final class AuthRequestSecurity {

	private final AuthRuntimeSettings settings;

	private final AuthSecurityCookies cookies;

	public AuthRequestSecurity(AuthRuntimeSettings settings, AuthSecurityCookies cookies) {
		this.settings = settings;
		this.cookies = cookies;
	}

	public String requireWebMutation(HttpServletRequest request) {
		requireOriginAndFetch(request);
		String cookie = this.cookies.selected(request, AuthSecurityCookies.CSRF)
				.orElseThrow(() -> failure(Code.AUTH_CSRF_INVALID));
		if (!AuthSecurityCookies.canonicalOpaque32(cookie)) {
			throw failure(Code.AUTH_CSRF_INVALID);
		}
		String header = this.cookies.singleHeader(request, "X-PinPop-CSRF")
				.orElseThrow(() -> failure(Code.AUTH_CSRF_INVALID));
		if (!this.cookies.constantTimeEquals(cookie, header)) {
			throw failure(Code.AUTH_CSRF_INVALID);
		}
		return cookie;
	}

	public void requireRebind(HttpServletRequest request) {
		requireOriginAndFetch(request);
		if (!"1".equals(this.cookies.singleHeader(request, "X-PinPop-CSRF-Rebind")
				.orElse(null))) {
			throw failure(Code.AUTH_FORBIDDEN);
		}
	}

	public void requireSameOriginFetch(HttpServletRequest request) {
		if (!"same-origin".equals(this.cookies.singleHeader(request, "Sec-Fetch-Site")
				.orElse(null))) {
			throw failure(Code.AUTH_FORBIDDEN);
		}
	}

	public void rejectNativeAmbient(HttpServletRequest request) {
		if (this.cookies.hasAnyCookie(request)
				|| this.cookies.singleHeader(request, "Authorization").isPresent()) {
			throw failure(Code.AUTH_CREDENTIAL_CONFLICT);
		}
	}

	public Optional<String> cookie(HttpServletRequest request, String name) {
		return this.cookies.selected(request, name);
	}

	public AuthSecurityCookies.Selection inspectCookie(HttpServletRequest request,
			String name) {
		return this.cookies.inspect(request, name);
	}

	public Optional<String> header(HttpServletRequest request, String name) {
		return this.cookies.singleHeader(request, name);
	}

	private void requireOriginAndFetch(HttpServletRequest request) {
		if (!this.settings.webOrigin().equals(this.cookies.singleHeader(request, "Origin")
				.orElse(null))
				|| !"same-origin".equals(this.cookies.singleHeader(request, "Sec-Fetch-Site")
						.orElse(null))) {
			throw failure(Code.AUTH_FORBIDDEN);
		}
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}
}
