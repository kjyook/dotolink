package com.pinpop.auth.application.port.in.session;

/** Sanitized, closed application failure. HTTP owns the status/problem projection. */
public final class AuthSessionException extends RuntimeException {

	private final Code code;
	private final boolean userQuota;

	public AuthSessionException(Code code) {
        this(code, false);
    }

    public AuthSessionException(Code code, boolean userQuota) {
        super(code.name());
        this.code = code;
        this.userQuota = code == Code.AUTH_RATE_LIMITED && userQuota;
	}

	public boolean userQuota() { return userQuota; }

	public Code code() {
		return this.code;
	}

	public enum Code {
		AUTH_LOGIN_CANCELLED,
		AUTH_LOGIN_STATE_INVALID,
		AUTH_LOGIN_BINDING_INVALID,
		AUTH_SIGNUP_POLICY_REQUIRED,
		AUTH_ACCOUNT_DELETION_PENDING,
		AUTH_SIGNUP_CONTINUATION_INVALID,
		AUTH_SIGNUP_CONTINUATION_EXPIRED,
		AUTH_SIGNUP_CONTINUATION_REPLAYED,
		AUTH_DISABLED,
		AUTH_CHANNEL_DISABLED,
		AUTH_PROVIDER_UNAVAILABLE,
        AUTH_APPLE_CREDENTIAL_INVALID,
        AUTH_KAKAO_CREDENTIAL_INVALID,
		AUTH_TICKET_INVALID,
		AUTH_TICKET_EXPIRED,
		AUTH_TICKET_REPLAYED,
		AUTH_ACCESS_MISSING,
		AUTH_ACCESS_INVALID,
		AUTH_ACCESS_EXPIRED,
		AUTH_REFRESH_MISSING,
		AUTH_REFRESH_INVALID,
		AUTH_REFRESH_EXPIRED,
		AUTH_REFRESH_IN_PROGRESS,
		AUTH_REFRESH_AMBIGUOUS_EXPIRED,
		AUTH_REFRESH_REUSED,
		AUTH_SESSION_REVOKED,
		AUTH_SESSION_CONFIRMATION_REQUIRED,
		AUTH_ACCOUNT_DISABLED,
		AUTH_CREDENTIAL_MALFORMED,
		AUTH_CREDENTIAL_CONFLICT,
		AUTH_POLICY_ACCEPTANCE_REQUIRED,
		AUTH_POLICY_VERSION_STALE,
		AUTH_CSRF_INVALID,
		AUTH_FORBIDDEN,
		AUTH_REQUEST_INVALID,
		AUTH_REQUEST_TOO_LARGE,
		AUTH_UNSUPPORTED_MEDIA_TYPE,
		AUTH_RATE_LIMITED,
		AUTH_INTERNAL_RETRYABLE
	}
}
