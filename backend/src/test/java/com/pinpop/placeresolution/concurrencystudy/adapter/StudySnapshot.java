package com.pinpop.placeresolution.concurrencystudy.adapter;

import java.util.List;
import java.util.Map;

public record StudySnapshot(
		String subjectId,
		StudyRole role,
		List<StudyEvent> events,
		Map<String, Long> counters,
		boolean safetyPass,
		String firstSafetyFailure) {

	public StudySnapshot {
		if (subjectId == null || subjectId.isBlank() || subjectId.startsWith("alt-")
				|| role == null || events == null || counters == null
				|| safetyPass == (firstSafetyFailure != null)) {
			throw new IllegalArgumentException("invalid study snapshot");
		}
		events = List.copyOf(events);
		counters = Map.copyOf(counters);
	}
}
