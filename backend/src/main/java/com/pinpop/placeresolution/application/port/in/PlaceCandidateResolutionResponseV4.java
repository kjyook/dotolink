package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import java.util.Objects;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.*;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.SourceDocument;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.Acquisition;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.Cleanup;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.ContextExtraction;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.SourcePresentation;

/** Successor wire. Nullable source identity and address policy never enter a legacy schema. */
public record PlaceCandidateResolutionResponseV4(String schemaVersion, String requestId, String processingPolicy,
        Input input, Access access, SourceDocument document, Acquisition acquisition, Cleanup cleanup,
        ContextExtraction contextExtraction, CollectionContext collectionContext, SourcePresentation sourcePresentation,
        List<Place> places, String saveProof, String status, String reasonCode,
        List<ResolutionWarningCode> warningCodes, boolean retryable, Recovery recovery) {
    public static final String SCHEMA = "instagram-place-candidate-resolution.v4";
    public static final String POLICY = "PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1";
    public PlaceCandidateResolutionResponseV4 {
        if (!SCHEMA.equals(schemaVersion) || !POLICY.equals(processingPolicy)) throw new IllegalArgumentException("quality version");
        Objects.requireNonNull(input); Objects.requireNonNull(access); Objects.requireNonNull(acquisition);
        Objects.requireNonNull(cleanup); Objects.requireNonNull(contextExtraction); Objects.requireNonNull(recovery);
        PlaceCandidateResolutionResponseV3.ResolutionStatus.valueOf(status);
        if (reasonCode != null && !"SOURCE_REGION_CONFLICT".equals(reasonCode))
            PlaceCandidateResolutionResponseV3.ResolutionReasonCode.valueOf(reasonCode);
        places = List.copyOf(places); warningCodes = List.copyOf(warningCodes);
        if (places.size() > 10) throw new IllegalArgumentException("quality entry limit");
        for (int i = 0; i < places.size(); i++) if (!places.get(i).placeContextId().equals("pc-" + (i+1)))
            throw new IllegalArgumentException("quality entry order");
        boolean hasCandidates = places.stream().anyMatch(p -> !p.lookup().candidates().isEmpty());
        if (saveProof != null && !hasCandidates) throw new IllegalArgumentException("proof without candidates");
        if (saveProof != null) PlaceResolutionContract.requireSaveProof(saveProof);
    }
    @Override public String toString() { return "QualityResolution[status=" + status + ", places=" + places.size() + "]"; }
    public record Recovery(String reason, String nextAction) {
        public static final Recovery NONE = new Recovery("NONE", "NONE");
        public Recovery {
            if (!("NONE".equals(reason) && "NONE".equals(nextAction)
                    || List.of("SOURCE_INCOMPLETE", "NO_CANDIDATE_FOUND").contains(reason) && "SEARCH".equals(nextAction)
                    || "NEEDS_USER_INPUT".equals(reason) && List.of("SEARCH", "SELECT").contains(nextAction)))
                throw new IllegalArgumentException("recovery tuple");
        }
    }
    private static boolean supportedRegionPolicy(String version) {
        return "korean-admin-region-v2".equals(version) || "korean-first-level-region-v1".equals(version);
    }
    public record Region(String source, String displayText, String canonicalFirstLevel, List<String> lowerLevelTokens,
            String canonicalProvenance, String policyVersion) {
        public Region { lowerLevelTokens = List.copyOf(lowerLevelTokens);
            if (!supportedRegionPolicy(policyVersion) || !List.of("COLLECTION", "PLACE", "COLLECTION_AND_PLACE", "ADDRESS", "ADDRESS_AND_PLACE").contains(source))
                throw new IllegalArgumentException("quality region"); }
    }
    public record Place(String placeContextId, NullableStringField placeName, NullableStringField branchHint,
            NullableStringField regionHint, NullableStringField addressHint, NullableStringField contextHint,
            Region effectiveRegion, RegionStatus regionStatus, Lookup lookup, String identityKind, Recovery recovery, PlaceSourceInformation sourceInformation) {
        public Place {
            if (!List.of("NAMED", "ADDRESS_ONLY").contains(identityKind) || ("NAMED".equals(identityKind) != placeName.present())
                    || !placeName.present() && !addressHint.present()) throw new IllegalArgumentException("quality identity");
            Objects.requireNonNull(lookup); Objects.requireNonNull(recovery);
            if (effectiveRegion != null && !effectiveRegion.policyVersion().equals(lookup.regionPolicyVersion()))
                throw new IllegalArgumentException("quality region policy mismatch");
            if ("NAMED".equals(identityKind) && "korean-first-level-region-v1".equals(lookup.regionPolicyVersion())
                    && effectiveRegion != null && (effectiveRegion.canonicalFirstLevel() == null || !effectiveRegion.lowerLevelTokens().isEmpty()))
                throw new IllegalArgumentException("named first-level region");
        }
        @Override public String toString() { return "QualityPlace[" + placeContextId + ", " + identityKind + "]"; }
    }
    /** Reuse legacy partition/order validation without importing its uniform-region-grade rule into the new policy. */
    private static List<PlaceCandidate> partitionValidationCandidates(List<PlaceCandidate> candidates) {
        return candidates.stream().map(c -> new PlaceCandidate(c.candidateId(), c.provider(), c.providerPlaceId(),
                c.placeName(), c.categoryName(), c.categoryGroupCode(), c.categoryGroupName(), c.phone(),
                c.addressName(), c.roadAddressName(), c.longitude(), c.latitude(), c.placeUrl(), c.providerRank(),
                CandidateRegionMatch.UNVERIFIED)).toList();
    }
    public record Lookup(PlaceLookupStatus status, String reasonCode, List<LookupWarningCode> warningCodes,
            boolean retryable, int observedCount, int retainedCount, int rejectedCount, String regionPolicyVersion,
            RejectionReasonCounts rejectionReasonCounts, boolean requiresSelection, List<PlaceCandidate> candidates) {
        public Lookup {
            warningCodes = List.copyOf(warningCodes); candidates = List.copyOf(candidates);
            if (!supportedRegionPolicy(regionPolicyVersion)) throw new IllegalArgumentException("quality lookup policy");
            // Reuse the inherited complete partition/status validator without extending its public enum.
            new PlaceLookupResult(status, reasonCode == null ? null : PlaceLookupReasonCode.valueOf(
                    "SOURCE_REGION_CONFLICT".equals(reasonCode) || "SOURCE_INCOMPLETE".equals(reasonCode) ? "QUERY_TOO_LONG" : reasonCode),
                    warningCodes, retryable, observedCount, retainedCount, rejectedCount,
                    PlaceResolutionContract.REGION_POLICY_VERSION, rejectionReasonCounts, requiresSelection,
                    "korean-first-level-region-v1".equals(regionPolicyVersion) ? partitionValidationCandidates(candidates) : candidates);
        }
    }
}
