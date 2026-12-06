package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Closed proof-reference resolution result. */
public sealed interface SourceContextReferenceResolution
		permits SourceContextReferenceResolution.Resolved,
		SourceContextReferenceResolution.Rejected {

	record Resolved(UUID snapshotId, Map<String, String> captionPlaceNames, Map<String, SourceEntry> entries)
			implements SourceContextReferenceResolution {

        public Resolved(UUID snapshotId, Map<String, String> names) { this(snapshotId, names, Map.of()); }
		public Resolved {
			Objects.requireNonNull(snapshotId, "snapshotId");
            entries = Map.copyOf(entries);
			captionPlaceNames = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(
                    Objects.requireNonNull(captionPlaceNames, "captionPlaceNames")));
            if (captionPlaceNames.containsKey(null)) throw new IllegalArgumentException("context ID required");
		}

		@Override
		public String toString() {
			return "Resolved[snapshotId=<redacted>, values=<redacted>]";
		}
	}

    record SourceEntry(String placeName, String branchHint, String addressHint) {
        @Override public String toString() { return "SourceEntry[redacted]"; }
    }
	record Rejected(Reason reason) implements SourceContextReferenceResolution {

		public Rejected {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
		NOT_FOUND,
		MISMATCH,
		TIMED_OUT,
		UNAVAILABLE
	}
}
