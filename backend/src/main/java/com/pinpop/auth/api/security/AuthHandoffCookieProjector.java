package com.pinpop.auth.api.security;

import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;

import jakarta.servlet.http.HttpServletResponse;

/** Typed PP-127 seam for selected-handoff cleanup without ambient credential mutation. */
public final class AuthHandoffCookieProjector {

	private final AuthCookieWriter cookies;

	public AuthHandoffCookieProjector(AuthCookieWriter cookies) {
		this.cookies = cookies;
	}

	public void callback(HttpServletResponse response, Channel channel,
			CallbackOutcome outcome) {
		if (channel != Channel.WEB) {
			return;
		}
		this.cookies.clearLogin(response);
		if (outcome == CallbackOutcome.DELETION_PENDING) {
			this.cookies.clearSignup(response);
		}
	}

	public void continuationProblem(HttpServletResponse response, Channel channel, Code code,
			ContinuationDisposition disposition) {
		if (channel != Channel.WEB || disposition == ContinuationDisposition.PRESERVE
				|| preservesSignup(code)) {
			return;
		}
		if (switch (code) {
			case AUTH_SIGNUP_CONTINUATION_INVALID, AUTH_SIGNUP_CONTINUATION_EXPIRED,
					AUTH_SIGNUP_CONTINUATION_REPLAYED, AUTH_ACCOUNT_DISABLED,
					AUTH_ACCOUNT_DELETION_PENDING, AUTH_INTERNAL_RETRYABLE -> true;
			default -> false;
		}) {
			this.cookies.clearSignup(response);
		}
	}

	private static boolean preservesSignup(Code code) {
		return code == Code.AUTH_POLICY_VERSION_STALE || code == Code.AUTH_FORBIDDEN
				|| code == Code.AUTH_CSRF_INVALID;
	}

	public enum Channel {
		WEB,
		NATIVE
	}

	public enum CallbackOutcome {
		SIGNUP_POLICY_REQUIRED,
		DELETION_PENDING,
		CANCELLED,
		RETRYABLE_ERROR,
		TERMINAL_ERROR
	}

	/** Separates a pre-fence terminal retry code from a DB/transaction retry. */
	public enum ContinuationDisposition {
		CLEAR_SELECTED,
		PRESERVE
	}
}
