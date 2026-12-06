package com.pinpop.placeenrichment.application.port.out;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Page;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.AcquisitionBatch;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.BasicBatch;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.SearchAcquisition;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.SearchSource;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;

/** Provider-neutral boundary; no SDK, HTTP client, runtime bean or credential here. */
public interface MapFirstSourcePort {
	BasicBatch map(String kakaoPlaceId, MapFirstEnrichmentPort.CallControl control);
	SearchAcquisition search(TargetProfile target, Set<Field> missing, MapFirstEnrichmentPort.CallControl control);
	AcquisitionBatch acquire(TargetProfile target, List<SearchSource> selected, MapFirstEnrichmentPort.CallControl control);
	/** Opt-in media from the same call; legacy providers remain text-only. */
	default BasicBatch mapWithImages(String kakaoPlaceId, MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		return map(kakaoPlaceId, control);
	}
	default SearchAcquisition searchWithImages(TargetProfile target, Set<Field> missing,
			MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		return search(target, missing, control);
	}
	default AcquisitionBatch acquireWithImages(TargetProfile target, List<SearchSource> selected,
			MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		return acquire(target, selected, control);
	}
}
