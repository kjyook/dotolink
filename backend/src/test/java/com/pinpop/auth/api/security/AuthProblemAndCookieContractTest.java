package com.pinpop.auth.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;

import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase.Projection;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthProblemAndCookieContractTest {

	@Test
	void problemStatusRetryabilityAndFinalBodyBoundMatchTheClosedSharedContract()
			throws Exception {
		Map<Code, Integer> status = Map.ofEntries(
				entry(Code.AUTH_LOGIN_CANCELLED, 400),
				entry(Code.AUTH_LOGIN_STATE_INVALID, 400),
				entry(Code.AUTH_LOGIN_BINDING_INVALID, 400),
				entry(Code.AUTH_ACCOUNT_DELETION_PENDING, 409),
				entry(Code.AUTH_POLICY_VERSION_STALE, 409),
				entry(Code.AUTH_SIGNUP_CONTINUATION_INVALID, 401),
				entry(Code.AUTH_SIGNUP_CONTINUATION_EXPIRED, 410),
				entry(Code.AUTH_SIGNUP_CONTINUATION_REPLAYED, 409),
				entry(Code.AUTH_DISABLED, 503), entry(Code.AUTH_CHANNEL_DISABLED, 503),
				entry(Code.AUTH_PROVIDER_UNAVAILABLE, 503),
				entry(Code.AUTH_APPLE_CREDENTIAL_INVALID, 401),
                entry(Code.AUTH_KAKAO_CREDENTIAL_INVALID, 400),
                entry(Code.AUTH_TICKET_INVALID, 401), entry(Code.AUTH_TICKET_EXPIRED, 410),
				entry(Code.AUTH_TICKET_REPLAYED, 409),
				entry(Code.AUTH_REFRESH_IN_PROGRESS, 409),
				entry(Code.AUTH_REFRESH_AMBIGUOUS_EXPIRED, 401),
				entry(Code.AUTH_ACCESS_MISSING, 401), entry(Code.AUTH_ACCESS_EXPIRED, 401),
				entry(Code.AUTH_ACCESS_INVALID, 401), entry(Code.AUTH_REFRESH_MISSING, 401),
				entry(Code.AUTH_REFRESH_INVALID, 401), entry(Code.AUTH_REFRESH_EXPIRED, 401),
				entry(Code.AUTH_SESSION_REVOKED, 401),
				entry(Code.AUTH_SESSION_CONFIRMATION_REQUIRED, 403),
				entry(Code.AUTH_REFRESH_REUSED, 401), entry(Code.AUTH_ACCOUNT_DISABLED, 401),
				entry(Code.AUTH_REQUEST_INVALID, 400), entry(Code.AUTH_REQUEST_TOO_LARGE, 413),
				entry(Code.AUTH_UNSUPPORTED_MEDIA_TYPE, 415),
				entry(Code.AUTH_CREDENTIAL_MALFORMED, 400),
				entry(Code.AUTH_CREDENTIAL_CONFLICT, 401),
				entry(Code.AUTH_POLICY_ACCEPTANCE_REQUIRED, 403),
				entry(Code.AUTH_FORBIDDEN, 403), entry(Code.AUTH_CSRF_INVALID, 403),
				entry(Code.AUTH_RATE_LIMITED, 429), entry(Code.AUTH_INTERNAL_RETRYABLE, 503));
		assertThat(status.keySet()).containsExactlyInAnyOrderElementsOf(
				EnumSet.complementOf(EnumSet.of(Code.AUTH_SIGNUP_POLICY_REQUIRED)));
		status.forEach((code, expected) -> assertThat(AuthProblemWriter.status(code))
				.as(code.name()).isEqualTo(expected));

		EnumSet<Code> retryable = EnumSet.of(Code.AUTH_ACCOUNT_DELETION_PENDING,
				Code.AUTH_POLICY_VERSION_STALE, Code.AUTH_DISABLED, Code.AUTH_CHANNEL_DISABLED,
				Code.AUTH_PROVIDER_UNAVAILABLE, Code.AUTH_REFRESH_IN_PROGRESS,
				Code.AUTH_ACCESS_MISSING, Code.AUTH_ACCESS_EXPIRED, Code.AUTH_ACCESS_INVALID,
				Code.AUTH_SESSION_CONFIRMATION_REQUIRED, Code.AUTH_CSRF_INVALID,
				Code.AUTH_RATE_LIMITED, Code.AUTH_INTERNAL_RETRYABLE);
		for (Code code : Code.values()) {
			assertThat(AuthProblemWriter.retryable(code)).as(code.name())
					.isEqualTo(retryable.contains(code));
		}
		AuthProblemWriter writer = new AuthProblemWriter();
		for (Code code : EnumSet.complementOf(EnumSet.of(Code.AUTH_SIGNUP_POLICY_REQUIRED))) {
			MockHttpServletResponse response = new MockHttpServletResponse();
			writer.write(response, code);
			assertThat(response.getContentAsByteArray().length).as(code.name())
					.isLessThanOrEqualTo(8 * 1_024);
			assertThat(response.getContentLength()).as(code.name())
					.isEqualTo(response.getContentAsByteArray().length);
		}
		assertThatThrownBy(() -> AuthProblemWriter.status(Code.AUTH_SIGNUP_POLICY_REQUIRED))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void rateLimitProblemCarriesTheExactRetryDelayOnlyForThatCode() throws Exception {
		AuthProblemWriter writer = new AuthProblemWriter();
		MockHttpServletResponse limited = new MockHttpServletResponse();
		writer.write(limited, Code.AUTH_RATE_LIMITED);
		assertThat(limited.getStatus()).isEqualTo(429);
		assertThat(limited.getHeader("Retry-After")).isEqualTo("60");

		MockHttpServletResponse unavailable = new MockHttpServletResponse();
		writer.write(unavailable, Code.AUTH_INTERNAL_RETRYABLE);
		assertThat(unavailable.getHeader("Retry-After")).isNull();
	}

	@Test
	void webSessionCookiesAreHostOnlyAndClearedWithIdenticalSecurityAttributes() {
		Instant now = Instant.parse("2026-08-19T00:00:00Z");
		SecureRandom random = mock(SecureRandom.class);
		doAnswer(invocation -> {
			byte[] bytes = invocation.getArgument(0);
			java.util.Arrays.fill(bytes, (byte) 7);
			return null;
		}).when(random).nextBytes(any(byte[].class));
		AuthCookieWriter writer = new AuthCookieWriter(random);
		MockHttpServletResponse response = new MockHttpServletResponse();
		writer.setSession(response, new IssueSessionUseCase.SessionGrant(
				IssueSessionUseCase.Channel.WEB, now, "access", now.plusSeconds(900),
				"refresh", now.plusSeconds(604_800), now.plusSeconds(2_592_000),
				"csrf", false));

		assertThat(response.getHeaders("Set-Cookie")).hasSize(3)
				.allSatisfy(cookie -> assertThat(cookie)
						.contains("Secure", "SameSite=Lax", "Path=/")
						.doesNotContain("Domain="));
		assertThat(response.getHeaders("Set-Cookie"))
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_access=access;")
						.contains("HttpOnly", "Max-Age=900"))
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_refresh=refresh;")
						.contains("HttpOnly", "Max-Age=2592000"))
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_csrf=csrf;")
						.doesNotContain("HttpOnly"));

		MockHttpServletResponse refreshed = new MockHttpServletResponse();
		writer.setRefresh(refreshed, new RefreshSessionUseCase.RefreshGrant(
				RefreshSessionUseCase.Channel.WEB, now, "next-access", now.plusSeconds(600),
				"next-refresh", now.plusSeconds(604_800), now.plusSeconds(1_200),
				false, false));
		assertThat(refreshed.getHeaders("Set-Cookie"))
				.anySatisfy(cookie -> assertThat(cookie).contains("Max-Age=600"))
				.anySatisfy(cookie -> assertThat(cookie).contains("Max-Age=1200"));
		MockHttpServletResponse rebound = new MockHttpServletResponse();
		writer.setCsrfUntil(rebound, "rebound", now, now.plusSeconds(1_200));
		assertThat(rebound.getHeaders("Set-Cookie")).singleElement()
				.asString().contains("Max-Age=1200");

		MockHttpServletResponse cleared = new MockHttpServletResponse();
		writer.clearAll(cleared);
		assertThat(cleared.getHeaders("Set-Cookie")).hasSize(5)
				.allSatisfy(cookie -> assertThat(cookie)
						.contains("Max-Age=0", "Expires=Thu, ", "Jan 1970 00:00:00 GMT",
								"Secure", "SameSite=Lax", "Path=/")
						.doesNotContain("Domain="));
	}

	@Test
	void handoffCookiesAndSealedReplayUseExactSecurityAndCommittedBytes() {
		Instant now = Instant.parse("2026-08-19T00:00:00Z");
		AuthCookieWriter writer = new AuthCookieWriter(mock(SecureRandom.class));
		MockHttpServletResponse handoffs = new MockHttpServletResponse();
		writer.setLogin(handoffs, "login");
		writer.setSignup(handoffs, "signup");
		assertThat(handoffs.getHeaders("Set-Cookie")).hasSize(2)
				.allSatisfy(cookie -> assertThat(cookie)
						.contains("Max-Age=600", "Path=/", "Secure", "HttpOnly",
								"SameSite=Lax")
						.doesNotContain("Domain="));

		IssueSessionUseCase.SessionGrant grant = new IssueSessionUseCase.SessionGrant(
				IssueSessionUseCase.Channel.WEB, now, "access", now.plusSeconds(900),
				"refresh", now.plusSeconds(604_800), now.plusSeconds(2_592_000),
				"csrf", false);
		Projection callback = writer.callbackSessionProjection(grant);
		assertThat(callback.headers())
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_access=").contains("Max-Age=900"))
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_refresh=")
						.contains("Max-Age=2592000"));
		Projection projection = writer.continuationSessionProjection(grant);
		assertThat(projection.headers())
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_access=").contains("Max-Age=870"))
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_refresh=")
						.contains("Max-Age=2591970"))
				.anySatisfy(cookie -> assertThat(cookie)
						.startsWith("__Host-pinpop_csrf=")
						.contains("Max-Age=2591970"));
		byte[] sealed = projection.encode();
		Projection restored = Projection.decode(sealed);
		MockHttpServletResponse committed = new MockHttpServletResponse();
		writer.replay(committed, projection);
		MockHttpServletResponse replayed = new MockHttpServletResponse();
		writer.replay(replayed, restored);
		assertThat(replayed.getHeaders("Set-Cookie"))
				.containsExactlyElementsOf(committed.getHeaders("Set-Cookie"));
		assertThat(restored.encode()).containsExactly(sealed);
		assertThat(replayed.getHeader("Pragma")).isEqualTo("no-cache");
		assertThat(replayed.getHeader("Cache-Control")).isEqualTo("no-store");

		IssueSessionUseCase.SessionGrant shortGrant = new IssueSessionUseCase.SessionGrant(
				IssueSessionUseCase.Channel.WEB, now, "short-access", now.plusSeconds(20),
				"short-refresh", now.plusSeconds(20), now.plusSeconds(20),
				"short-csrf", false);
		assertThat(writer.continuationSessionProjection(shortGrant).headers())
				.filteredOn(cookie -> !cookie.contains("Max-Age=0; Expires="))
				.allSatisfy(cookie -> assertThat(cookie).contains("Max-Age=0"));
		assertThat(writer.callbackSessionProjection(shortGrant).headers())
				.filteredOn(cookie -> cookie.startsWith("__Host-pinpop_access=")
						|| cookie.startsWith("__Host-pinpop_refresh=")
						|| cookie.startsWith("__Host-pinpop_csrf="))
				.allSatisfy(cookie -> assertThat(cookie).contains("Max-Age=20"));
	}

	@Test
	void webRefreshClearsOnlyTheClosedTerminalAllowlist() throws Exception {
		AuthProblemWriter problems = new AuthProblemWriter();
		AuthCookieWriter cookies = new AuthCookieWriter();
		AuthApiExceptionHandler handler = new AuthApiExceptionHandler(problems, cookies);
		for (Code preserved : EnumSet.of(Code.AUTH_REFRESH_IN_PROGRESS,
				Code.AUTH_REQUEST_INVALID, Code.AUTH_INTERNAL_RETRYABLE,
				Code.AUTH_RATE_LIMITED)) {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setAttribute(AuthApiExceptionHandler.WEB_REFRESH_PROJECTION, true);
			MockHttpServletResponse response = new MockHttpServletResponse();
			handler.handle(new AuthSessionException(preserved), request, response);
			assertThat(response.getHeaders("Set-Cookie")).as(preserved.name()).isEmpty();
			assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
		}
		for (Code terminal : EnumSet.of(Code.AUTH_REFRESH_MISSING,
				Code.AUTH_REFRESH_INVALID, Code.AUTH_REFRESH_EXPIRED,
				Code.AUTH_REFRESH_AMBIGUOUS_EXPIRED, Code.AUTH_REFRESH_REUSED,
				Code.AUTH_SESSION_REVOKED, Code.AUTH_ACCOUNT_DISABLED)) {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setAttribute(AuthApiExceptionHandler.WEB_REFRESH_PROJECTION, true);
			MockHttpServletResponse response = new MockHttpServletResponse();
			handler.handle(new AuthSessionException(terminal), request, response);
			assertThat(response.getHeaders("Set-Cookie")).as(terminal.name()).hasSize(5);
			assertThat(response.getHeader("Pragma")).isEqualTo("no-cache");
		}
	}

	@Test
	void authenticatedWebAccountDisabledClearsFiveCookiesWithoutARefreshMarker()
			throws Exception {
		AuthApiExceptionHandler handler = new AuthApiExceptionHandler(
				new AuthProblemWriter(), new AuthCookieWriter());
		MockHttpServletRequest web = new MockHttpServletRequest();
		web.setAttribute(AuthApiExceptionHandler.WEB_AUTHENTICATED_PROJECTION, true);
		MockHttpServletResponse disabled = new MockHttpServletResponse();
		handler.handle(new AuthSessionException(Code.AUTH_ACCOUNT_DISABLED), web, disabled);
		assertThat(disabled.getStatus()).isEqualTo(401);
		assertThat(disabled.getHeaders("Set-Cookie")).hasSize(5);

		MockHttpServletResponse retryable = new MockHttpServletResponse();
		handler.handle(new AuthSessionException(Code.AUTH_INTERNAL_RETRYABLE), web, retryable);
		assertThat(retryable.getHeaders("Set-Cookie")).isEmpty();

		MockHttpServletResponse unmarked = new MockHttpServletResponse();
		handler.handle(new AuthSessionException(Code.AUTH_ACCOUNT_DISABLED),
				new MockHttpServletRequest(), unmarked);
		assertThat(unmarked.getHeaders("Set-Cookie")).isEmpty();
	}

	@Test
	void typedContinuationProjectionClearsOnlySelectedWebState() {
		AuthHandoffCookieProjector projector =
				new AuthHandoffCookieProjector(new AuthCookieWriter());
		MockHttpServletResponse stale = new MockHttpServletResponse();
		projector.continuationProblem(stale, AuthHandoffCookieProjector.Channel.WEB,
				Code.AUTH_POLICY_VERSION_STALE,
				AuthHandoffCookieProjector.ContinuationDisposition.PRESERVE);
		assertThat(stale.getHeaders("Set-Cookie")).isEmpty();

		MockHttpServletResponse fence = new MockHttpServletResponse();
		projector.continuationProblem(fence, AuthHandoffCookieProjector.Channel.WEB,
				Code.AUTH_INTERNAL_RETRYABLE,
				AuthHandoffCookieProjector.ContinuationDisposition.CLEAR_SELECTED);
		assertThat(fence.getHeaders("Set-Cookie")).singleElement()
				.asString().startsWith("__Host-pinpop_signup=");
		MockHttpServletResponse retry = new MockHttpServletResponse();
		projector.continuationProblem(retry, AuthHandoffCookieProjector.Channel.WEB,
				Code.AUTH_INTERNAL_RETRYABLE,
				AuthHandoffCookieProjector.ContinuationDisposition.PRESERVE);
		assertThat(retry.getHeaders("Set-Cookie")).isEmpty();

		MockHttpServletResponse callback = new MockHttpServletResponse();
		projector.callback(callback, AuthHandoffCookieProjector.Channel.WEB,
				AuthHandoffCookieProjector.CallbackOutcome.DELETION_PENDING);
		assertThat(callback.getHeaders("Set-Cookie")).hasSize(2)
				.anySatisfy(cookie -> assertThat(cookie).startsWith("__Host-pinpop_login="))
				.anySatisfy(cookie -> assertThat(cookie).startsWith("__Host-pinpop_signup="));
	}

	private static Map.Entry<Code, Integer> entry(Code code, int status) {
		return Map.entry(code, status);
	}
}
