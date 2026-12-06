package com.pinpop.placeresolution.application.port.in;

/**
 * Public Worker boundary for one provider-backed async resolution.
 *
 * <p>The returned value deliberately contains no save proof. Callers persist the bounded
 * selection projection and immutable proof material, then issue a fresh owner-bound proof only
 * from an authenticated result read.
 */
@FunctionalInterface
public interface PrepareAsyncPlaceCandidatesUseCase {

	PreparedAsyncPlaceCandidateResolution prepare(ResolvePlaceCandidatesCommand command);
}
