package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public sealed interface AsyncSourceContextProjectionResolution
		permits AsyncSourceContextProjectionResolution.Resolved,
		AsyncSourceContextProjectionResolution.Invalid,
		AsyncSourceContextProjectionResolution.TemporarilyUnavailable {

	record Resolved(UUID snapshotId, String title, List<String> tags,
			Map<String, String> captionPlaceNames, String canonicalOutputJson)
			implements AsyncSourceContextProjectionResolution {
		public Resolved {
			Objects.requireNonNull(snapshotId, "snapshotId");
			Objects.requireNonNull(title, "title");
			tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
			captionPlaceNames = Map.copyOf(Objects.requireNonNull(
					captionPlaceNames, "captionPlaceNames"));
			if (canonicalOutputJson == null || canonicalOutputJson.isEmpty()) {
				throw new IllegalArgumentException("canonicalOutputJson must be present");
			}
		}
	}

	record Invalid() implements AsyncSourceContextProjectionResolution { }

	record TemporarilyUnavailable() implements AsyncSourceContextProjectionResolution { }
}
