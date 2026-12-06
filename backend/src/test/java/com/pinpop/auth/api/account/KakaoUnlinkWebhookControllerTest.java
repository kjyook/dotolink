package com.pinpop.auth.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;

import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.bootstrap.account.KakaoAdminCredential;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class KakaoUnlinkWebhookControllerTest {

	private AcceptUnlinkWebhookUseCase useCase;

	private KakaoUnlinkWebhookController controller;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, false, false, true,
				false, "", "", "", "1234");
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		ObjectProvider<KakaoAdminCredential> admin = mock(ObjectProvider.class);
		when(admin.getIfAvailable()).thenReturn(new KakaoAdminCredential("admin-key"));
		ObjectProvider<AcceptUnlinkWebhookUseCase> provider = mock(ObjectProvider.class);
		this.useCase = mock(AcceptUnlinkWebhookUseCase.class);
		when(provider.getIfAvailable()).thenReturn(this.useCase);
		this.controller = new KakaoUnlinkWebhookController(settings,
				new AuthRequestSecurity(settings, cookies), admin, provider);
	}

	@Test
	void validEnvelopeCanonicalizesFutureReferrerAndIgnoresOpaqueGroupToken() {
		MockHttpServletRequest request = request(
				"app_id=1234&user_id=42&referrer_type=FUTURE_REASON&group_user_token=a=b");
		request.addHeader("Authorization", "KakaoAK admin-key");
		when(this.useCase.accept(org.mockito.ArgumentMatchers.eq(new CanonicalKakaoSubject("42")),
				org.mockito.ArgumentMatchers.eq(UnlinkReferrer.OTHER),
				org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new AcceptUnlinkWebhookUseCase.Receipt(true));

		MockHttpServletResponse servletResponse = new MockHttpServletResponse();
		ResponseEntity<Void> response = this.controller.accept(request, servletResponse);

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(response.getBody()).isNull();
		assertProviderHeaders(servletResponse);
		verify(this.useCase).accept(org.mockito.ArgumentMatchers.eq(new CanonicalKakaoSubject("42")),
				org.mockito.ArgumentMatchers.eq(UnlinkReferrer.OTHER),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void duplicateCredentialHeaderFailsBeforeBodyMutation() {
		MockHttpServletRequest request = request(
				"app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE");
		request.addHeader("Authorization", "KakaoAK admin-key");
		request.addHeader("Authorization", "KakaoAK admin-key");

		MockHttpServletResponse response = new MockHttpServletResponse();
		assertThat(this.controller.accept(request, response).getStatusCode().value())
				.isEqualTo(401);
		assertProviderHeaders(response);
		verify(this.useCase, never()).accept(any(), any(),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void duplicateFormFieldFailsBeforeMutation() {
		MockHttpServletRequest request = request(
				"app_id=1234&app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE");
		request.addHeader("Authorization", "KakaoAK admin-key");

		MockHttpServletResponse response = new MockHttpServletResponse();
		assertThat(this.controller.accept(request, response).getStatusCode().value())
				.isEqualTo(400);
		assertProviderHeaders(response);
		verify(this.useCase, never()).accept(any(), any(),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void invalidBodySizeAndMediaTypeUseClosedProtocolStatuses() {
		MockHttpServletRequest tooLarge = request("x".repeat(4_097));
		tooLarge.addHeader("Authorization", "KakaoAK admin-key");
		MockHttpServletResponse tooLargeResponse = new MockHttpServletResponse();
		assertThat(this.controller.accept(tooLarge, tooLargeResponse).getStatusCode().value())
				.isEqualTo(413);

		MockHttpServletRequest unsupported = request(
				"app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE");
		unsupported.addHeader("Authorization", "KakaoAK admin-key");
		unsupported.setContentType("application/json");
		MockHttpServletResponse unsupportedResponse = new MockHttpServletResponse();
		assertThat(this.controller.accept(unsupported, unsupportedResponse).getStatusCode().value())
				.isEqualTo(415);

		MockHttpServletRequest duplicate = new MockHttpServletRequest("POST",
				"/api/v1/auth/providers/kakao/unlink-events") {
			@Override
			public java.util.Enumeration<String> getHeaders(String name) {
				if ("Content-Type".equalsIgnoreCase(name)) {
					return java.util.Collections.enumeration(java.util.List.of(
							"application/x-www-form-urlencoded",
							"application/x-www-form-urlencoded;charset=utf-8"));
				}
				return super.getHeaders(name);
			}
		};
		duplicate.setContent(("app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE")
				.getBytes(StandardCharsets.UTF_8));
		duplicate.addHeader("Authorization", "KakaoAK admin-key");
		MockHttpServletResponse duplicateResponse = new MockHttpServletResponse();
		assertThat(this.controller.accept(duplicate, duplicateResponse).getStatusCode().value())
				.isEqualTo(415);

		assertProviderHeaders(tooLargeResponse);
		assertProviderHeaders(unsupportedResponse);
		assertProviderHeaders(duplicateResponse);
		verify(this.useCase, never()).accept(any(), any(),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void nonAsciiAdminKeyCannotAliasAsciiCredential() {
		MockHttpServletRequest request = request(
				"app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE");
		request.addHeader("Authorization", "KakaoAK admin-ke\u00ff");
		MockHttpServletResponse response = new MockHttpServletResponse();

		assertThat(this.controller.accept(request, response).getStatusCode().value())
				.isEqualTo(401);
		assertProviderHeaders(response);
		verify(this.useCase, never()).accept(any(), any(),
				org.mockito.ArgumentMatchers.anyLong());
	}

	@Test
	void validEnvelopeAlwaysReceivesProtocolAckWithoutClaimingDurability() {
		when(this.useCase.accept(any(), any(), org.mockito.ArgumentMatchers.anyLong()))
				.thenReturn(new AcceptUnlinkWebhookUseCase.Receipt(false))
				.thenThrow(new IllegalStateException("dependencies unavailable"));
		for (int delivery = 0; delivery < 2; delivery++) {
			MockHttpServletRequest request = request(
					"app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE");
			request.addHeader("Authorization", "KakaoAK admin-key");
			MockHttpServletResponse response = new MockHttpServletResponse();

			assertThat(this.controller.accept(request, response).getStatusCode().value())
					.isEqualTo(200);
			assertThat(response.getContentAsByteArray()).isEmpty();
			assertProviderHeaders(response);
		}
	}

	private static MockHttpServletRequest request(String body) {
		MockHttpServletRequest request = new MockHttpServletRequest("POST",
				"/api/v1/auth/providers/kakao/unlink-events");
		request.setContentType("application/x-www-form-urlencoded;charset=utf-8");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static void assertProviderHeaders(MockHttpServletResponse response) {
		assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
		assertThat(response.getHeader("Pragma")).isEqualTo("no-cache");
		assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
		assertThat(response.getHeader("Content-Security-Policy"))
				.isEqualTo("default-src 'none'");
	}
}
