package com.pinpop.savedplacecard.bootstrap.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.Channel;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.State;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.visit.VisitRequestPrincipal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class SavedPlaceVisitAuthenticationFilterTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final UUID SESSION =
			UUID.fromString("00000000-0000-4000-8000-000000000191");

	private static final String CSRF = "A".repeat(43);

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

    @Test void v2VisitAndStateAuthenticateBeforeAnyBodyRead()throws Exception {
        for(String suffix:java.util.List.of("visits","visit-state")) {
            var reads=new AtomicInteger();
            var request=new MockHttpServletRequest(suffix.equals("visits")?"POST":"GET","/api/v2/saved-place-cards/"+OWNER+"/"+suffix){
                @Override public jakarta.servlet.ServletInputStream getInputStream(){reads.incrementAndGet();throw new AssertionError("body must remain unread");}
            };
            var response=new MockHttpServletResponse();filter(command->active(Channel.NATIVE)).doFilter(request,response,(a,b)->{throw new AssertionError("unauthenticated chain");});
            assertThat(response.getStatus()).isEqualTo(401);assertThat(reads).hasValue(0);
            request.addHeader("Authorization","Bearer opaque");
            filter(command->active(Channel.NATIVE)).doFilter(request,new MockHttpServletResponse(),(a,b)->assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(new VisitRequestPrincipal(OWNER)));
            assertThat(reads).hasValue(0);SecurityContextHolder.clearContext();
        }
        assertThat(SavedPlaceVisitAuthenticationFilter.VISIT_ROUTE.matcher("/api/v2/saved-place-cards/"+OWNER+"/visit-plan").matches()).isFalse();
    }

	@Test
	void bearerMapsTheExactResolveTupleToTheMinimalVisitPrincipal() throws Exception {
		AtomicReference<ResolveAccessCommand> command = new AtomicReference<>();
		var filter = filter(candidate -> {
			command.set(candidate);
			return active(Channel.NATIVE);
		});
		MockHttpServletRequest request = visitRequest("GET", "visit-state");
		request.addHeader("Authorization", "Bearer opaque");
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request, response, (currentRequest, currentResponse) -> {
			Object principal = SecurityContextHolder.getContext()
					.getAuthentication().getPrincipal();
			assertThat(principal).isEqualTo(new VisitRequestPrincipal(OWNER));
			assertThat(principal.toString()).doesNotContain(OWNER.toString(), SESSION.toString());
		});

		assertThat(command.get()).isEqualTo(new ResolveAccessCommand(
				"opaque", ResolveSessionUseCase.CredentialSource.BEARER, false, null));
		assertThat(response.getContentAsByteArray()).isEmpty();
	}

	@Test
	void cookieMutationRequiresOriginFetchAndDoubleSubmitBeforeResolution() throws Exception {
		AtomicInteger resolutions = new AtomicInteger();
		var filter = filter(command -> {
			resolutions.incrementAndGet();
			assertThat(command).isEqualTo(new ResolveAccessCommand(
					"opaque", ResolveSessionUseCase.CredentialSource.COOKIE, true, CSRF));
			return active(Channel.WEB);
		});
		MockHttpServletRequest request = visitRequest("PUT", "visit-plan");
		request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=opaque; "
				+ AuthSecurityCookies.CSRF + "=" + CSRF);
		request.addHeader("Origin", "http://localhost:3000");
		request.addHeader("Sec-Fetch-Site", "same-origin");
		request.addHeader("X-PinPop-CSRF", CSRF);
		AtomicBoolean chained = new AtomicBoolean();

		filter.doFilter(request, new MockHttpServletResponse(),
				(currentRequest, currentResponse) -> chained.set(true));

		assertThat(chained).isTrue();
		assertThat(resolutions).hasValue(1);

		MockHttpServletRequest missingOrigin = visitRequest("PUT", "visit-plan");
		missingOrigin.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=opaque; "
				+ AuthSecurityCookies.CSRF + "=" + CSRF);
		missingOrigin.addHeader("X-PinPop-CSRF", CSRF);
		MockHttpServletResponse rejected = new MockHttpServletResponse();
		filter.doFilter(missingOrigin, rejected,
				(currentRequest, currentResponse) -> {
					throw new AssertionError("must not run");
				});
		assertThat(body(rejected)).contains("\"code\":\"AUTH_FORBIDDEN\"");
		assertThat(resolutions).hasValue(1);
	}

	@Test
	void credentialConflictsRestrictedSessionsAndTerminalCookieFailuresStayAuthOwned()
			throws Exception {
		AtomicInteger resolutions = new AtomicInteger();
		var active = filter(command -> {
			resolutions.incrementAndGet();
			return active(Channel.NATIVE);
		});
		MockHttpServletRequest conflict = visitRequest("GET", "visit-state");
		conflict.addHeader("Cookie", "unrelated=value");
		conflict.addHeader("Authorization", "Bearer opaque");
		MockHttpServletResponse conflictResponse = new MockHttpServletResponse();
		active.doFilter(conflict, conflictResponse,
				(currentRequest, currentResponse) -> {
					throw new AssertionError("must not run");
				});
		assertThat(body(conflictResponse)).contains("AUTH_CREDENTIAL_CONFLICT");
		assertThat(resolutions).hasValue(0);

		var restricted = filter(command -> new AccessSession(
				RequestPrincipal.user(OWNER, SESSION), Channel.NATIVE,
				State.PENDING_CONFIRMATION, false));
		MockHttpServletRequest pending = visitRequest("GET", "visit-state");
		pending.addHeader("Authorization", "Bearer opaque");
		MockHttpServletResponse pendingResponse = new MockHttpServletResponse();
		restricted.doFilter(pending, pendingResponse,
				(currentRequest, currentResponse) -> {
					throw new AssertionError("must not run");
				});
		assertThat(body(pendingResponse)).contains("AUTH_SESSION_CONFIRMATION_REQUIRED");

		var terminal = filter(command -> {
			throw new AuthSessionException(
					AuthSessionException.Code.AUTH_SESSION_REVOKED);
		});
		MockHttpServletRequest revoked = visitRequest("GET", "visit-state");
		revoked.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=opaque");
		MockHttpServletResponse revokedResponse = new MockHttpServletResponse();
		terminal.doFilter(revoked, revokedResponse,
				(currentRequest, currentResponse) -> {
					throw new AssertionError("must not run");
				});
		assertThat(body(revokedResponse)).contains("AUTH_SESSION_REVOKED");
		assertThat(revokedResponse.getHeaders("Set-Cookie")).hasSize(5);
	}

	@Test
	void outsideRouteIsNeverResolvedAndUnsupportedMethodStillAuthenticatesOnce()
			throws Exception {
		AtomicInteger resolutions = new AtomicInteger();
		var filter = filter(command -> {
			resolutions.incrementAndGet();
			return active(Channel.NATIVE);
		});
		MockHttpServletRequest outside = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		AtomicBoolean outsideChain = new AtomicBoolean();
		filter.doFilter(outside, new MockHttpServletResponse(),
				(currentRequest, currentResponse) -> outsideChain.set(true));
		assertThat(outsideChain).isTrue();
		assertThat(resolutions).hasValue(0);

		MockHttpServletRequest patch = visitRequest("PATCH", "visit-plan");
		patch.addHeader("Authorization", "Bearer opaque");
		AtomicBoolean patchChain = new AtomicBoolean();
		filter.doFilter(patch, new MockHttpServletResponse(),
				(currentRequest, currentResponse) -> patchChain.set(true));
		assertThat(patchChain).isTrue();
		assertThat(resolutions).hasValue(1);
	}

	@Test
	void rawAndEncodedMatrixOnlySegmentsStayOutsideTheVisitMatcher() {
		var filter = filter(command -> active(Channel.NATIVE));
		for (String cardSegment : new String[] {
				";foo=bar", ";", "%3Bfoo=bar", "%3b" }) {
			assertThat(filter.shouldNotFilter(rawVisitRequest(cardSegment))).isTrue();
		}
		for (String cardSegment : new String[] {
				"10000000-0000-4000-8000-000000000190;foo=bar",
				"10000000-0000-4000-8000-000000000190;",
				"10000000-0000-4000-8000-000000000190;;",
				"10000000-0000-4000-8000-000000000190%3Bfoo=bar",
				"10000000-0000-4000-8000-000000000190%3bfoo=bar",
				"%310000000-0000-4000-8000-000000000190" }) {
			assertThat(filter.shouldNotFilter(rawVisitRequest(cardSegment))).isFalse();
		}
	}

	private static SavedPlaceVisitAuthenticationFilter filter(
			ResolveSessionUseCase resolver) {
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("resolver", resolver);
		AuthRuntimeSettings settings = settings();
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		return new SavedPlaceVisitAuthenticationFilter(
				settings, beans.getBeanProvider(ResolveSessionUseCase.class), cookies,
				new AuthRequestSecurity(settings, cookies), new AuthProblemWriter(),
				new AuthCookieWriter());
	}

	private static AuthRuntimeSettings settings() {
		return new AuthRuntimeSettings(true, true, false, false, false,
				"http://localhost:3000", "terms-v1", "privacy-v1", "");
	}

	private static AccessSession active(Channel channel) {
		return new AccessSession(RequestPrincipal.user(OWNER, SESSION),
				channel, State.ACTIVE, false);
	}

	private static MockHttpServletRequest visitRequest(String method, String suffix) {
		return new MockHttpServletRequest(method,
				"/api/v1/saved-place-cards/10000000-0000-4000-8000-000000000190/"
						+ suffix);
	}

	private static MockHttpServletRequest rawVisitRequest(String cardSegment) {
		String uri = "/api/v1/saved-place-cards/" + cardSegment + "/visit-state";
		MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
		request.setRequestURI(uri);
		return request;
	}

	private static String body(MockHttpServletResponse response) {
		return new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
	}
}
