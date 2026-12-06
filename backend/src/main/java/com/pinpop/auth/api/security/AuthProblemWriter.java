package com.pinpop.auth.api.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;

import jakarta.servlet.http.HttpServletResponse;

/** Exact five-field auth problem projection with no exception text or credential data. */
public final class AuthProblemWriter {

	public void write(HttpServletResponse response, Code code) throws IOException {
        write(null, response, new com.pinpop.auth.application.port.in.session.AuthSessionException(code));
    }

    public void write(jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response, Code code) throws IOException {
        write(request, response, new com.pinpop.auth.application.port.in.session.AuthSessionException(code));
    }

    public void write(jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response,
            com.pinpop.auth.application.port.in.session.AuthSessionException failure) throws IOException {
        Code code = failure.code();
        int status = status(code);
        if (request != null) request.setAttribute(com.pinpop.auth.application.port.in.HttpOutcome.class.getName(),
            status >= 500 || code == Code.AUTH_RATE_LIMITED && !failure.userQuota()
                ? com.pinpop.auth.application.port.in.HttpOutcome.Result.BAD
                : com.pinpop.auth.application.port.in.HttpOutcome.Result.EXCLUDED);
		byte[] body = ("{\"type\":\"https://pinpop.example/problems/auth\","
				+ "\"title\":\"Authentication request failed\","
				+ "\"status\":" + status + ",\"code\":\"" + code.name()
				+ "\",\"retryable\":" + retryable(code) + "}")
				.getBytes(StandardCharsets.UTF_8);
		response.resetBuffer();
		response.setStatus(status);
		response.setContentType("application/problem+json");
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		AuthResponseSecurity.noStore(response);
		if (code == Code.AUTH_RATE_LIMITED) {
			response.setHeader("Retry-After", "60");
		}
		response.setContentLength(body.length);
		response.getOutputStream().write(body);
	}

	public static int status(Code code) {
		return switch (code) {
			case AUTH_LOGIN_CANCELLED, AUTH_LOGIN_STATE_INVALID,
					AUTH_LOGIN_BINDING_INVALID, AUTH_REQUEST_INVALID,
					AUTH_CREDENTIAL_MALFORMED, AUTH_KAKAO_CREDENTIAL_INVALID -> 400;
			case AUTH_REQUEST_TOO_LARGE -> 413;
			case AUTH_UNSUPPORTED_MEDIA_TYPE -> 415;
			case AUTH_ACCOUNT_DELETION_PENDING, AUTH_POLICY_VERSION_STALE,
					AUTH_SIGNUP_CONTINUATION_REPLAYED, AUTH_TICKET_REPLAYED,
					AUTH_REFRESH_IN_PROGRESS -> 409;
			case AUTH_SIGNUP_CONTINUATION_EXPIRED, AUTH_TICKET_EXPIRED -> 410;
			case AUTH_SESSION_CONFIRMATION_REQUIRED, AUTH_POLICY_ACCEPTANCE_REQUIRED,
					AUTH_FORBIDDEN, AUTH_CSRF_INVALID -> 403;
			case AUTH_RATE_LIMITED -> 429;
			case AUTH_DISABLED, AUTH_CHANNEL_DISABLED, AUTH_PROVIDER_UNAVAILABLE,
					AUTH_INTERNAL_RETRYABLE -> 503;
			case AUTH_SIGNUP_POLICY_REQUIRED -> throw new IllegalArgumentException(
					"signup-policy-required is a callback outcome, not a problem response");
			default -> 401;
		};
	}

	public static boolean retryable(Code code) {
		return switch (code) {
			case AUTH_ACCOUNT_DELETION_PENDING, AUTH_POLICY_VERSION_STALE, AUTH_DISABLED,
					AUTH_CHANNEL_DISABLED, AUTH_PROVIDER_UNAVAILABLE,
					AUTH_REFRESH_IN_PROGRESS, AUTH_ACCESS_MISSING, AUTH_ACCESS_EXPIRED,
					AUTH_ACCESS_INVALID, AUTH_SESSION_CONFIRMATION_REQUIRED,
					AUTH_CSRF_INVALID, AUTH_RATE_LIMITED, AUTH_INTERNAL_RETRYABLE -> true;
			default -> false;
		};
	}
}
