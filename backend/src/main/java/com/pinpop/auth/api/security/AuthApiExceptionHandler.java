package com.pinpop.auth.api.security;

import java.io.IOException;

import com.pinpop.auth.application.port.in.session.AuthSessionException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Sanitizes application failures and applies only explicitly selected cookie cleanup. */
@RestControllerAdvice(basePackages = "com.pinpop.auth.api")
public final class AuthApiExceptionHandler {

	public static final String WEB_REFRESH_PROJECTION =
			"pinpop.auth.web-refresh-projection";

	public static final String WEB_AUTHENTICATED_PROJECTION =
			"pinpop.auth.web-authenticated-projection";

	private final AuthProblemWriter problems;

	private final AuthCookieWriter cookies;

	public AuthApiExceptionHandler(AuthProblemWriter problems, AuthCookieWriter cookies) {
		this.problems = problems;
		this.cookies = cookies;
	}

	@ExceptionHandler(AuthSessionException.class)
	public void handle(AuthSessionException failure, HttpServletRequest request,
			HttpServletResponse response) throws IOException {
		boolean terminalRefresh = Boolean.TRUE.equals(
				request.getAttribute(WEB_REFRESH_PROJECTION))
				&& terminalWebRefresh(failure.code());
		boolean terminalAuthenticatedWeb = Boolean.TRUE.equals(
				request.getAttribute(WEB_AUTHENTICATED_PROJECTION))
				&& failure.code() == AuthSessionException.Code.AUTH_ACCOUNT_DISABLED;
		if (terminalRefresh || terminalAuthenticatedWeb) {
			this.cookies.clearAll(response);
		}
		this.problems.write(request, response, failure);
	}

	@ExceptionHandler({ DataAccessException.class, TransactionException.class })
	public void handleDependencyFailure(RuntimeException failure,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
		this.problems.write(request, response, AuthSessionException.Code.AUTH_INTERNAL_RETRYABLE);
	}

	private static boolean terminalWebRefresh(AuthSessionException.Code code) {
		return switch (code) {
			case AUTH_REFRESH_MISSING, AUTH_REFRESH_INVALID, AUTH_REFRESH_EXPIRED,
					AUTH_REFRESH_AMBIGUOUS_EXPIRED, AUTH_REFRESH_REUSED,
					AUTH_SESSION_REVOKED, AUTH_ACCOUNT_DISABLED -> true;
			default -> false;
		};
	}
}
