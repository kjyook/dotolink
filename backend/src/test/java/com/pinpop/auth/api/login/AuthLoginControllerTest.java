package com.pinpop.auth.api.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.CredentialRoutePrecheckFilter;
import com.pinpop.auth.api.login.AuthLoginController.HttpSettings;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.CallbackCommand;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.CallbackResult;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.Outcome;
import com.pinpop.auth.application.port.in.login.LoginReturnTarget;
import com.pinpop.auth.application.port.in.login.StartLoginUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase.Projection;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(OutputCaptureExtension.class)
class AuthLoginControllerTest {

	@Test
	void disabledNativeCallbackStopsBeforeBindingClaimOrProviderCompletion() {
		CompleteLoginCallbackUseCase callbacks = mock(CompleteLoginCallbackUseCase.class);
		CredentialRoutePrecheckFilter precheck = mock(CredentialRoutePrecheckFilter.class);
		HttpSettings settings = new HttpSettings(false, "");
		when(callbacks.channelForState("state"))
				.thenReturn(CompleteLoginCallbackUseCase.Channel.NATIVE);
		HttpServletRequest request = mock(HttpServletRequest.class);
		when(request.getParameterMap()).thenReturn(Map.of(
				"state", new String[] { "state" },
				"code", new String[] { "authorization-code" }));
		HttpServletResponse response = mock(HttpServletResponse.class);
		AuthLoginController controller = new AuthLoginController(
				mock(StartLoginUseCase.class), callbacks, mock(AuthJsonRequestDecoder.class),
				mock(AuthRequestSecurity.class), precheck, mock(AuthCookieWriter.class),
				mock(AuthHandoffCookieProjector.class), settings);

		assertThatThrownBy(() -> controller.callback(request, response))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_CHANNEL_DISABLED));

		verify(precheck, never()).callbackBindingBeforeClaim(any(), any());
		verify(callbacks, never()).complete(any());
	}

	@Test
	void authorizationConflictStopsBeforeClaimProviderAndPrivateDiagnostics(
			CapturedOutput output) {
		String privateValue = "PRIVATE_CALLBACK_SENTINEL";
		CompleteLoginCallbackUseCase callbacks = mock(CompleteLoginCallbackUseCase.class);
		when(callbacks.channelForState(privateValue))
				.thenReturn(CompleteLoginCallbackUseCase.Channel.WEB);
		MockHttpServletRequest request = callbackRequest(privateValue, privateValue);
		request.addHeader("Cookie", AuthSecurityCookies.ACCESS + "=" + privateValue + "; "
				+ AuthSecurityCookies.LOGIN + "=" + privateValue);
		request.addHeader("Authorization", privateValue);
		MockHttpServletResponse response = new MockHttpServletResponse();
		AuthLoginController controller = controller(callbacks, actualPrecheck());

		assertThatThrownBy(() -> controller.callback(request, response))
				.isInstanceOfSatisfying(AuthSessionException.class, failure -> {
					assertThat(failure.code()).isEqualTo(
							AuthSessionException.Code.AUTH_CREDENTIAL_CONFLICT);
					assertThat(failure.toString()).doesNotContain(privateValue);
				});

		verify(callbacks).channelForState(privateValue);
		verify(callbacks, never()).complete(any());
		assertThat(response.getContentAsByteArray()).isEmpty();
		assertProviderHeaders(response);
		assertThat(output.getAll()).doesNotContain(privateValue);
		assertThat(new CallbackCommand(privateValue, privateValue, null, privateValue).toString())
				.doesNotContain(privateValue);
		assertThat(new CallbackResult(CompleteLoginCallbackUseCase.Channel.WEB,
				LoginReturnTarget.ME,
				CompleteLoginCallbackUseCase.Outcome.SIGNUP_POLICY_REQUIRED,
				null, privateValue, Instant.parse("2026-09-01T00:00:00Z")).toString())
				.doesNotContain(privateValue);
		Instant now = Instant.parse("2026-09-01T00:00:00Z");
		IssueSessionUseCase.SessionGrant grant = new IssueSessionUseCase.SessionGrant(
				IssueSessionUseCase.Channel.WEB, now, privateValue, now.plusSeconds(60),
				privateValue, now.plusSeconds(120), now.plusSeconds(180), privateValue,
				false);
		assertThat(List.of(
				new StartLoginUseCase.StartLoginCommand(StartLoginUseCase.Channel.WEB,
						LoginReturnTarget.ME, privateValue, null),
				new StartLoginUseCase.LoginAttemptCreated(
						privateValue, now, privateValue),
				new AuthLoginController.LoginAttemptCreated(privateValue, now),
				grant,
				new Projection(List.of("__Host-pinpop_access=" + privateValue
						+ "; Path=/; Secure; HttpOnly; SameSite=Lax")),
				new AuthSecurityCookies.Selection(Optional.of(privateValue), false)))
				.extracting(Object::toString)
				.allSatisfy(rendered -> assertThat(rendered).doesNotContain(privateValue));
	}

	@Test
	void unknownOrReplayedStateStopsBeforeBindingSelectionAndCompletion() {
		for (String state : List.of("unknown-state", "replayed-state")) {
			CompleteLoginCallbackUseCase callbacks = mock(CompleteLoginCallbackUseCase.class);
			CredentialRoutePrecheckFilter precheck = mock(CredentialRoutePrecheckFilter.class);
			when(callbacks.channelForState(state)).thenThrow(new AuthSessionException(
					AuthSessionException.Code.AUTH_LOGIN_STATE_INVALID));
			MockHttpServletRequest request = callbackRequest(state, "code");
			MockHttpServletResponse response = new MockHttpServletResponse();

			assertThatThrownBy(() -> controller(callbacks, precheck).callback(request, response))
					.isInstanceOfSatisfying(AuthSessionException.class,
							failure -> assertThat(failure.code()).isEqualTo(
									AuthSessionException.Code.AUTH_LOGIN_STATE_INVALID));

			verify(precheck, never()).callbackBindingBeforeClaim(any(), any());
			verify(callbacks, never()).complete(any());
			assertThat(response.getContentAsByteArray()).isEmpty();
			assertProviderHeaders(response);
		}
	}

	@Test
	void webCallbackUsesCleanSessionPathsAndExactFragmentsForEveryReturnTarget()
			throws Exception {
		Instant now = Instant.parse("2026-09-01T00:00:00Z");
		IssueSessionUseCase.SessionGrant grant = new IssueSessionUseCase.SessionGrant(
				IssueSessionUseCase.Channel.WEB, now, "access", now.plusSeconds(60),
				"refresh", now.plusSeconds(120), now.plusSeconds(180), "csrf", false);
		for (LoginReturnTarget target : LoginReturnTarget.values()) {
			for (CallbackCase testCase : callbackCases(target, grant, now)) {
				CompleteLoginCallbackUseCase callbacks = mock(CompleteLoginCallbackUseCase.class);
				CredentialRoutePrecheckFilter precheck = mock(CredentialRoutePrecheckFilter.class);
				MockHttpServletRequest request = callbackRequest("state", "code");
				when(callbacks.channelForState("state"))
						.thenReturn(CompleteLoginCallbackUseCase.Channel.WEB);
				when(precheck.callbackBindingBeforeClaim(request,
						CredentialRoutePrecheckFilter.CallbackChannel.WEB)).thenReturn("binding");
				when(callbacks.complete(any())).thenReturn(testCase.result());
				MockHttpServletResponse response = new MockHttpServletResponse();

				controller(callbacks, precheck).callback(request, response);
                assertThat(request.getAttribute(com.pinpop.auth.application.port.in.HttpOutcome.class.getName()))
                    .isEqualTo(testCase.result().httpOutcome());

				assertThat(response.getStatus()).as(testCase.expectedLocation()).isEqualTo(303);
				assertThat(response.getHeader("Location")).as(testCase.expectedLocation())
						.isEqualTo(testCase.expectedLocation());
				URI location = URI.create(response.getHeader("Location"));
				assertThat(location.getRawQuery()).as(testCase.expectedLocation()).isNull();
				assertThat(location.getRawFragment()).as(testCase.expectedLocation())
						.isEqualTo(testCase.expectedFragment());
				assertThat(response.getContentAsByteArray()).as(testCase.expectedLocation()).isEmpty();
				assertProviderHeaders(response);
				InOrder order = inOrder(callbacks, precheck);
				order.verify(callbacks).channelForState("state");
				order.verify(precheck).callbackBindingBeforeClaim(request,
						CredentialRoutePrecheckFilter.CallbackChannel.WEB);
				order.verify(callbacks).complete(any());
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://native.example/auth/kakao/native",
			"pinpop-dev://auth/kakao/callback" })
	void nativeCallbackUsesFullConfiguredUriForEveryOutcome(String callbackUri,
			CapturedOutput output) throws Exception {
		Instant expiry = Instant.parse("2026-09-01T00:01:00Z");
		String ticket = "ticket/+=&PRIVATE_NATIVE_SENTINEL";
		Map<Outcome, String> fragments = Map.of(
				Outcome.MEMBERSHIP_TICKET, "ticket=ticket%2F%2B%3D%26PRIVATE_NATIVE_SENTINEL",
				Outcome.SIGNUP_POLICY_REQUIRED, "outcome=signup-policy-required"
						+ "&signup_ticket=ticket%2F%2B%3D%26PRIVATE_NATIVE_SENTINEL"
						+ "&expires_at=2026-09-01T00%3A01%3A00Z",
				Outcome.DELETION_PENDING, "outcome=deletion-pending",
				Outcome.CANCELLED, "outcome=cancelled",
				Outcome.RETRYABLE_ERROR, "outcome=retryable-error",
				Outcome.TERMINAL_ERROR, "outcome=terminal-error");
		for (LoginReturnTarget target : LoginReturnTarget.values()) {
			String targetWire = switch (target) {
				case MAP -> "map";
				case ARCHIVE -> "archive";
				case ME -> "me";
			};
			for (var entry : fragments.entrySet()) {
				CompleteLoginCallbackUseCase callbacks = mock(CompleteLoginCallbackUseCase.class);
				when(callbacks.channelForState("state"))
						.thenReturn(CompleteLoginCallbackUseCase.Channel.NATIVE);
				boolean ticketOutcome = entry.getKey() == Outcome.MEMBERSHIP_TICKET
						|| entry.getKey() == Outcome.SIGNUP_POLICY_REQUIRED;
				when(callbacks.complete(any())).thenReturn(new CallbackResult(
						CompleteLoginCallbackUseCase.Channel.NATIVE, target, entry.getKey(),
						null, ticketOutcome ? ticket : null, ticketOutcome ? expiry : null));
				MockHttpServletResponse response = new MockHttpServletResponse();
				AuthLoginController controller = new AuthLoginController(
						mock(StartLoginUseCase.class), callbacks, mock(AuthJsonRequestDecoder.class),
						mock(AuthRequestSecurity.class), actualPrecheck(), mock(AuthCookieWriter.class),
						mock(AuthHandoffCookieProjector.class), new HttpSettings(true, callbackUri));

				controller.callback(callbackRequest("state", "code"), response);

				assertThat(response.getStatus()).isEqualTo(303);
				assertThat(response.getHeader("Location"))
						.isEqualTo(callbackUri + "#" + entry.getValue() + "&return=" + targetWire);
				assertThat(response.getHeaders("Set-Cookie")).isEmpty();
				assertThat(response.getContentAsByteArray()).isEmpty();
				assertProviderHeaders(response);
			}
		}
		assertThat(output.getAll()).doesNotContain("PRIVATE_NATIVE_SENTINEL");
	}

	private static List<CallbackCase> callbackCases(LoginReturnTarget target,
			IssueSessionUseCase.SessionGrant grant, Instant now) {
		String path = switch (target) {
			case MAP -> "/";
			case ARCHIVE -> "/archive";
			case ME -> "/me";
		};
		return List.of(
				new CallbackCase(new CallbackResult(CompleteLoginCallbackUseCase.Channel.WEB,
						target, CompleteLoginCallbackUseCase.Outcome.SESSION,
						grant, null, null), path + "#auth=login-completed", "auth=login-completed"),
				new CallbackCase(new CallbackResult(CompleteLoginCallbackUseCase.Channel.WEB,
						target, CompleteLoginCallbackUseCase.Outcome.SIGNUP_POLICY_REQUIRED,
						null, "signup", now.plusSeconds(60)),
						path + "#auth=signup-policy-required", "auth=signup-policy-required"),
				callbackCase(target, path, CompleteLoginCallbackUseCase.Outcome.DELETION_PENDING,
						"deletion-pending"),
				callbackCase(target, path, CompleteLoginCallbackUseCase.Outcome.CANCELLED,
						"cancelled"),
				callbackCase(target, path, CompleteLoginCallbackUseCase.Outcome.RETRYABLE_ERROR,
						"retryable-error"),
				callbackCase(target, path, CompleteLoginCallbackUseCase.Outcome.TERMINAL_ERROR,
						"terminal-error"),
                new CallbackCase(new CallbackResult(CompleteLoginCallbackUseCase.Channel.WEB,
                    target, CompleteLoginCallbackUseCase.Outcome.TERMINAL_ERROR, null, null, null,
                    com.pinpop.auth.application.port.in.HttpOutcome.Result.EXCLUDED), path + "#auth=terminal-error", "auth=terminal-error"));
	}

	private static CallbackCase callbackCase(LoginReturnTarget target, String path,
			CompleteLoginCallbackUseCase.Outcome outcome, String wire) {
		return new CallbackCase(new CallbackResult(CompleteLoginCallbackUseCase.Channel.WEB,
				target, outcome, null, null, null), path + "#auth=" + wire,
				"auth=" + wire);
	}

	private static MockHttpServletRequest callbackRequest(String state, String code) {
		MockHttpServletRequest request = new MockHttpServletRequest(
				"GET", "/api/v1/auth/kakao/callback");
		request.setParameter("state", state);
		request.setParameter("code", code);
		return request;
	}

	private static AuthLoginController controller(CompleteLoginCallbackUseCase callbacks,
			CredentialRoutePrecheckFilter precheck) {
		return new AuthLoginController(mock(StartLoginUseCase.class), callbacks,
				mock(AuthJsonRequestDecoder.class), mock(AuthRequestSecurity.class), precheck,
				mock(AuthCookieWriter.class), mock(AuthHandoffCookieProjector.class),
				new HttpSettings(true, "https://native.example/auth/kakao/native"));
	}

	private static CredentialRoutePrecheckFilter actualPrecheck() {
		AuthSecurityCookies cookies = new AuthSecurityCookies();
		AuthRuntimeSettings settings = new AuthRuntimeSettings(true, true, true, false,
				true, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "");
		return new CredentialRoutePrecheckFilter(settings, cookies,
				new AuthRequestSecurity(settings, cookies), new AuthProblemWriter());
	}

	private static void assertProviderHeaders(MockHttpServletResponse response) {
		assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
		assertThat(response.getHeader("Pragma")).isEqualTo("no-cache");
		assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
		assertThat(response.getHeader("Content-Security-Policy"))
				.isEqualTo("default-src 'none'");
	}

	private record CallbackCase(CallbackResult result, String expectedLocation,
			String expectedFragment) {
	}
}
