package com.pinpop.placeresolution.application.port.in;

import java.util.UUID;
import java.util.Optional;
public interface ResolveQualityPlaceCandidatesUseCase {
    /** Returns a provider-free terminal when the quality profile is disabled or not ready. */
    Optional<Result> preflightUnavailable(UUID ownerId, ResolvePlaceCandidatesCommand command);
    Result resolveQuality(UUID ownerId, ResolvePlaceCandidatesCommand command);
    sealed interface Result permits Resolved, Rejected { }
    record Resolved(PlaceCandidateResolutionResponseV4 response) implements Result { }
    record Rejected(ResolvePlaceCandidatesResult.InputFailure failure) implements Result { }
}
