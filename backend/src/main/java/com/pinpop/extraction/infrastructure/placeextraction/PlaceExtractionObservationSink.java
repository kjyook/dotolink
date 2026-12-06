package com.pinpop.extraction.infrastructure.placeextraction;

@FunctionalInterface
public interface PlaceExtractionObservationSink {

	void record(PlaceExtractionObservation observation);

	static PlaceExtractionObservationSink noOp() {
		return observation -> {
		};
	}
}
