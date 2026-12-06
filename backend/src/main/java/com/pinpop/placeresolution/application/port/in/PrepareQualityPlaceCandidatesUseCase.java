package com.pinpop.placeresolution.application.port.in;
import java.util.List;
import java.util.UUID;
public interface PrepareQualityPlaceCandidatesUseCase {
    Prepared prepareQuality(UUID ownerId, ResolvePlaceCandidatesCommand command);
    record Prepared(ResolveQualityPlaceCandidatesUseCase.Result result,
            List<VerifiedPlaceSaveHandoff.SelectedCandidate> candidates, VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference) {
        public Prepared { candidates = List.copyOf(candidates); }
        @Override public String toString() { return "PreparedQuality[candidates=" + candidates.size() + "]"; }
    }
}
