package com.pinpop.placeresolution.application.port.in;

import java.util.Optional;
import java.util.UUID;

public interface ResolveNaverPlaceCandidatesUseCase {
    Optional<Result> preflightUnavailable(UUID owner,ResolvePlaceCandidatesCommand command);
    Result resolveNaver(UUID owner,ResolvePlaceCandidatesCommand command);
    sealed interface Result permits Resolved,Rejected,Unavailable { }
    record Resolved(NaverPlaceCandidateResolutionResponse response)implements Result { }
    record Unavailable(boolean retryable)implements Result { }
    record Rejected(ResolvePlaceCandidatesResult.InputFailure failure)implements Result { }
}
