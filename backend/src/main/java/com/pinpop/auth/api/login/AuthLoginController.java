package com.pinpop.auth.api.login;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector.CallbackOutcome;
import com.pinpop.auth.api.security.AuthHandoffCookieProjector.Channel;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthResponseSecurity;
import com.pinpop.auth.api.security.CredentialRoutePrecheckFilter;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.CallbackCommand;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.CallbackResult;
import com.pinpop.auth.application.port.in.login.LoginReturnTarget;
import com.pinpop.auth.application.port.in.login.StartLoginUseCase;
import com.pinpop.auth.application.port.in.login.StartLoginUseCase.StartLoginCommand;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Exact login-attempt and provider-callback HTTP boundary. */
@RestController
public final class AuthLoginController {

	private static final Set<String> WEB_ATTEMPT = Set.of("channel", "returnTarget");

	private static final Set<String> NATIVE_ATTEMPT =
			Set.of("channel", "returnTarget", "nativeTicketChallenge");

	private final StartLoginUseCase starts;

	private final CompleteLoginCallbackUseCase callbacks;

	private final AuthJsonRequestDecoder json;

	private final AuthRequestSecurity security;

	private final CredentialRoutePrecheckFilter precheck;

	private final AuthCookieWriter cookies;

	private final AuthHandoffCookieProjector handoffCookies;

	private final HttpSettings settings;

	public AuthLoginController(StartLoginUseCase starts,
			CompleteLoginCallbackUseCase callbacks, AuthJsonRequestDecoder json,
			AuthRequestSecurity security, CredentialRoutePrecheckFilter precheck,
			AuthCookieWriter cookies, AuthHandoffCookieProjector handoffCookies,
			HttpSettings settings) {
		this.starts = starts;
		this.callbacks = callbacks;
		this.json = json;
		this.security = security;
		this.precheck = precheck;
		this.cookies = cookies;
		this.handoffCookies = handoffCookies;
		this.settings = settings;
	}

	@PostMapping("/api/v1/auth/kakao/login-attempts")
	public ResponseEntity<LoginAttemptCreated> start(HttpServletRequest request,
			HttpServletResponse response) {
		requireNoQuery(request);
		JsonNode root = this.json.objectUnion(request,
				Map.of(WEB_ATTEMPT, 4_096, NATIVE_ATTEMPT, 4_096));
		String channel = this.json.text(root, "channel");
		LoginReturnTarget target = returnTarget(this.json.text(root, "returnTarget"));
		StartLoginUseCase.LoginAttemptCreated created;
		if ("web".equals(channel) && fields(root).equals(WEB_ATTEMPT)) {
			String csrf = this.security.requireWebMutation(request);
			created = this.starts.start(new StartLoginCommand(
					StartLoginUseCase.Channel.WEB, target, csrf, null));
			this.cookies.setLogin(response, created.webLoginBinding());
		}
		else if ("native".equals(channel) && fields(root).equals(NATIVE_ATTEMPT)) {
			this.security.rejectNativeAmbient(request);
			created = this.starts.start(new StartLoginCommand(
					StartLoginUseCase.Channel.NATIVE, target, null,
					this.json.text(root, "nativeTicketChallenge")));
			AuthResponseSecurity.noStore(response);
		}
		else {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		return ResponseEntity.status(HttpStatus.CREATED).body(
				new LoginAttemptCreated(created.authorizationUrl(), created.expiresAt()));
	}

	@GetMapping("/api/v1/auth/kakao/callback")
	public void callback(HttpServletRequest request, HttpServletResponse response)
			throws IOException {
		AuthResponseSecurity.providerBoundary(response);
		CallbackQuery query = callbackQuery(request);
		CompleteLoginCallbackUseCase.Channel channel = this.callbacks
				.channelForState(query.state());
		if (channel == CompleteLoginCallbackUseCase.Channel.NATIVE
				&& !this.settings.nativeEnabled()) {
			throw failure(Code.AUTH_CHANNEL_DISABLED);
		}
		String binding = this.precheck.callbackBindingBeforeClaim(request,
				channel == CompleteLoginCallbackUseCase.Channel.WEB
						? CredentialRoutePrecheckFilter.CallbackChannel.WEB
						: CredentialRoutePrecheckFilter.CallbackChannel.NATIVE);
		CallbackResult result = this.callbacks.complete(new CallbackCommand(query.state(),
				query.code(), query.error(), binding));
		String location = result.channel() == CompleteLoginCallbackUseCase.Channel.WEB
				? webLocation(result, response) : nativeLocation(result);
        request.setAttribute(com.pinpop.auth.application.port.in.HttpOutcome.class.getName(), result.httpOutcome());
		response.setStatus(HttpStatus.SEE_OTHER.value());
		response.setHeader(HttpHeaders.LOCATION, location);
	}

	private String webLocation(CallbackResult result, HttpServletResponse response) {
		if (result.outcome() == CompleteLoginCallbackUseCase.Outcome.SESSION) {
			this.cookies.projectCallbackSession(response, result.sessionGrant());
			return outcome(webPath(result.returnTarget()), "login-completed");
		}
		if (result.outcome() == CompleteLoginCallbackUseCase.Outcome.SIGNUP_POLICY_REQUIRED) {
			this.cookies.projectCallbackContinuation(response, result.ticket());
			return outcome(webPath(result.returnTarget()), "signup-policy-required");
		}
		CallbackOutcome projection = switch (result.outcome()) {
			case DELETION_PENDING -> CallbackOutcome.DELETION_PENDING;
			case CANCELLED -> CallbackOutcome.CANCELLED;
			case RETRYABLE_ERROR -> CallbackOutcome.RETRYABLE_ERROR;
			case TERMINAL_ERROR -> CallbackOutcome.TERMINAL_ERROR;
			default -> throw new IllegalStateException("invalid Web callback outcome");
		};
		this.handoffCookies.callback(response, Channel.WEB, projection);
		return outcome(webPath(result.returnTarget()), switch (result.outcome()) {
			case DELETION_PENDING -> "deletion-pending";
			case CANCELLED -> "cancelled";
			case RETRYABLE_ERROR -> "retryable-error";
			case TERMINAL_ERROR -> "terminal-error";
			default -> throw new IllegalStateException("invalid Web callback outcome");
		});
	}

	private String nativeLocation(CallbackResult result) {
		String base = this.settings.nativeCallbackUri() + "#";
		String target = rfc3986(wireValue(result.returnTarget()));
		return base + switch (result.outcome()) {
			case MEMBERSHIP_TICKET -> "ticket=" + rfc3986(result.ticket())
					+ "&return=" + target;
			case SIGNUP_POLICY_REQUIRED -> "outcome=signup-policy-required&signup_ticket="
					+ rfc3986(result.ticket()) + "&expires_at="
					+ rfc3986(canonicalInstant(result.ticketExpiresAt()))
					+ "&return=" + target;
			case DELETION_PENDING -> "outcome=deletion-pending&return=" + target;
			case CANCELLED -> "outcome=cancelled&return=" + target;
			case RETRYABLE_ERROR -> "outcome=retryable-error&return=" + target;
			case TERMINAL_ERROR -> "outcome=terminal-error&return=" + target;
			default -> throw new IllegalStateException("invalid Native callback outcome");
		};
	}

	private static CallbackQuery callbackQuery(HttpServletRequest request) {
		Map<String, String[]> values;
		try {
			values = request.getParameterMap();
		}
		catch (RuntimeException malformed) {
			throw failure(Code.AUTH_LOGIN_STATE_INVALID);
		}
		Set<String> expected = values.containsKey("code")
				? Set.of("state", "code") : Set.of("state", "error");
		if (values.containsKey("error_description")) {
			expected = expected.contains("code")
					? Set.of("state", "code", "error_description")
					: Set.of("state", "error", "error_description");
		}
		if (!values.keySet().equals(expected) || values.values().stream()
				.anyMatch(items -> items == null || items.length != 1)) {
			throw failure(Code.AUTH_LOGIN_STATE_INVALID);
		}
		String state = one(values, "state");
		String code = values.containsKey("code") ? one(values, "code") : null;
		String error = values.containsKey("error") ? one(values, "error") : null;
		String description = values.containsKey("error_description")
				? one(values, "error_description") : null;
		if (state.isEmpty() || (code == null) == (error == null)
				|| code != null && (code.isEmpty() || !vchar(code))
				|| error != null && !error.matches("^[a-z_]{1,64}$")
				|| description != null
						&& description.getBytes(StandardCharsets.UTF_8).length > 512) {
			throw failure(Code.AUTH_LOGIN_STATE_INVALID);
		}
		return new CallbackQuery(state, code, error);
	}

	private static String one(Map<String, String[]> values, String name) {
		String[] items = values.get(name);
		return items == null || items.length != 1 || items[0] == null ? "" : items[0];
	}

	private static boolean vchar(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length <= 2_048
				&& value.chars().allMatch(character -> character >= 0x21 && character <= 0x7e);
	}

	private static String outcome(String path, String value) {
		return path + "#auth=" + value;
	}

	private static LoginReturnTarget returnTarget(String value) {
		return switch (value) {
			case "map" -> LoginReturnTarget.MAP;
			case "archive" -> LoginReturnTarget.ARCHIVE;
			case "me" -> LoginReturnTarget.ME;
			default -> throw failure(Code.AUTH_REQUEST_INVALID);
		};
	}

	private static String wireValue(LoginReturnTarget target) {
		return switch (target) {
			case MAP -> "map";
			case ARCHIVE -> "archive";
			case ME -> "me";
		};
	}

	private static String webPath(LoginReturnTarget target) {
		return switch (target) {
			case MAP -> "/";
			case ARCHIVE -> "/archive";
			case ME -> "/me";
		};
	}

	private static String rfc3986(String value) {
		if (value == null) {
			throw new IllegalArgumentException("URI component is required");
		}
		StringBuilder encoded = new StringBuilder();
		for (byte item : value.getBytes(StandardCharsets.UTF_8)) {
			int unsigned = item & 0xff;
			if (unsigned >= 'A' && unsigned <= 'Z' || unsigned >= 'a' && unsigned <= 'z'
					|| unsigned >= '0' && unsigned <= '9' || unsigned == '-'
					|| unsigned == '.' || unsigned == '_' || unsigned == '~') {
				encoded.append((char) unsigned);
			}
			else {
				encoded.append('%');
				encoded.append(Character.toUpperCase(Character.forDigit(unsigned >>> 4, 16)));
				encoded.append(Character.toUpperCase(Character.forDigit(unsigned & 0x0f, 16)));
			}
		}
		return encoded.toString();
	}

	private static String canonicalInstant(Instant instant) {
		String value = instant.toString();
		if (!Instant.parse(value).equals(instant) || !value.endsWith("Z")) {
			throw new IllegalArgumentException("timestamp is not canonical UTC");
		}
		return value;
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

	public record LoginAttemptCreated(String authorizationUrl, Instant expiresAt) {
		@Override
		public String toString() {
			return "LoginAttemptCreated[authorizationUrl=redacted, expiresAt="
					+ this.expiresAt + "]";
		}
	}

	/** Bootstrap projection containing only HTTP response-routing values. */
	public record HttpSettings(boolean nativeEnabled, String nativeCallbackUri) {
		public HttpSettings {
			if (nativeCallbackUri == null || nativeEnabled == nativeCallbackUri.isEmpty()) {
				throw new IllegalArgumentException("login HTTP settings are inconsistent");
			}
		}
	}

	private record CallbackQuery(String state, String code, String error) {
		@Override
		public String toString() {
			return "CallbackQuery[redacted]";
		}
	}
}
