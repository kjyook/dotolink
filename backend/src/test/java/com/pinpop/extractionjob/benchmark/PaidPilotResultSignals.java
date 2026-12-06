package com.pinpop.extractionjob.benchmark;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.function.Function;

import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.placeresolution.application.port.in.*;

/** Observes the real authenticated result port and verifies proof without saving a place. */
final class PaidPilotResultSignals implements ExtractionJobResultUseCase {
    record Identity(int sequence, UUID owner, ExtractionResultProfile profile, boolean selectableReady) {
        @Override public String toString() { return "ResultIdentity[redacted]"; }
    }
    private final ExtractionJobResultUseCase delegate;
    private final VerifyPlaceSaveProofUseCase proofs;
    private final Function<UUID, Identity> directory;
    private final PaidPilotJobSignals.Sink sink;
    @FunctionalInterface interface Evidence {
        void write(Identity identity, UUID jobId, String verdict, String proof, String candidate) throws IOException;
    }
    private final Evidence evidence;

    PaidPilotResultSignals(ExtractionJobResultUseCase delegate, VerifyPlaceSaveProofUseCase proofs,
            Function<UUID, Identity> directory, PaidPilotJobSignals.Sink sink) {
        this(delegate, proofs, directory, sink, (identity, jobId, verdict, proof, candidate) -> { });
    }
    PaidPilotResultSignals(ExtractionJobResultUseCase delegate, VerifyPlaceSaveProofUseCase proofs,
            Function<UUID, Identity> directory, PaidPilotJobSignals.Sink sink, Evidence evidence) {
        this.delegate = delegate; this.proofs = proofs; this.directory = directory; this.sink = sink;
        this.evidence = evidence;
    }

    @Override public Result read(UUID owner, UUID id) { return read(owner, id, ExtractionResultProfile.LEGACY_V1); }
    @Override public Result readV2(UUID owner, UUID id) { return read(owner, id, ExtractionResultProfile.QUALITY_V2); }

    private Result read(UUID owner, UUID id, ExtractionResultProfile profile) {
        Identity identity = directory.apply(id);
        if (identity == null || !identity.owner().equals(owner) || identity.profile() != profile)
            throw new IllegalStateException("pilot result correlation failed");
        // The supervisor requests this HTTP read only after the independent
        // Worker afterCommit signal; it never substitutes an internal port call.
        Result result = profile == ExtractionResultProfile.QUALITY_V2 ? delegate.readV2(owner, id) : delegate.read(owner, id);
        String proof = null; List<String> candidates = List.of();
        if (result instanceof Found found) {
            proof = found.saveProof();
            candidates = found.selection().places().stream().flatMap(place -> place.candidates().stream())
                    .map(PreparedAsyncPlaceCandidateResolution.Candidate::candidateId).limit(1).toList();
        } else if (result instanceof QualityFound found) {
            proof = found.saveProof();
            candidates = found.selection().places().stream().flatMap(place -> place.lookup().candidates().stream()
                    .map(candidate -> place.placeContextId() + ":kakao:" + candidate.providerPlaceId())).limit(1).toList();
        }
        String outcome = "not-eligible";
        if (identity.selectableReady()) {
            outcome = "proof-failed";
            if (proof != null && !candidates.isEmpty()
                    && proofs.verify(new VerifyPlaceSaveProofCommand(proof, candidates, owner)) instanceof VerifiedPlaceSaveHandoff)
                outcome = "valid";
        }
        try {
            evidence.write(identity, id, outcome, proof, candidates.isEmpty() ? null : candidates.getFirst());
            sink.send("JOB_END", Map.of("jobSeq", identity.sequence(), "proof", outcome, "eligible", identity.selectableReady()));
        }
        catch (IOException failure) { throw new UncheckedIOException(new IOException("pilot proof signal unconfirmed")); }
        return result;
    }
    @Override public String toString() { return "PaidPilotResultSignals[redacted]"; }
}
