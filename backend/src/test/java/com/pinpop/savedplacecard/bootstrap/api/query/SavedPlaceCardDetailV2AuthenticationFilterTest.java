package com.pinpop.savedplacecard.bootstrap.api.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.Channel;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class SavedPlaceCardDetailV2AuthenticationFilterTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000182");

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void bearerInstallsTheExistingRequestPrincipalBeforeTheQueryChain() throws Exception {
		var filter = filter(new AccessSession(
				RequestPrincipal.user(OWNER,
						UUID.fromString("00000000-0000-4000-8000-000000000183")),
				Channel.WEB, State.ACTIVE, false));
		MockHttpServletRequest request = request();
		request.addHeader("Authorization", "Bearer pp_access_v1.opaque");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicBoolean invoked = new AtomicBoolean();

		filter.doFilter(request, response, (currentRequest, currentResponse) -> {
			invoked.set(true);
			assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
					.isInstanceOfSatisfying(RequestPrincipal.class,
							principal -> assertThat(principal.userId()).isEqualTo(OWNER));
		});

		assertThat(invoked).isTrue();
		assertThat(response.getContentAsByteArray()).isEmpty();
	}

	@Test
	void cookieBearerConflictAndRestrictedSessionUseTheExactAuthProblemContract()
			throws Exception {
		var filter = filter(new AccessSession(
				RequestPrincipal.user(OWNER,
						UUID.fromString("00000000-0000-4000-8000-000000000183")),
				Channel.WEB, State.ACTIVE, false));
		MockHttpServletRequest conflict = request();
		conflict.addHeader("Cookie", "__Host-pinpop_access=opaque");
		conflict.addHeader("Authorization", "Bearer opaque");
		MockHttpServletResponse conflictResponse = new MockHttpServletResponse();
		filter.doFilter(conflict, conflictResponse,
				(currentRequest, currentResponse) -> { throw new AssertionError("must not run"); });
		assertThat(body(conflictResponse)).contains(
				"\"type\":\"https://pinpop.example/problems/auth\"",
				"\"code\":\"AUTH_CREDENTIAL_CONFLICT\"");

		var restricted = filter(new AccessSession(
				RequestPrincipal.user(OWNER,
						UUID.fromString("00000000-0000-4000-8000-000000000183")),
				Channel.NATIVE, State.PENDING_CONFIRMATION, false));
		MockHttpServletRequest pending = request();
		pending.addHeader("Authorization", "Bearer opaque");
		MockHttpServletResponse pendingResponse = new MockHttpServletResponse();
		restricted.doFilter(pending, pendingResponse,
				(currentRequest, currentResponse) -> { throw new AssertionError("must not run"); });
		assertThat(pendingResponse.getStatus()).isEqualTo(403);
		assertThat(body(pendingResponse)).contains("AUTH_SESSION_CONFIRMATION_REQUIRED");
	}

	private static SavedPlaceCardDetailV2AuthenticationFilter filter(AccessSession session) {
		return new SavedPlaceCardDetailV2AuthenticationFilter(
				new AuthSecurityCookies(), command -> session,
				new AuthProblemWriter(), new AuthCookieWriter());
	}

	private static MockHttpServletRequest request() {
		return new MockHttpServletRequest(
				"GET", "/api/v2/saved-place-cards/10000000-0000-4000-8000-000000000182");
	}

	private static String body(MockHttpServletResponse response) {
		return new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
	}
}
