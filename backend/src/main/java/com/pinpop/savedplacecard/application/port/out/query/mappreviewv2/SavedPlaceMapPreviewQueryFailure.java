package com.pinpop.savedplacecard.application.port.out.query.mappreviewv2;

import java.util.Objects;

public final class SavedPlaceMapPreviewQueryFailure extends RuntimeException {

	private final Kind kind;

	public SavedPlaceMapPreviewQueryFailure(Kind kind, Throwable cause) {
		super("saved-place map-preview query failed", cause);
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
