package com.pinpop.savedplacecard.application.port.out.query.libraryv2;

import java.util.Objects;

public final class SavedPlaceLibraryQueryFailure extends RuntimeException {

	private final Kind kind;

	public SavedPlaceLibraryQueryFailure(Kind kind) {
		this(kind, null);
	}

	public SavedPlaceLibraryQueryFailure(Kind kind, Throwable cause) {
		super("saved-place library query failed", cause);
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
