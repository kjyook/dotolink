package com.pinpop.auth.api.session;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AuthBootstrapControllerTest {

	@Test
	void loginFlagDisablesBothChannelsWithoutResolvingAProvider() throws Exception {
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, false, false,
				true, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		AuthBootstrapController controller = new AuthBootstrapController(settings,
				new AuthRequestSecurity(settings, cookies), new AuthCookieWriter());

		for (String channel : java.util.List.of("web", "native")) {
			MockHttpServletRequest request = new MockHttpServletRequest("GET",
					"/api/v1/auth/bootstrap");
			request.setQueryString("channel=" + channel);
			request.addParameter("channel", channel);
			Object result = controller.bootstrap(request, new MockHttpServletResponse());
			assertThat(result).isInstanceOfSatisfying(
					AuthBootstrapController.EnabledBootstrap.class,
					bootstrap -> assertThat(bootstrap.channelReady()).isFalse());
		}
	}

	@Test
	void validRefreshWithMalformedCsrfRequiresRebindWithoutAnonymousCookie()
			throws Exception {
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false,
				false, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		AuthBootstrapController controller = new AuthBootstrapController(settings,
				new AuthRequestSecurity(settings, cookies), new AuthCookieWriter());
		for (String csrf : java.util.List.of("", "x", "A".repeat(43) + "=",
				"A".repeat(42) + "B")) {
			MockHttpServletRequest request = bootstrapRequest();
			request.addHeader("Cookie", AuthSecurityCookies.REFRESH + "=pp_rt_v1."
					+ "A".repeat(43) + "; " + AuthSecurityCookies.CSRF + "=" + csrf);
			MockHttpServletResponse response = new MockHttpServletResponse();

			assertThat(controller.bootstrap(request, response))
					.as(csrf).isInstanceOf(AuthBootstrapController.EnabledBootstrap.class);
			assertThat(response.getHeaders("Set-Cookie")).as(csrf).isEmpty();
		}
	}

	@Test
	void duplicateCsrfRemainsAmbiguousEvenWithAValidRefresh() {
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false,
				false, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		AuthBootstrapController controller = new AuthBootstrapController(settings,
				new AuthRequestSecurity(settings, cookies), new AuthCookieWriter());
		MockHttpServletRequest request = new MockHttpServletRequest("GET",
				"/api/v1/auth/bootstrap");
		request.setQueryString("channel=web");
		request.addParameter("channel", "web");
		request.addHeader("Cookie", AuthSecurityCookies.REFRESH + "=pp_rt_v1."
				+ "A".repeat(43) + "; " + AuthSecurityCookies.CSRF + "=first; "
				+ AuthSecurityCookies.CSRF + "=second");

		org.assertj.core.api.Assertions.assertThatThrownBy(
				() -> controller.bootstrap(request, new MockHttpServletResponse()))
				.isInstanceOf(com.pinpop.auth.application.port.in.session
						.AuthSessionException.class)
				.extracting("code")
				.isEqualTo(com.pinpop.auth.application.port.in.session
						.AuthSessionException.Code.AUTH_CREDENTIAL_CONFLICT);
	}

	@Test
	void malformedCsrfWithoutRefreshRemainsMalformed() {
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false,
				false, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		AuthBootstrapController controller = new AuthBootstrapController(settings,
				new AuthRequestSecurity(settings, cookies), new AuthCookieWriter());
		for (String csrf : java.util.List.of("", "x", "A".repeat(43) + "=",
				"A".repeat(42) + "B")) {
			MockHttpServletRequest request = bootstrapRequest();
			request.addHeader("Cookie", AuthSecurityCookies.CSRF + "=" + csrf);

			org.assertj.core.api.Assertions.assertThatThrownBy(
					() -> controller.bootstrap(request, new MockHttpServletResponse()))
					.as(csrf)
					.isInstanceOf(com.pinpop.auth.application.port.in.session
							.AuthSessionException.class)
					.extracting("code")
					.isEqualTo(com.pinpop.auth.application.port.in.session
							.AuthSessionException.Code.AUTH_CREDENTIAL_MALFORMED);
		}
	}

	@Test
	void refreshWireMustBeTheCanonicalThirtyTwoByteCredential() {
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false,
				false, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		AuthBootstrapController controller = new AuthBootstrapController(settings,
				new AuthRequestSecurity(settings, cookies), new AuthCookieWriter());
		for (String refresh : java.util.List.of("x", "A".repeat(43) + "=",
				"A".repeat(42) + "B")) {
			MockHttpServletRequest request = bootstrapRequest();
			request.addHeader("Cookie", AuthSecurityCookies.REFRESH + "=pp_rt_v1."
					+ refresh);

			org.assertj.core.api.Assertions.assertThatThrownBy(
					() -> controller.bootstrap(request, new MockHttpServletResponse()))
					.as(refresh)
					.isInstanceOf(com.pinpop.auth.application.port.in.session
							.AuthSessionException.class)
					.extracting("code")
					.isEqualTo(com.pinpop.auth.application.port.in.session
							.AuthSessionException.Code.AUTH_CREDENTIAL_MALFORMED);
		}
	}

	private static MockHttpServletRequest bootstrapRequest() {
		MockHttpServletRequest request = new MockHttpServletRequest("GET",
				"/api/v1/auth/bootstrap");
		request.setQueryString("channel=web");
		request.addParameter("channel", "web");
		return request;
	}
}
