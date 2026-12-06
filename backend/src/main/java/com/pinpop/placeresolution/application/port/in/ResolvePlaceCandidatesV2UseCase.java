package com.pinpop.placeresolution.application.port.in;

/** Separate application boundary selected only by POST /api/v2/place-candidate-resolutions. */
@FunctionalInterface
public interface ResolvePlaceCandidatesV2UseCase {

	ResolvePlaceCandidatesV2Result resolveV2(ResolvePlaceCandidatesCommand command);
}
