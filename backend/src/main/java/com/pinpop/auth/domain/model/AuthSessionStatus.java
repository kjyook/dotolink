package com.pinpop.auth.domain.model;

/** Exact persisted session-family lifecycle. */
public enum AuthSessionStatus {
	PENDING_CONFIRMATION,
	ACTIVE,
	REVOKED
}
