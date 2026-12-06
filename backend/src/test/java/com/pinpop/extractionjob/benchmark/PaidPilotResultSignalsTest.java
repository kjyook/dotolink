package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.placeresolution.application.port.in.*;

class PaidPilotResultSignalsTest {
    @Test void qualityProofUsesInventorySelectionIdRatherThanPublicLookupId() {
        UUID owner = UUID.randomUUID(), id = UUID.randomUUID();
        var candidate = mock(PlaceCandidateResolutionResponse.PlaceCandidate.class);
        when(candidate.candidateId()).thenReturn("kc-1-1");
        when(candidate.providerPlaceId()).thenReturn("1001");
        var lookup = mock(PlaceCandidateResolutionResponseV4.Lookup.class);
        when(lookup.candidates()).thenReturn(List.of(candidate));
        var place = mock(QualityPlaceSelection.Entry.class);
        when(place.placeContextId()).thenReturn("pc-1"); when(place.lookup()).thenReturn(lookup);
        var selection = mock(QualityPlaceSelection.class); when(selection.places()).thenReturn(List.of(place));
        var result = new ExtractionJobResultUseCase.QualityFound(id, 1, Instant.now().plusSeconds(60), selection,
                "private-quality-proof", Instant.now().plusSeconds(30));
        var delegate = mock(ExtractionJobResultUseCase.class); when(delegate.readV2(owner, id)).thenReturn(result);
        var proofs = mock(VerifyPlaceSaveProofUseCase.class);
        var expected = new VerifyPlaceSaveProofCommand("private-quality-proof", List.of("pc-1:kakao:1001"), owner);
        when(proofs.verify(expected)).thenReturn(mock(VerifiedPlaceSaveHandoff.class));
        var signals = new ArrayList<Map<String, ?>>();
        var bridge = new PaidPilotResultSignals(delegate, proofs,
                ignored -> new PaidPilotResultSignals.Identity(0, owner, ExtractionResultProfile.QUALITY_V2, true),
                (type, fields) -> signals.add(fields), (identity, job, verdict, proof, selected) -> {
                    assertThat(selected).isEqualTo("pc-1:kakao:1001"); assertThat(verdict).isEqualTo("valid");
                });
        assertThat(bridge.readV2(owner, id)).isSameAs(result);
        verify(proofs).verify(expected);
        assertThat(signals).containsExactly(Map.of("jobSeq", 0, "proof", "valid", "eligible", true));
    }

    @Test void proofVerificationUsesTheAuthenticatedOwnerAndDoesNotChangeTheReturnedResult() {
        UUID owner = UUID.randomUUID(), id = UUID.randomUUID();
        var candidate = mock(PreparedAsyncPlaceCandidateResolution.Candidate.class);
        when(candidate.candidateId()).thenReturn("candidate-fixture");
        var place = mock(PreparedAsyncPlaceCandidateResolution.Place.class); when(place.candidates()).thenReturn(List.of(candidate));
        var selection = mock(PreparedAsyncPlaceCandidateResolution.Selection.class); when(selection.places()).thenReturn(List.of(place));
        var result = new ExtractionJobResultUseCase.Found(id, 1, Instant.now().plusSeconds(60), selection,
                "private-proof-fixture", Instant.now().plusSeconds(30));
        var delegate = mock(ExtractionJobResultUseCase.class); when(delegate.read(owner, id)).thenReturn(result);
        var proofs = mock(VerifyPlaceSaveProofUseCase.class);
        var expected = new VerifyPlaceSaveProofCommand("private-proof-fixture", List.of("candidate-fixture"), owner);
        when(proofs.verify(expected)).thenReturn(mock(VerifiedPlaceSaveHandoff.class));
        var signals = new ArrayList<Map<String, ?>>();
        var order = new ArrayList<String>();
        var bridge = new PaidPilotResultSignals(delegate, proofs,
                ignored -> new PaidPilotResultSignals.Identity(0, owner, ExtractionResultProfile.LEGACY_V1, true),
                (type, fields) -> { assertThat(type).isEqualTo("JOB_END"); signals.add(fields); order.add("ipc"); },
                (identity, job, verdict, proof, selected) -> {
                    assertThat(identity.owner()).isEqualTo(owner); assertThat(job).isEqualTo(id);
                    assertThat(verdict).isEqualTo("valid"); assertThat(proof).isEqualTo("private-proof-fixture");
                    assertThat(selected).isEqualTo("candidate-fixture"); order.add("evidence");
                });
        assertThat(bridge.read(owner, id)).isSameAs(result);
        verify(proofs).verify(expected);
        assertThat(signals).containsExactly(Map.of("jobSeq", 0, "proof", "valid", "eligible", true));
        assertThat(signals.toString()).doesNotContain("private-proof-fixture", "candidate-fixture", owner.toString(), id.toString());
        assertThat(order).containsExactly("evidence", "ipc");
    }

    @Test void durableReadyWithoutAReadableProofIsFailureWhileEmptyResultsAreNotEligible() {
        UUID owner = UUID.randomUUID(), id = UUID.randomUUID();
        for (boolean ready : List.of(false, true)) {
            var delegate = mock(ExtractionJobResultUseCase.class);
            var rejected = new ExtractionJobResultUseCase.Rejected(ExtractionJobResultUseCase.Reason.RESULT_PROJECTION_INVALID);
            when(delegate.readV2(owner, id)).thenReturn(rejected);
            var proofs = mock(VerifyPlaceSaveProofUseCase.class);
            var signals = new ArrayList<Map<String, ?>>();
            var bridge = new PaidPilotResultSignals(delegate, proofs,
                    ignored -> new PaidPilotResultSignals.Identity(1, owner, ExtractionResultProfile.QUALITY_V2, ready),
                    (type, fields) -> signals.add(fields));
            assertThat(bridge.readV2(owner, id)).isSameAs(rejected);
            assertThat(signals).containsExactly(Map.of("jobSeq", 1, "proof", ready ? "proof-failed" : "not-eligible", "eligible", ready));
            verifyNoInteractions(proofs);
        }
    }

    @Test void differentOwnerCannotBorrowAnotherJobsResultSignal() {
        UUID owner = UUID.randomUUID(), id = UUID.randomUUID();
        var delegate = mock(ExtractionJobResultUseCase.class); var proofs = mock(VerifyPlaceSaveProofUseCase.class);
        var bridge = new PaidPilotResultSignals(delegate, proofs,
                ignored -> new PaidPilotResultSignals.Identity(0, owner, ExtractionResultProfile.LEGACY_V1, true),
                (type, fields) -> { throw new AssertionError("no signal permitted"); });
        assertThatThrownBy(() -> bridge.read(UUID.randomUUID(), id)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(delegate, proofs);
    }

    @Test void failedPrivatePublicationDoesNotEmitACompletedProofSignal() {
        UUID owner = UUID.randomUUID(), id = UUID.randomUUID();
        var delegate = mock(ExtractionJobResultUseCase.class);
        when(delegate.read(owner, id)).thenReturn(new ExtractionJobResultUseCase.Rejected(
                ExtractionJobResultUseCase.Reason.RESULT_PROJECTION_INVALID));
        var bridge = new PaidPilotResultSignals(delegate, mock(VerifyPlaceSaveProofUseCase.class),
                ignored -> new PaidPilotResultSignals.Identity(0, owner, ExtractionResultProfile.LEGACY_V1, true),
                (type, fields) -> { throw new AssertionError("no completed signal permitted"); },
                (identity, job, verdict, proof, candidate) -> { throw new java.io.IOException("fixture write failed"); });
        assertThatThrownBy(() -> bridge.read(owner, id)).isInstanceOf(java.io.UncheckedIOException.class)
                .hasMessageContaining("pilot proof signal unconfirmed");
    }
}
