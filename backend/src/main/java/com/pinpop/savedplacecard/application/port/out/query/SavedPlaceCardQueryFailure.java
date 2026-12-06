package com.pinpop.savedplacecard.application.port.out.query;

import java.util.Objects;

public final class SavedPlaceCardQueryFailure extends RuntimeException {

	private final Kind kind;

	public SavedPlaceCardQueryFailure(Kind kind) {
		super("saved-place query failed");
		this.kind = Objects.requireNonNull(kind, "kind");
	}

	public SavedPlaceCardQueryFailure(Kind kind, Throwable cause) {
		super("saved-place query failed", cause);
		this.kind = Objects.requireNonNull(kind, "kind");
	}

	public Kind kind() {
		return this.kind;
	}

	public enum Kind {
		TEMPORARILY_UNAVAILABLE,
		INVARIANT
	}
}
