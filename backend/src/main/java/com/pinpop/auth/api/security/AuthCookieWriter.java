package com.pinpop.auth.api.security;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;

import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.SessionGrant;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase.RefreshGrant;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase.Projection;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

/** Sole Backend writer for exact host-only Web auth cookies. */
public final class AuthCookieWriter implements SessionCookieProjectionUseCase {

	private static final Duration HANDOFF_LIFETIME = Duration.ofSeconds(600);

	private static final Duration SEALED_REPLAY_WINDOW = Duration.ofSeconds(30);

	private final SecureRandom random;

	public AuthCookieWriter() {
		this(new SecureRandom());
	}

	AuthCookieWriter(SecureRandom random) {
		this.random = random;
	}

	public void setSession(HttpServletResponse response, SessionGrant grant) {
		AuthResponseSecurity.credentialMutation(response);
		setHttpOnly(response, AuthSecurityCookies.ACCESS, grant.accessToken(),
				remaining(grant.databaseNow(), grant.accessExpiresAt()));
		setHttpOnly(response, AuthSecurityCookies.REFRESH, grant.refreshToken(),
				remaining(grant.databaseNow(), grant.sessionAbsoluteExpiresAt()));
		setCsrf(response, grant.csrfToken(),
				remaining(grant.databaseNow(), grant.sessionAbsoluteExpiresAt()));
	}

	public void setRefresh(HttpServletResponse response, RefreshGrant grant) {
		AuthResponseSecurity.credentialMutation(response);
		setHttpOnly(response, AuthSecurityCookies.ACCESS, grant.accessToken(),
				remaining(grant.databaseNow(), grant.accessExpiresAt()));
		setHttpOnly(response, AuthSecurityCookies.REFRESH, grant.refreshToken(),
				remaining(grant.databaseNow(), grant.sessionAbsoluteExpiresAt()));
	}

	public void setCsrf(HttpServletResponse response, String value, Duration maxAge) {
		AuthResponseSecurity.credentialMutation(response);
		add(response, ResponseCookie.from(AuthSecurityCookies.CSRF, value)
				.secure(true).httpOnly(false).sameSite("Lax").path("/")
				.maxAge(maxAge).build());
	}

	public void setCsrfUntil(HttpServletResponse response, String value,
			Instant databaseNow, Instant expiry) {
		setCsrf(response, value, remaining(databaseNow, expiry));
	}

	public String setAnonymousCsrf(HttpServletResponse response) {
		byte[] bytes = new byte[32];
		this.random.nextBytes(bytes);
		String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		setCsrf(response, value, Duration.ofSeconds(600));
		return value;
	}

	public void setLogin(HttpServletResponse response, String value) {
		AuthResponseSecurity.credentialMutation(response);
		setHttpOnly(response, AuthSecurityCookies.LOGIN, value, HANDOFF_LIFETIME);
	}

	public void setSignup(HttpServletResponse response, String value) {
		AuthResponseSecurity.credentialMutation(response);
		setHttpOnly(response, AuthSecurityCookies.SIGNUP, value, HANDOFF_LIFETIME);
	}

	/** Session-bearing callback: replace credentials and remove both stale handoffs. */
	public Projection projectCallbackSession(HttpServletResponse response,
			SessionGrant grant) {
		Projection projection = callbackSessionProjection(grant);
		apply(response, projection);
		return projection;
	}

	/** Framework-free bytes that PP-127 can seal in the same DB transaction. */
	@Override
	public Projection callbackSessionProjection(SessionGrant grant) {
		return sessionProjection(grant, true, true, false);
	}

	/** Continuation fallback: consume the login handoff and select only signup state. */
	public void projectCallbackContinuation(HttpServletResponse response, String signup) {
		clearLogin(response);
		setSignup(response, signup);
	}

	/** Completion or replay: consume selected signup state and install the session. */
	public Projection projectContinuationSession(HttpServletResponse response,
			SessionGrant grant) {
		Projection projection = continuationSessionProjection(grant);
		apply(response, projection);
		return projection;
	}

	/** Framework-free bytes used for both first response and committed replay. */
	@Override
	public Projection continuationSessionProjection(SessionGrant grant) {
		return sessionProjection(grant, false, true, true);
	}

	/** Replays the exact committed Set-Cookie bytes stored in a sealed response. */
	public void replay(HttpServletResponse response, Projection projection) {
		apply(response, projection);
	}

	public void clearAll(HttpServletResponse response) {
		AuthResponseSecurity.credentialMutation(response);
		clear(response, AuthSecurityCookies.ACCESS, true);
		clear(response, AuthSecurityCookies.REFRESH, true);
		clear(response, AuthSecurityCookies.CSRF, false);
		clear(response, AuthSecurityCookies.LOGIN, true);
		clear(response, AuthSecurityCookies.SIGNUP, true);
	}

	public void clearSignup(HttpServletResponse response) {
		AuthResponseSecurity.credentialMutation(response);
		clear(response, AuthSecurityCookies.SIGNUP, true);
	}

	public void clearLogin(HttpServletResponse response) {
		AuthResponseSecurity.credentialMutation(response);
		clear(response, AuthSecurityCookies.LOGIN, true);
	}

	private void setHttpOnly(HttpServletResponse response, String name, String value,
			Duration maxAge) {
		add(response, ResponseCookie.from(name, value).secure(true).httpOnly(true)
				.sameSite("Lax").path("/").maxAge(maxAge).build());
	}

	private void clear(HttpServletResponse response, String name, boolean httpOnly) {
		response.addHeader(HttpHeaders.SET_COOKIE, clearHeader(name, httpOnly));
	}

	private Projection sessionProjection(SessionGrant grant, boolean clearLogin,
			boolean clearSignup, boolean reserveReplayWindow) {
		List<String> headers = new ArrayList<>();
		headers.add(httpOnly(AuthSecurityCookies.ACCESS, grant.accessToken(),
				projectionRemaining(grant.databaseNow(), grant.accessExpiresAt(),
						reserveReplayWindow)));
		headers.add(httpOnly(AuthSecurityCookies.REFRESH, grant.refreshToken(),
				projectionRemaining(grant.databaseNow(), grant.sessionAbsoluteExpiresAt(),
						reserveReplayWindow)));
		headers.add(csrf(grant.csrfToken(),
				projectionRemaining(grant.databaseNow(), grant.sessionAbsoluteExpiresAt(),
						reserveReplayWindow)));
		if (clearLogin) {
			headers.add(clearHeader(AuthSecurityCookies.LOGIN, true));
		}
		if (clearSignup) {
			headers.add(clearHeader(AuthSecurityCookies.SIGNUP, true));
		}
		return new Projection(headers);
	}

	private static String httpOnly(String name, String value, Duration maxAge) {
		return ResponseCookie.from(name, value).secure(true).httpOnly(true)
				.sameSite("Lax").path("/").maxAge(maxAge).build().toString();
	}

	private static String csrf(String value, Duration maxAge) {
		return ResponseCookie.from(AuthSecurityCookies.CSRF, value).secure(true)
				.httpOnly(false).sameSite("Lax").path("/").maxAge(maxAge).build().toString();
	}

	private static String clearHeader(String name, boolean httpOnly) {
		return name + "=; Path=/; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; "
				+ (httpOnly ? "HttpOnly; " : "") + "SameSite=Lax";
	}

	private static void apply(HttpServletResponse response, Projection projection) {
		AuthResponseSecurity.credentialMutation(response);
		projection.headers().forEach(
				header -> response.addHeader(HttpHeaders.SET_COOKIE, header));
	}

	private static Duration remaining(Instant databaseNow, Instant expiry) {
		Duration remaining = Duration.between(databaseNow, expiry);
		return remaining.isNegative() ? Duration.ZERO : remaining;
	}

	private static Duration projectionRemaining(Instant databaseNow, Instant expiry,
			boolean reserveReplayWindow) {
		Duration remaining = remaining(databaseNow, expiry);
		if (reserveReplayWindow) {
			remaining = remaining.minus(SEALED_REPLAY_WINDOW);
		}
		return remaining.isNegative() ? Duration.ZERO : remaining;
	}

	private static void add(HttpServletResponse response, ResponseCookie cookie) {
		response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
	}

}
