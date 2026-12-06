package com.pinpop.placeresolution.application.port.in;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
public interface IssueQualityPlaceSaveProofUseCase {
    Issued issueQuality(UUID ownerId, UUID jobId, long revision, byte[] digest, Instant expiresAt,
            VerifiedPlaceSaveHandoff.Source source, List<VerifiedPlaceSaveHandoff.SelectedCandidate> candidates);
    record Issued(String saveProof, Instant expiresAt) { }
}
