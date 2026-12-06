package com.pinpop.savedplacecard.bootstrap.query.mappreviewv2;

import com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewAvailability;
import com.pinpop.savedplacecard.bootstrap.database.mappreviewv2.SavedPlaceMapPreviewReadiness;

/** Query-before-readiness fence shared with the HTTP shell. */
final class SavedPlaceMapPreviewRuntimeState
		implements SavedPlaceMapPreviewAvailability {

	private final SavedPlaceMapPreviewReadiness readiness;
	private volatile boolean graphActive;

	SavedPlaceMapPreviewRuntimeState(SavedPlaceMapPreviewReadiness readiness) {
		this.readiness = readiness;
	}

	void activate() {
		this.graphActive = true;
	}

	@Override
	public boolean available() {
		return this.graphActive && this.readiness.isReady();
	}
}
