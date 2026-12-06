package com.pinpop.auth.domain.model;

/** Exact persisted login-attempt lifecycle. */
public enum AuthLoginAttemptStatus {
	PENDING,
	PROCESSING,
	CONSUMED,
	TERMINAL
}
