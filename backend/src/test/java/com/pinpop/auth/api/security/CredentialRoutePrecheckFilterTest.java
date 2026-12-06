package com.pinpop.auth.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CredentialRoutePrecheckFilterTest {

	private static final String ORIGIN = "http://127.0.0.1:18080";

	private CredentialRoutePrecheckFilter filter;

	@BeforeEach
	void setUp() {
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false,
				true, false, ORIGIN, "2026-08-01", "2026-08-01", "");
		this.filter = new CredentialRoutePrecheckFilter(settings, cookies,
				new AuthRequestSecurity(settings, cookies), new AuthProblemWriter());
	}

	@Test
	void currentRequiresOnlyTheSelectedSignupCookieAndSameOriginFetch() throws Exception {
		MockHttpServletRequest request = request("GET",
				"/api/v1/auth/signup-continuations/current", null);
		request.addHeader("Cookie", "__Host-pinpop_access=ambient; "
				+ "__Host-pinpop_refresh=ambient; __Host-pinpop_signup=selected");
		request.addHeader("Sec-Fetch-Site", "same-origin");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicReference<Boolean> invoked = new AtomicReference<>(false);

		this.filter.doFilter(request, response,
				(req, res) -> invoked.set(true));

		assertThat(invoked.get()).isTrue();
		assertThat(response.getStatus()).isEqualTo(200);
	}

	@Test
	void currentRejectsAuthorizationBeforeDownstreamLookup() throws Exception {
		MockHttpServletRequest request = request("GET",
				"/api/v1/auth/signup-continuations/current", null);
		request.addHeader("Cookie", "__Host-pinpop_signup=selected");
		request.addHeader("Authorization", "Bearer ambient");
		request.addHeader("Sec-Fetch-Site", "same-origin");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
	}

	@Test
	void currentRejectsMissingFetchMetadataBeforeDownstreamLookup() throws Exception {
		MockHttpServletRequest request = request("GET",
				"/api/v1/auth/signup-continuations/current", null);
		request.addHeader("Cookie", "__Host-pinpop_signup=selected");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicReference<Boolean> invoked = new AtomicReference<>(false);

		this.filter.doFilter(request, response,
				(req, res) -> invoked.set(true));

		assertThat(invoked.get()).isFalse();
		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(response.getContentAsString()).contains("AUTH_FORBIDDEN");
	}

	@Test
	void webContinuationChecksSignupOriginCsrfAndReplaysTheBody() throws Exception {
		String body = "{\"channel\":\"web\",\"mode\":\"replay\"}";
		String csrf = "A".repeat(43);
		MockHttpServletRequest request = request("POST",
				"/api/v1/auth/signup-continuations/complete", body);
		request.addHeader("Cookie", "__Host-pinpop_access=ambient; "
				+ "__Host-pinpop_signup=selected; __Host-pinpop_csrf=" + csrf);
		request.addHeader("Origin", ORIGIN);
		request.addHeader("Sec-Fetch-Site", "same-origin");
		request.addHeader("X-PinPop-CSRF", csrf);
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicReference<String> replayed = new AtomicReference<>();

		this.filter.doFilter(request, response, (req, res) -> {
			HttpServletRequest forwarded = (HttpServletRequest) req;
			replayed.set(new String(forwarded.getInputStream().readAllBytes(),
					StandardCharsets.UTF_8));
			assertThat(forwarded.getAttribute(
					CredentialRoutePrecheckFilter.CHANNEL_ATTRIBUTE)).isEqualTo("web");
		});

		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(replayed.get()).isEqualTo(body);
	}

	@Test
	void webContinuationRejectsAuthorizationBeforeDownstreamLookup() throws Exception {
		String csrf = "A".repeat(43);
		MockHttpServletRequest request = request("POST",
				"/api/v1/auth/signup-continuations/complete",
				"{\"channel\":\"web\",\"mode\":\"replay\"}");
		request.addHeader("Cookie", "__Host-pinpop_signup=selected; "
				+ AuthSecurityCookies.CSRF + "=" + csrf);
		request.addHeader("Authorization", "Bearer ambient");
		request.addHeader("Origin", ORIGIN);
		request.addHeader("Sec-Fetch-Site", "same-origin");
		request.addHeader("X-PinPop-CSRF", csrf);
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
	}

	@Test
	void webMutationRejectsEveryNoncanonicalCsrfWireShape() throws Exception {
		for (String csrf : List.of("x", "A".repeat(43) + "=",
				"A".repeat(42) + "B")) {
			MockHttpServletRequest request = request("POST",
					"/api/v1/auth/signup-continuations/complete",
					"{\"channel\":\"web\",\"mode\":\"replay\"}");
			request.addHeader("Cookie", "__Host-pinpop_signup=selected; "
					+ AuthSecurityCookies.CSRF + "=" + csrf);
			request.addHeader("Origin", ORIGIN);
			request.addHeader("Sec-Fetch-Site", "same-origin");
			request.addHeader("X-PinPop-CSRF", csrf);
			MockHttpServletResponse response = new MockHttpServletResponse();
			AtomicReference<Boolean> invoked = new AtomicReference<>(false);

			this.filter.doFilter(request, response,
					(req, res) -> invoked.set(true));

			assertThat(invoked.get()).as(csrf).isFalse();
			assertThat(response.getStatus()).as(csrf).isEqualTo(403);
			assertThat(response.getContentAsString()).as(csrf)
					.contains("AUTH_CSRF_INVALID");
		}
	}

	@Test
	void nativeContinuationRejectsAnyAmbientCookieBeforeDownstreamLookup() throws Exception {
		MockHttpServletRequest request = request("POST",
				"/api/v1/auth/signup-continuations/cancel",
				"{\"channel\":\"native\",\"signupTicket\":\"ticket\",\"verifier\":\"v\"}");
		request.addHeader("Cookie", "unrelated=ambient");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicReference<Boolean> invoked = new AtomicReference<>(false);

		this.filter.doFilter(request, response,
				(req, res) -> invoked.set(true));

		assertThat(invoked.get()).isFalse();
		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
	}

	@Test
	void nativeTicketExchangeRejectsAuthorizationWithoutReadingItsBody() throws Exception {
		MockHttpServletRequest request = request("POST",
				"/api/v1/auth/native-tickets/exchange",
				"{\"ticket\":\"ticket\",\"verifier\":\"verifier\"}");
		request.addHeader("Authorization", "Bearer ambient");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentAsString()).contains("AUTH_CREDENTIAL_CONFLICT");
	}

	@Test
	void duplicateChannelIsRejectedByTheStrictPrecheckParser() throws Exception {
		MockHttpServletRequest request = request("POST",
				"/api/v1/auth/signup-continuations/complete",
				"{\"channel\":\"web\",\"channel\":\"native\"}");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(400);
		assertThat(response.getContentAsString()).contains("AUTH_REQUEST_INVALID");
	}

	@Test
	void duplicateContentTypeHeadersAreRejectedBeforeEitherJsonDecoderRuns()
			throws Exception {
		MockHttpServletRequest base = new MockHttpServletRequest("POST",
				"/api/v1/auth/signup-continuations/complete");
		base.setContent("{\"channel\":\"web\"}".getBytes(StandardCharsets.UTF_8));
		HttpServletRequest request = new jakarta.servlet.http.HttpServletRequestWrapper(base) {
			@Override
			public java.util.Enumeration<String> getHeaders(String name) {
				if ("Content-Type".equalsIgnoreCase(name)) {
					return Collections.enumeration(List.of(
							MediaType.APPLICATION_JSON_VALUE,
							MediaType.APPLICATION_JSON_VALUE));
				}
				return super.getHeaders(name);
			}
		};
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.filter.doFilter(request, response,
				(req, res) -> { throw new AssertionError("downstream must not run"); });

		assertThat(response.getStatus()).isEqualTo(415);
		assertThat(response.getContentAsString()).contains("AUTH_UNSUPPORTED_MEDIA_TYPE");
	}

	@Test
	void wrongMethodRouteSkipsInputPrechecksAndReachesTheSecurityDenyRule()
			throws Exception {
		MockHttpServletRequest request = request("GET",
				"/api/v1/auth/signup-continuations/complete", null);
		request.addHeader("Authorization", "malformed ambient input");
		MockHttpServletResponse response = new MockHttpServletResponse();
		AtomicReference<Boolean> invoked = new AtomicReference<>(false);

		this.filter.doFilter(request, response, (req, res) -> invoked.set(true));

		assertThat(invoked.get()).isTrue();
		assertThat(response.getStatus()).isEqualTo(200);
	}

	@Test
	void callbackEnvelopeAndPreClaimChannelCredentialSelectionStaySeparate() throws Exception {
		MockHttpServletRequest envelope = request("GET", "/api/v1/auth/kakao/callback", null);
		MockHttpServletResponse malformed = new MockHttpServletResponse();
		this.filter.doFilter(envelope, malformed,
				(req, res) -> { throw new AssertionError("downstream must not run"); });
		assertThat(malformed.getContentAsString()).contains("AUTH_LOGIN_STATE_INVALID");
		assertProviderHeaders(malformed);

		MockHttpServletRequest web = request("GET", "/api/v1/auth/kakao/callback", null);
		web.setQueryString("state=s&code=c");
		web.addHeader("Cookie", "ambient=value; __Host-pinpop_access=ambient-access; "
				+ "__Host-pinpop_refresh=ambient-refresh; __Host-pinpop_csrf=ambient-csrf; "
				+ "__Host-pinpop_signup=ambient-signup; __Host-pinpop_login=selected");
		MockHttpServletResponse redirect = new MockHttpServletResponse();
		this.filter.doFilter(web, redirect, (req, res) ->
				((MockHttpServletResponse) res).setStatus(303));
		assertThat(redirect.getStatus()).isEqualTo(303);
		assertProviderHeaders(redirect);
		assertThat(this.filter.callbackBindingBeforeClaim(web,
				CredentialRoutePrecheckFilter.CallbackChannel.WEB)).isEqualTo("selected");

		MockHttpServletRequest nativeRequest = request("GET",
				"/api/v1/auth/kakao/callback", null);
		nativeRequest.addHeader("Cookie", "ambient=value");
		nativeRequest.addHeader("Authorization", "Bearer ambient");
		assertThat(this.filter.callbackBindingBeforeClaim(nativeRequest,
				CredentialRoutePrecheckFilter.CallbackChannel.NATIVE)).isNull();
	}

	@Test
	void webCallbackRejectsMissingMalformedAndDuplicateSelectedAuthority() {
		MockHttpServletRequest missing = request("GET", "/api/v1/auth/kakao/callback", null);
		missing.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=ambient");
		assertCallbackFailure(missing, AuthSessionException.Code.AUTH_LOGIN_BINDING_INVALID);

		MockHttpServletRequest malformed = request("GET", "/api/v1/auth/kakao/callback", null);
		malformed.addHeader("Cookie", AuthSecurityCookies.LOGIN);
		assertCallbackFailure(malformed, AuthSessionException.Code.AUTH_CREDENTIAL_MALFORMED);

		MockHttpServletRequest duplicate = request("GET", "/api/v1/auth/kakao/callback", null);
		duplicate.addHeader("Cookie", AuthSecurityCookies.LOGIN + "=first; "
				+ AuthSecurityCookies.LOGIN + "=second");
		assertCallbackFailure(duplicate, AuthSessionException.Code.AUTH_CREDENTIAL_CONFLICT);

		MockHttpServletRequest duplicateAuthorization = request(
				"GET", "/api/v1/auth/kakao/callback", null);
		duplicateAuthorization.addHeader("Authorization", "first");
		duplicateAuthorization.addHeader("Authorization", "second");
		duplicateAuthorization.addHeader("Cookie", AuthSecurityCookies.LOGIN + "=selected");
		assertCallbackFailure(duplicateAuthorization,
				AuthSessionException.Code.AUTH_CREDENTIAL_CONFLICT);
	}

	@Test
	void callbackEnvelopeAcceptsExactly2048QueryBytesAndRejectsOverflowOrBody()
			throws Exception {
		String prefix = "state=s&code=";
		MockHttpServletRequest exact = request("GET", "/api/v1/auth/kakao/callback", null);
		exact.setQueryString(prefix + "c".repeat(2_048 - prefix.length()));
		MockHttpServletResponse exactResponse = new MockHttpServletResponse();
		AtomicReference<Boolean> invoked = new AtomicReference<>(false);
		this.filter.doFilter(exact, exactResponse, (req, res) -> invoked.set(true));
		assertThat(invoked.get()).isTrue();

		MockHttpServletRequest overflow = request(
				"GET", "/api/v1/auth/kakao/callback", null);
		overflow.setQueryString(prefix + "c".repeat(2_049 - prefix.length()));
		MockHttpServletResponse overflowResponse = new MockHttpServletResponse();
		this.filter.doFilter(overflow, overflowResponse,
				(req, res) -> { throw new AssertionError("downstream must not run"); });
		assertThat(overflowResponse.getStatus()).isEqualTo(400);
		assertThat(overflowResponse.getContentAsString()).contains("AUTH_LOGIN_STATE_INVALID");
		assertProviderHeaders(overflowResponse);

		MockHttpServletRequest withBody = request(
				"GET", "/api/v1/auth/kakao/callback", "{}");
		withBody.setQueryString("state=s&code=c");
		MockHttpServletResponse bodyResponse = new MockHttpServletResponse();
		this.filter.doFilter(withBody, bodyResponse,
				(req, res) -> { throw new AssertionError("downstream must not run"); });
		assertThat(bodyResponse.getStatus()).isEqualTo(400);
		assertThat(bodyResponse.getContentAsString()).contains("AUTH_LOGIN_STATE_INVALID");
		assertProviderHeaders(bodyResponse);
	}

	@Test
	void selectedCookieRejectsWhitespaceAroundItsNameOrValue() {
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		for (String header : java.util.List.of("__Host-pinpop_signup =value",
				"__Host-pinpop_signup= value", "__Host-pinpop_signup=value ")) {
			MockHttpServletRequest request = request("GET", "/", null);
			request.addHeader("Cookie", header);
			org.assertj.core.api.Assertions.assertThatThrownBy(() -> cookies.selected(request,
					AuthSecurityCookies.SIGNUP)).isInstanceOf(
						com.pinpop.auth.application.port.in.session.AuthSessionException.class);
		}
	}

	private static MockHttpServletRequest request(String method, String path, String body) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		if (body != null) {
			request.setContentType(MediaType.APPLICATION_JSON_VALUE);
			request.setContent(body.getBytes(StandardCharsets.UTF_8));
		}
		return request;
	}

	private void assertCallbackFailure(MockHttpServletRequest request,
			AuthSessionException.Code expected) {
		assertThatThrownBy(() -> this.filter.callbackBindingBeforeClaim(request,
				CredentialRoutePrecheckFilter.CallbackChannel.WEB))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(expected));
	}

	private static void assertProviderHeaders(MockHttpServletResponse response) {
		assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
		assertThat(response.getHeader("Pragma")).isEqualTo("no-cache");
		assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
		assertThat(response.getHeader("Content-Security-Policy"))
				.isEqualTo("default-src 'none'");
	}
}
