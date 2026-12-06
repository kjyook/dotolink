package com.pinpop.placeresolution.application.port.in;

/** Framework-independent inbound boundary for one transient place-candidate resolution. */
@FunctionalInterface
public interface ResolvePlaceCandidatesUseCase {

	ResolvePlaceCandidatesResult resolve(ResolvePlaceCandidatesCommand command);
}
