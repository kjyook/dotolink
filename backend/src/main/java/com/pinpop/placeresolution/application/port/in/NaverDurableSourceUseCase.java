package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Owns the quote-free Naver projection. The job feature stores only these bounded opaque bytes. */
public interface NaverDurableSourceUseCase {
    String CAPTION_SCHEMA = "naver-source-durable.v2";
    String PHOTO_SCHEMA = "naver-source-durable.v3";
    String CONFIRMATION_SCHEMA = "naver-source-durable.v4";

    Encoded encode(UUID epoch,PrepareNaverPlaceCandidatesUseCase.Prepared prepared);
    default Encoded encodeYoutube(PrepareNaverPlaceCandidatesUseCase.YoutubePrepared prepared) {
        throw new IllegalStateException("YouTube source encoding unavailable");
    }
    default NaverSelectionProofUseCase.Verified automaticYoutubeSelection(UUID owner, UUID job, long revision,
            String digest, Instant expiry, UUID epoch, byte[] payload, long deadlineNanos) {
        throw new IllegalStateException("YouTube automatic selection unavailable");
    }
    default Encoded encodeTikTok(UUID epoch, PrepareNaverPlaceCandidatesUseCase.TikTokPrepared prepared) {
        throw new IllegalStateException("TikTok source encoding unavailable");
    }
    default NaverSelectionProofUseCase.Verified automaticTikTokSelection(UUID owner, UUID job, long revision,
            String digest, Instant expiry, UUID epoch, byte[] payload, long deadlineNanos) {
        throw new IllegalStateException("TikTok automatic selection unavailable");
    }
    default boolean supportsCurrent(byte[] payload){return false;}
    Stored open(UUID owner,UUID epoch,byte[] payload,long deadlineNanos);
    Projected project(UUID owner,UUID job,long revision,String resultDigest,Instant expiresAt,UUID epoch,byte[] payload,long deadlineNanos);
    default TikTokDurableSelection openTikTok(UUID owner, UUID epoch, byte[] payload, long deadlineNanos) {
        throw new IllegalArgumentException("TikTok result unavailable");
    }
    default Projected projectTikTok(UUID owner, UUID job, long revision, String digest, Instant expiry, UUID epoch, byte[] payload, long deadlineNanos) {
        throw new IllegalArgumentException("TikTok result unavailable");
    }
    default YoutubeDurableSelection openYoutube(UUID owner, UUID epoch, byte[] payload, long deadlineNanos) {
        throw new IllegalArgumentException("YouTube result unavailable");
    }
    default Projected projectYoutube(UUID owner, UUID job, long revision, String digest, Instant expiry,
            UUID epoch, byte[] payload, long deadlineNanos) {
        throw new IllegalArgumentException("YouTube result unavailable");
    }
    default Projected projectLegacy(UUID owner,UUID job,long revision,String resultDigest,Instant expiresAt,UUID epoch,byte[] payload,long deadlineNanos){throw new IllegalArgumentException("legacy Naver result unavailable");}
    /** Server-only selection from an already authorized durable result; never issues a public proof. */
    default NaverSelectionProofUseCase.Verified automaticSelection(UUID owner, UUID job, long revision,
            String digest, Instant expiry, UUID epoch, byte[] payload, long deadlineNanos) {
        throw new IllegalStateException("automatic selection unavailable");
    }
    enum AutoSaveDecision { ELIGIBLE, PARTIAL_RESULT, NO_CANDIDATE, MULTIPLE_CANDIDATES, IDENTITY_REVIEW, RECOVERY_REQUIRED, RESULT_UNAVAILABLE }
    sealed interface Stored permits Durable, PhotoDurable, ConfirmationDurable {
        UUID dataEpoch();
        NaverPlaceSelection selection();
        VerifiedPlaceSaveHandoff.Source source();
        List<NaverSelectionProofUseCase.Observed> observations();
        List<NeutralPlaceAccessUseCase.Binding> rightsBindings();
        VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference();
        String schemaVersion();

        default List<Confirmation> confirmations() { return List.of(); }
        default List<String> captionBoundEntryIds() { return null; }
        default boolean isOcrEntry(String id) { return false; }
    }
    /** The v2 record shape is stable, including its canonical JSON field order. */
    record Durable(UUID dataEpoch,NaverPlaceSelection selection,VerifiedPlaceSaveHandoff.Source source,
            List<NaverSelectionProofUseCase.Observed> observations,List<NeutralPlaceAccessUseCase.Binding> rightsBindings,
            VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference,String schemaVersion) implements Stored {
        public Durable(UUID epoch,NaverPlaceSelection selection,VerifiedPlaceSaveHandoff.Source source,
                List<NaverSelectionProofUseCase.Observed> observations,List<NeutralPlaceAccessUseCase.Binding> rights,
                VerifiedPlaceSaveHandoff.SourceContextReference snapshot) {
            this(epoch,selection,source,observations,rights,snapshot,CAPTION_SCHEMA);
        }
        public Durable {
            if (!CAPTION_SCHEMA.equals(schemaVersion)) throw new IllegalArgumentException("unsupported Naver source version");
            observations = List.copyOf(observations);
            rightsBindings = List.copyOf(rightsBindings);
        }
        @Override public String toString(){return "DurableNaverSource[redacted]";}
    }

    record PhotoDurable(UUID dataEpoch, NaverPlaceSelection selection, VerifiedPlaceSaveHandoff.Source source,
            List<NaverSelectionProofUseCase.Observed> observations, List<NeutralPlaceAccessUseCase.Binding> rightsBindings,
            VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference, String schemaVersion,
            List<String> captionBoundEntryIds) implements Stored {
        public PhotoDurable {
            if (!PHOTO_SCHEMA.equals(schemaVersion)) throw new IllegalArgumentException("unsupported Naver photo source version");
            observations = List.copyOf(observations);
            rightsBindings = List.copyOf(rightsBindings);
            captionBoundEntryIds = List.copyOf(captionBoundEntryIds);
            var rows = selection.places().stream().map(NaverPlaceSelection.Entry::placeContextId).toList();
            if (captionBoundEntryIds.size() >= rows.size()
                    || !rows.subList(0, captionBoundEntryIds.size()).equals(captionBoundEntryIds)
                    || (snapshotReference == null) != captionBoundEntryIds.isEmpty()
                    || selection.places().subList(captionBoundEntryIds.size(), rows.size()).stream()
                        .anyMatch(row -> row.lookup().candidates().isEmpty()))
                throw new IllegalArgumentException("invalid caption-bound row inventory");
        }
        @Override public boolean isOcrEntry(String id) {
            return id != null && !captionBoundEntryIds.contains(id)
                    && selection.places().stream().anyMatch(row -> row.placeContextId().equals(id));
        }
        @Override public String toString(){return "DurableNaverPhotoSource[redacted]";}
    }

    /** Original rejection is retained privately; public UNVERIFIABLE never claims a match. */
    record Confirmation(String sourceEntryId, String candidateId, String observationDigest, int originalRank,
            int originalObservedCount, NaverPlaceCandidateResolutionResponse.RejectionReasonCounts originalRejections,
            NaverPlaceCandidate.Match originalRegionMatch, NaverPlaceCandidate.FloorUnitMatch originalFloorUnitMatch) {
        public Confirmation {
            if (sourceEntryId == null || !candidateId.equals(sourceEntryId + ":naver:confirmation:1")
                    || observationDigest == null || originalRank != 1 || originalObservedCount < 1 || originalObservedCount > 5
                    || originalRejections == null || originalRejections.total() != originalObservedCount
                    || originalRegionMatch == null || originalFloorUnitMatch == null)
                throw new IllegalArgumentException("invalid confirmation observation");
        }
        @Override public String toString() { return "NaverConfirmation[redacted]"; }
    }

    record ConfirmationDurable(UUID dataEpoch, NaverPlaceSelection selection, VerifiedPlaceSaveHandoff.Source source,
            List<NaverSelectionProofUseCase.Observed> observations, List<NeutralPlaceAccessUseCase.Binding> rightsBindings,
            VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference, String schemaVersion,
            List<String> captionBoundEntryIds, List<Confirmation> confirmations) implements Stored {
        public ConfirmationDurable {
            if (!CONFIRMATION_SCHEMA.equals(schemaVersion) || snapshotReference == null)
                throw new IllegalArgumentException("invalid confirmation source version");
            observations = List.copyOf(observations);
            rightsBindings = List.copyOf(rightsBindings);
            confirmations = List.copyOf(confirmations);
            if (captionBoundEntryIds != null) {
                captionBoundEntryIds = List.copyOf(captionBoundEntryIds);
                // Reuse the unchanged v3 mixed Caption/OCR inventory validation.
                new PhotoDurable(dataEpoch,selection,source,observations,rightsBindings,snapshotReference,
                        PHOTO_SCHEMA,captionBoundEntryIds);
            }
            if (confirmations.isEmpty() || confirmations.size() > 10
                    || confirmations.stream().map(Confirmation::sourceEntryId).distinct().count() != confirmations.size())
                throw new IllegalArgumentException("invalid confirmation row inventory");
            for (var confirmation : confirmations) {
                var row = selection.places().stream().filter(p -> p.placeContextId().equals(confirmation.sourceEntryId()))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("missing confirmation row"));
                if (!"NAMED".equals(row.identityKind()) || row.lookup().candidates().size() != 1
                        || !"NEEDS_USER_INPUT".equals(row.recovery().reason()) || !"SELECT".equals(row.recovery().nextAction())
                        || captionBoundEntryIds != null && !captionBoundEntryIds.contains(row.placeContextId()))
                    throw new IllegalArgumentException("invalid confirmation row");
                var candidate = row.lookup().candidates().getFirst();
                var observed = observations.stream().filter(o -> o.candidateId().equals(confirmation.candidateId()))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("missing confirmation observation"));
                if (!confirmation.candidateId().equals(candidate.candidateId())
                        || !confirmation.sourceEntryId().equals(observed.sourceEntryId())
                        || !confirmation.observationDigest().equals(candidate.observationDigest())
                        || !confirmation.observationDigest().equals(observed.observation().observationDigest())
                        || candidate.regionMatch() != NaverPlaceCandidate.Match.UNVERIFIABLE
                        || observed.regionMatch() != NaverPlaceCandidate.Match.UNVERIFIABLE
                        || !candidate.floorUnitMatch().equals(confirmation.originalFloorUnitMatch())
                        || !observed.floorUnitMatch().equals(confirmation.originalFloorUnitMatch())
                        || row.lookup().observedCount() != confirmation.originalObservedCount()
                        || row.lookup().retainedCount() != 1
                        || row.lookup().rejectedCount() != confirmation.originalObservedCount() - 1)
                    throw new IllegalArgumentException("confirmation observation changed");
            }
            var marked = selection.places().stream().flatMap(row -> row.lookup().candidates().stream())
                    .filter(c -> c.candidateId().equals(c.sourceEntryId() + ":naver:confirmation:1"))
                    .map(NaverPlaceCandidate::candidateId).collect(java.util.stream.Collectors.toSet());
            if (!marked.equals(confirmations.stream().map(Confirmation::candidateId).collect(java.util.stream.Collectors.toSet())))
                throw new IllegalArgumentException("confirmation inventory changed");
        }
        @Override public boolean isOcrEntry(String id) {
            return captionBoundEntryIds != null && id != null && !captionBoundEntryIds.contains(id)
                    && selection.places().stream().anyMatch(row -> row.placeContextId().equals(id));
        }
        @Override public String toString() { return "DurableNaverConfirmationSource[redacted]"; }
    }

    record Encoded(String outcome,boolean retryable,byte[] payload,int candidateCount,boolean partial,
            List<NeutralPlaceAccessUseCase.Binding> rightsBindings,PlaceProviderDiagnostic failureDiagnostic,
            VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference,Instant observedAt,AutoSaveDecision autoSaveDecision,
            Encoded captionFallback) {
        public Encoded(String outcome,boolean retryable,byte[] payload,int count,boolean partial,
                List<NeutralPlaceAccessUseCase.Binding> rights,PlaceProviderDiagnostic diagnostic,
                VerifiedPlaceSaveHandoff.SourceContextReference snapshot,Instant observed,AutoSaveDecision decision) {
            this(outcome,retryable,payload,count,partial,rights,diagnostic,snapshot,observed,decision,null);
        }
        public Encoded(String outcome,boolean retryable,byte[] payload,int count,boolean partial,List<NeutralPlaceAccessUseCase.Binding> rights,PlaceProviderDiagnostic diagnostic,VerifiedPlaceSaveHandoff.SourceContextReference snapshot,Instant observed) {
            this(outcome,retryable,payload,count,partial,rights,diagnostic,snapshot,observed,AutoSaveDecision.RESULT_UNAVAILABLE);
        }
        public Encoded {
            java.util.Objects.requireNonNull(autoSaveDecision);
            payload=payload==null?null:payload.clone();
            rightsBindings=List.copyOf(rightsBindings);
            if (captionFallback != null && (payload == null || captionFallback.captionFallback() != null))
                throw new IllegalArgumentException("invalid OCR result fallback");
        }
        @Override public byte[] payload(){return payload==null?null:payload.clone();}
        @Override public String toString(){return "EncodedNaverSource[redacted]";}
    }
    record Projected(Map<String,Object> selection,String saveProof,Instant saveProofExpiresAt) {
        @Override public String toString(){return "ProjectedNaverSource[redacted]";}
    }
}
