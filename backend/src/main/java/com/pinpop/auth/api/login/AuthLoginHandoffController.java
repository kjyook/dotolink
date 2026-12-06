package com.pinpop.auth.api.login;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector.ContinuationDisposition;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthResponseSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.api.session.AuthSessionController.AuthenticatedAccount;
import com.pinpop.auth.api.session.AuthSessionController.NativeSessionTokens;
import com.pinpop.auth.application.port.in.login.ExchangeNativeTicketUseCase;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.CancelCommand;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.CompletionCommand;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.CompletionResult;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.CurrentState;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.PolicyAcceptance;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Exact signup-continuation and Native membership-ticket transport boundary. */
@RestController
public final class AuthLoginHandoffController {

	private static final Set<String> WEB_COMPLETE = Set.of("channel", "policyAcceptance");

	private static final Set<String> WEB_REPLAY = Set.of("channel", "mode");

	private static final Set<String> NATIVE_COMPLETE =
			Set.of("channel", "signupTicket", "verifier", "policyAcceptance");

	private static final Set<String> POLICY =
			Set.of("termsVersion", "privacyVersion", "accepted");

	private static final Set<String> WEB_CANCEL = Set.of("channel");

	private static final Set<String> NATIVE_CANCEL =
			Set.of("channel", "signupTicket", "verifier");

	private final SignupContinuationUseCase continuations;

	private final ExchangeNativeTicketUseCase tickets;

	private final AuthJsonRequestDecoder json;

	private final AuthRequestSecurity security;

	private final AuthCookieWriter cookies;

	private final AuthHandoffCookieProjector handoffCookies;

	public AuthLoginHandoffController(SignupContinuationUseCase continuations,
			ExchangeNativeTicketUseCase tickets, AuthJsonRequestDecoder json,
			AuthRequestSecurity security, AuthCookieWriter cookies,
			AuthHandoffCookieProjector handoffCookies) {
		this.continuations = continuations;
		this.tickets = tickets;
		this.json = json;
		this.security = security;
		this.cookies = cookies;
		this.handoffCookies = handoffCookies;
	}

	@GetMapping("/api/v1/auth/signup-continuations/current")
	public Object current(HttpServletRequest request, HttpServletResponse response)
			throws IOException {
		requireEmptyEnvelope(request);
		String credential = signupCookie(request);
		try {
			CurrentState state = this.continuations.current(credential);
			AuthResponseSecurity.noStore(response);
			if (state instanceof SignupContinuationUseCase.PendingPolicy pending) {
				return new PendingPolicyState("1", "signup-policy-required",
						new Policy(pending.termsVersion(), pending.privacyVersion(),
								"/legal/terms/" + pending.termsVersion(),
								"/legal/privacy/" + pending.privacyVersion()),
						pending.expiresAt());
			}
			SignupContinuationUseCase.CompletionReplayable replay =
					(SignupContinuationUseCase.CompletionReplayable) state;
			return new ReplayableState("1", "signup-completion-replayable",
					replay.replayExpiresAt());
		}
		catch (AuthSessionException failure) {
			project(failure, response, SignupContinuationUseCase.Channel.WEB);
			throw failure;
		}
	}

	@PostMapping("/api/v1/auth/signup-continuations/complete")
	public Object complete(HttpServletRequest request, HttpServletResponse response) {
		requireNoQuery(request);
		JsonNode root = this.json.objectUnion(request, Map.of(
				WEB_COMPLETE, 1_024,
				WEB_REPLAY, 64,
				NATIVE_COMPLETE, 2_048));
		String channel = this.json.text(root, "channel");
		SignupContinuationUseCase.Channel selected;
		CompletionCommand command;
		if ("web".equals(channel) && fields(root).equals(WEB_COMPLETE)) {
			selected = SignupContinuationUseCase.Channel.WEB;
			command = new CompletionCommand(selected, signupCookie(request), null,
					policy(this.json.object(root, "policyAcceptance", POLICY)), false);
		}
		else if ("web".equals(channel) && fields(root).equals(WEB_REPLAY)
				&& "replay".equals(this.json.text(root, "mode"))) {
			selected = SignupContinuationUseCase.Channel.WEB;
			command = new CompletionCommand(selected, signupCookie(request), null, null, true);
		}
		else if ("native".equals(channel) && fields(root).equals(NATIVE_COMPLETE)) {
			selected = SignupContinuationUseCase.Channel.NATIVE;
			this.security.rejectNativeAmbient(request);
			command = new CompletionCommand(selected,
					this.json.text(root, "signupTicket"), this.json.text(root, "verifier"),
					policy(this.json.object(root, "policyAcceptance", POLICY)), false);
		}
		else {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		try {
			CompletionResult result = this.continuations.complete(command);
			if (result.channel() == SignupContinuationUseCase.Channel.WEB) {
				this.cookies.replay(response, result.webProjection());
				return new AuthenticatedAccount("1", "authenticated", "kakao", false);
			}
			AuthResponseSecurity.noStore(response);
			return nativeTokens(result.nativeTokens());
		}
		catch (AuthSessionException failure) {
			project(failure, response, selected);
			throw failure;
		}
	}

	@PostMapping("/api/v1/auth/signup-continuations/cancel")
	public ResponseEntity<Void> cancel(HttpServletRequest request,
			HttpServletResponse response) {
		requireNoQuery(request);
		JsonNode root = this.json.objectUnion(request,
				Map.of(WEB_CANCEL, 32, NATIVE_CANCEL, 2_048));
		String channel = this.json.text(root, "channel");
		SignupContinuationUseCase.Channel selected;
		CancelCommand command;
		if ("web".equals(channel) && fields(root).equals(WEB_CANCEL)) {
			selected = SignupContinuationUseCase.Channel.WEB;
			command = new CancelCommand(selected, signupCookie(request), null);
		}
		else if ("native".equals(channel) && fields(root).equals(NATIVE_CANCEL)) {
			selected = SignupContinuationUseCase.Channel.NATIVE;
			this.security.rejectNativeAmbient(request);
			command = new CancelCommand(selected, this.json.text(root, "signupTicket"),
					this.json.text(root, "verifier"));
		}
		else {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		try {
			this.continuations.cancel(command);
			if (selected == SignupContinuationUseCase.Channel.WEB) {
				this.cookies.clearSignup(response);
			}
			else {
				AuthResponseSecurity.noStore(response);
			}
			return ResponseEntity.noContent().build();
		}
		catch (AuthSessionException failure) {
			project(failure, response, selected);
			throw failure;
		}
	}

	@PostMapping("/api/v1/auth/native-tickets/exchange")
	public NativeSessionTokens exchange(HttpServletRequest request,
			HttpServletResponse response) {
		requireNoQuery(request);
		this.security.rejectNativeAmbient(request);
		JsonNode root = this.json.object(request, 2_048, Set.of("ticket", "verifier"));
		SignupContinuationUseCase.NativeTokens tokens = this.tickets.exchange(
				this.json.text(root, "ticket"), this.json.text(root, "verifier"));
		AuthResponseSecurity.noStore(response);
		return nativeTokens(tokens);
	}

	private PolicyAcceptance policy(JsonNode value) {
		return new PolicyAcceptance(this.json.text(value, "termsVersion"),
				this.json.text(value, "privacyVersion"),
				this.json.literalTrue(value, "accepted"));
	}

	private String signupCookie(HttpServletRequest request) {
		return this.security.cookie(request, AuthSecurityCookies.SIGNUP)
				.orElseThrow(() -> failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID));
	}

	private void project(AuthSessionException failure, HttpServletResponse response,
			SignupContinuationUseCase.Channel channel) {
		this.handoffCookies.continuationProblem(response,
				channel == SignupContinuationUseCase.Channel.WEB
						? AuthHandoffCookieProjector.Channel.WEB
						: AuthHandoffCookieProjector.Channel.NATIVE,
				failure.code(), ContinuationDisposition.CLEAR_SELECTED);
	}

	private static NativeSessionTokens nativeTokens(
			SignupContinuationUseCase.NativeTokens tokens) {
		return new NativeSessionTokens("session-issued", tokens.accessToken(),
				tokens.accessExpiresAt().toString(), tokens.refreshToken(),
				tokens.refreshIdleExpiresAt().toString(),
				tokens.sessionAbsoluteExpiresAt().toString());
	}

	private static void requireEmptyEnvelope(HttpServletRequest request) throws IOException {
		requireNoQuery(request);
		if (request.getContentLengthLong() > 0 || request.getInputStream().read() != -1) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
	}

	private static void requireNoQuery(HttpServletRequest request) {
		if (request.getQueryString() != null) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
	}

	private static Set<String> fields(JsonNode root) {
		return Set.copyOf(root.propertyNames());
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	public record PendingPolicyState(String schemaVersion, String state, Policy policy,
			Instant expiresAt) {
	}

	public record Policy(String termsVersion, String privacyVersion, String termsPath,
			String privacyPath) {
	}

	public record ReplayableState(String schemaVersion, String state,
			Instant replayExpiresAt) {
	}
}
