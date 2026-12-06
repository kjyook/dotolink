package com.pinpop.extraction.application.port.out;

/**
 * Overall CBT coverage. {@code FULL} is intentionally unrepresentable: this preview collects the
 * caption channel only, so coverage is {@link #PARTIAL} when a caption exists and
 * {@link #UNKNOWN} when it is omitted.
 */
public enum CoverageOverall {
	PARTIAL,
	UNKNOWN
}
