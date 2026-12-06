package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.Objects;

/** Closed cache outcome; no SQL or cache-state detail crosses the application port. */
public sealed interface SourceContextCacheResult permits SourceContextCacheResult.Found,
		SourceContextCacheResult.NotFound, SourceContextCacheResult.Failed {

	record Found(SourceContextCacheRecord record, Origin origin)
			implements SourceContextCacheResult {

		public Found {
			Objects.requireNonNull(record, "record");
			Objects.requireNonNull(origin, "origin");
		}
	}

	record NotFound() implements SourceContextCacheResult {
	}

	record Failed(Reason reason) implements SourceContextCacheResult {

		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Origin {
		HIT,
		MISS_WON,
		MISS_LOST
	}

	enum Reason {
		TIMED_OUT,
		INTEGRITY_FAILURE,
		UNAVAILABLE
	}
}
