package com.pinpop.savedplacecard.application.port.out;

import java.util.Objects;

/** Sanitized persistence decision owned by the outbound persistence boundary. */
public final class SavedPlaceCardPersistenceFailure extends RuntimeException {

	private final Kind kind;

	public SavedPlaceCardPersistenceFailure(Kind kind) {
		super("saved-place persistence failed");
		this.kind = Objects.requireNonNull(kind, "kind");
	}

	public Kind kind() {
		return this.kind;
	}

	@Override
	public String toString() {
		return "SavedPlaceCardPersistenceFailure[kind=" + this.kind + "]";
	}

	public enum Kind {
		IDEMPOTENCY_CONFLICT,
        DRAFT_CONFLICT,
        SOURCE_INFORMATION_STALE,
		OWNER_MISSING,
		REVISION_LIMIT,
		INVARIANT
	}
}
