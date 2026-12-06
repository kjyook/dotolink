package com.pinpop.placeenrichment.application.port.out;

import java.util.Objects;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy.Result;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.KakaoMapEvidence;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates;

/** Unregistered capability until the existing consumer is connected by W2. */
public interface MapFirstEnrichmentPort {
	Result enrich(Input input);
	/** Worker opt-in. This wrapper must never enter the text snapshot or queue envelope. */
	default WithImages enrichWithImages(Input input) {
		return new WithImages(enrich(input), MapFirstImageCandidates.empty());
	}
	record WithImages(Result result, MapFirstImageCandidates.Selection images) implements AutoCloseable {
		public WithImages { Objects.requireNonNull(result); Objects.requireNonNull(images); }
		@Override public void close() { images.close(); }
		@Override public String toString() { return "MapFirstWithImages[<redacted>]"; }
	}
	record Input(String kakaoPlaceId, TargetProfile target, CallControl control) {
		public Input {
			KakaoMapEvidence.placeUrl(kakaoPlaceId);
			Objects.requireNonNull(target); Objects.requireNonNull(control);
		}
		@Override public String toString() { return "MapFirstInput[<redacted>]"; }
	}
	@FunctionalInterface
	interface CallControl {
		/** Runtime adapter must fence cancellation, deadline, lease and provider capacity. */
		void check();
	}
}
