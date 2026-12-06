package com.pinpop.auth.domain.model;

/** First terminal reason; a writer must never replace an already stored value. */
public enum AuthSessionClosedReason {
    APPLE_GRANT_INVALID,
	CURRENT_LOGOUT,
	ALL_SESSIONS_LOGOUT,
	REFRESH_REUSE,
	REFRESH_AMBIGUOUS_EXPIRED,
	IDLE_EXPIRED,
	ABSOLUTE_EXPIRED,
	NATIVE_CONFIRMATION_TIMEOUT
}
