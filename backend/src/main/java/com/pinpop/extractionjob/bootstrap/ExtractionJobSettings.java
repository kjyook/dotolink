package com.pinpop.extractionjob.bootstrap;

record ExtractionJobSettings(boolean enabled, boolean accepting, boolean worker,
		boolean delivery, boolean push, boolean retentionAuthorized,
		String retentionProfile) {

	private static final String RETENTION_PROFILE = "private-extraction-result-24h-v1";

	ExtractionJobSettings {
		if (retentionProfile == null || !(retentionProfile.isEmpty()
				|| RETENTION_PROFILE.equals(retentionProfile))) {
			throw new IllegalArgumentException("extraction retention profile is unknown");
		}
		if (retentionAuthorized && !RETENTION_PROFILE.equals(retentionProfile)) {
			throw new IllegalArgumentException(
					"retention authorization requires the exact extraction profile");
		}
		if (accepting && (!enabled || !delivery || !retentionAuthorized)) {
			throw new IllegalArgumentException("extraction accepting requires enabled, delivery, and retention authorization");
		}
		if (worker && (!enabled || !delivery || !retentionAuthorized)) {
			throw new IllegalArgumentException("extraction worker requires enabled, delivery, and retention authorization");
		}
		if (delivery && !enabled) throw new IllegalArgumentException("extraction delivery requires enabled");
		if (push && !enabled) throw new IllegalArgumentException("extraction push requires enabled");
		if (!retentionAuthorized && (accepting || worker || push)) {
			throw new IllegalArgumentException("retention withdrawal requires accepting, worker, and push off");
		}
	}
}
