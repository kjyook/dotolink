package com.pinpop.placeresolution.application.service.proof;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.domain.NaverCategoryPolicy;
import com.pinpop.placeresolution.domain.region.NaverAddressEvidence;
import com.pinpop.placeresolution.domain.region.NaverBuildingAddress;
import com.pinpop.placeresolution.domain.region.NaverSourceCandidateMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

/** Durable source bytes contain accepted fields and observations, never the synchronous envelope or Caption. */
public final class NaverDurableSourceService implements NaverDurableSourceUseCase {
    private final NeutralPlaceAccessUseCase access;private final java.util.function.Supplier<NaverSelectionProofUseCase> proofs;private final Clock clock;
    public NaverDurableSourceService(NeutralPlaceAccessUseCase access,NaverSelectionProofUseCase proofs,Clock clock){this(access,()->proofs,clock);}
    private final java.util.function.Supplier<PlaceSaveProofKeyring> legacyKeys;
    private final PlaceSaveProofWireCodec legacyCodec;
    public NaverDurableSourceService(NeutralPlaceAccessUseCase access,java.util.function.Supplier<NaverSelectionProofUseCase> proofs,Clock clock){this(access,proofs,clock,()->PlaceSaveProofKeyring.parse(null,null),new java.security.SecureRandom());}
    public NaverDurableSourceService(NeutralPlaceAccessUseCase access,java.util.function.Supplier<NaverSelectionProofUseCase> proofs,Clock clock,java.util.function.Supplier<PlaceSaveProofKeyring> legacyKeys,java.security.SecureRandom random){this.access=access;this.proofs=proofs;this.clock=clock;this.legacyKeys=legacyKeys;this.legacyCodec=new PlaceSaveProofWireCodec(random);}
    @Override public Encoded encode(UUID epoch,PrepareNaverPlaceCandidatesUseCase.Prepared prepared) {
        if (prepared.ocrEntries().isEmpty()) return encodeProjection(epoch, prepared, null);
        var captionIds = prepared.projection().places().stream()
                .map(NaverPlaceCandidateResolutionResponse.Place::placeContextId).collect(java.util.stream.Collectors.toSet());
        var captionOnly = new PrepareNaverPlaceCandidatesUseCase.Prepared(prepared.result(),
                prepared.observations().stream().filter(observed -> captionIds.contains(observed.sourceEntryId())).toList(),
                prepared.snapshotReference(), prepared.captionRights(), prepared.projection());
        Encoded fallback = encodeProjection(epoch, captionOnly, null);
        try {
            return encodeProjection(epoch, prepared, fallback);
        } catch (RecoveryJson.TooLarge tooLarge) {
            return fallback;
        }
    }

    @Override public Encoded encodeTikTok(UUID epoch, PrepareNaverPlaceCandidatesUseCase.TikTokPrepared tiktok) {
        var prepared = tiktok.prepared();
        var response = prepared.projection();
        if (response == null) return terminal("INFRASTRUCTURE_UNAVAILABLE", true, null);
        if (tiktok.source() == null) {
            return terminal(response.reasonCode(), response.retryable(), null);
        }
        if (prepared.ocrEntries().isEmpty()) return encodeTikTokProjection(epoch, tiktok, null);
        var captionIds = response.places().stream().map(place -> place.placeContextId()).collect(java.util.stream.Collectors.toSet());
        var caption = new PrepareNaverPlaceCandidatesUseCase.Prepared(prepared.result(),
                prepared.observations().stream().filter(o -> captionIds.contains(o.sourceEntryId())).toList(),
                null, prepared.captionRights(), response);
        var fallback = encodeTikTokProjection(epoch, new PrepareNaverPlaceCandidatesUseCase.TikTokPrepared(caption, tiktok.source()), null);
        try { return encodeTikTokProjection(epoch, tiktok, fallback); }
        catch (RecoveryJson.TooLarge tooLarge) { return fallback; }
    }

    private Encoded encodeTikTokProjection(UUID epoch, PrepareNaverPlaceCandidatesUseCase.TikTokPrepared tiktok,
            Encoded fallback) {
        var prepared = tiktok.prepared();
        var response = prepared.projection();
        var rows = new ArrayList<>(response.places().stream().map(place -> new NaverPlaceSelection.Entry(place.placeContextId(),
                field(place.placeName()), field(place.branchHint()), field(place.regionHint()), field(place.addressHint()),
                field(place.contextHint()), place.effectiveRegion(), place.regionStatus(), place.lookup(),
                place.identityKind(), place.recovery(), null)).toList());
        var ocrIds = prepared.ocrEntries().stream().map(NaverPlaceSelection.Entry::placeContextId).toList();
        boolean hasOcr = !ocrIds.isEmpty();
        rows.addAll(prepared.ocrEntries());
        var recovery = hasOcr ? new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT") : response.recovery();
        var value = new TikTokDurableSelection(hasOcr ? TikTokDurableSelection.OCR_SCHEMA_VERSION : TikTokDurableSelection.SCHEMA_VERSION,
                epoch, tiktok.source(), rows, recovery, response.lookupDiagnostic(), prepared.observations(), prepared.rightsBindings(), ocrIds);
        int count = prepared.observations().size();
        boolean providerFailure = response.lookupDiagnostic() != null && count == 0;
        boolean deadline = "REQUEST_DEADLINE_EXCEEDED".equals(response.reasonCode());
        String outcome = count > 0 ? "READY" : deadline ? "PROCESSING_DEADLINE_EXCEEDED"
                : providerFailure ? "PLACE_PROVIDER_UNAVAILABLE" : "NO_CANDIDATE";
        var decision = hasOcr ? AutoSaveDecision.IDENTITY_REVIEW
                : "SOURCE_INCOMPLETE".equals(response.status()) ? AutoSaveDecision.PARTIAL_RESULT : automaticDecision(response);
        if (decision == AutoSaveDecision.ELIGIBLE && isSingleAddress(rows)
                && !verifiedStoredAddress(rows, value.recovery(), value.lookupDiagnostic(), value.observations(), value.rightsBindings()))
            decision = AutoSaveDecision.IDENTITY_REVIEW;
        return new Encoded(outcome, response.retryable(), tiktokBytes(value), count,
                rows.stream().anyMatch(row -> row.lookup().candidates().isEmpty()), prepared.rightsBindings(),
                providerFailure && !deadline ? response.lookupDiagnostic() : null, null, tiktok.source().observedAt(), decision, fallback);
    }

    private Encoded encodeProjection(UUID epoch, PrepareNaverPlaceCandidatesUseCase.Prepared prepared, Encoded fallback) {
        if(prepared.projection()==null)return terminal("RESULT_INVALID",false,null);
        for(var observed:prepared.observations())NaverPlaceObservation.requireCoverage(observed.observation().content(),observed.rightsBindings());
        var response=prepared.projection();boolean providerFailure=List.of("FAILED","TIMED_OUT","RATE_LIMITED").contains(response.status());
        boolean actualProviderCause=providerFailure&&List.of("PLACE_PROVIDER_TIMEOUT","PLACE_PROVIDER_RATE_LIMITED","PLACE_PROVIDER_FAILED").contains(Objects.toString(response.reasonCode(),""));
        if(response.source()==null||!List.of("SUCCEEDED","PARTIAL","NO_CANDIDATE").contains(response.contextStatus())||response.places().isEmpty()&&!List.of("NO_CANDIDATE","SOURCE_INCOMPLETE","PARTIAL","READY").contains(response.status()))
            return terminal(List.of("SOURCE_UNAVAILABLE","PROCESSING_OUTCOME_UNKNOWN","PROCESSING_DEADLINE_EXCEEDED","INFRASTRUCTURE_UNAVAILABLE").contains(Objects.toString(response.reasonCode(),""))?response.reasonCode():"EXTRACTION_UNAVAILABLE",response.retryable(),null);
        var source=response.source();
        var presentation=response.sourcePresentation();
        var publicSource=boundedSource(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",source.normalizedUrl(),source.resolvedContentType(),source.previewObservation()==null?null:source.previewObservation().url(),presentation==null||presentation.title()==null?"공유한 장소":presentation.title(),presentation==null?List.of():presentation.tags().stream().map(t->t.text()).toList()));
        var rows = new ArrayList<>(response.places().stream().map(p -> new NaverPlaceSelection.Entry(p.placeContextId(),
                field(p.placeName()), field(p.branchHint()), field(p.regionHint()), field(p.addressHint()), field(p.contextHint()),
                p.effectiveRegion(), p.regionStatus(), p.lookup(), p.identityKind(), p.recovery(), p.sourceInformation())).toList());
        boolean hasOcr = !prepared.ocrEntries().isEmpty();
        var captionBound = hasOcr ? rows.stream().map(NaverPlaceSelection.Entry::placeContextId).toList() : null;
        rows.addAll(prepared.ocrEntries());
        var recovery = hasOcr ? ocrRecovery(response.recovery(), rows) : response.recovery();
        var selection = new NaverPlaceSelection(publicSource, rows, recovery, response.lookupDiagnostic());
        var snapshot = hasOcr && captionBound.isEmpty() ? null : prepared.snapshotReference();
        Stored value = !response.confirmations().isEmpty() ? new ConfirmationDurable(epoch, selection, source, prepared.observations(),
                prepared.rightsBindings(), snapshot, CONFIRMATION_SCHEMA, captionBound, response.confirmations())
                : hasOcr ? new PhotoDurable(epoch, selection, source, prepared.observations(),
                prepared.rightsBindings(), snapshot, PHOTO_SCHEMA, captionBound)
                : new Durable(epoch, selection, source, prepared.observations(), prepared.rightsBindings(), snapshot);
        int count=selection.candidateCount();
        // A request deadline is not evidence of an upstream failure. Keep accepted
        // rows for recovery, but retain the existing processing-deadline cause.
        boolean requestDeadline="REQUEST_DEADLINE_EXCEEDED".equals(response.reasonCode());
        String outcome=count>0?"READY":requestDeadline?"PROCESSING_DEADLINE_EXCEEDED":actualProviderCause?"PLACE_PROVIDER_UNAVAILABLE":"NO_CANDIDATE";
        AutoSaveDecision decision = hasOcr ? AutoSaveDecision.IDENTITY_REVIEW : automaticDecision(response);
        if (decision == AutoSaveDecision.ELIGIBLE && isSingleAddress(selection.places()) && !verifiedStoredAddress(value))
            decision = AutoSaveDecision.IDENTITY_REVIEW;
        return new Encoded(outcome,providerFailure&&response.retryable(),RecoveryJson.encode(value,262144),count,rows.stream().anyMatch(p->p.lookup().candidates().isEmpty()),prepared.rightsBindings(),
                count==0&&actualProviderCause?response.lookupDiagnostic():null,snapshot,prepared.observations().isEmpty()?clock.instant():prepared.observations().getFirst().observation().observedAt(),decision, fallback);
    }
    static AutoSaveDecision automaticDecision(PrepareNaverPlaceCandidatesUseCase.SourceProjection response) {
        if (response == null) return AutoSaveDecision.RESULT_UNAVAILABLE;
        if (!response.confirmations().isEmpty() || response.places().stream().flatMap(p -> p.lookup().candidates().stream())
                .anyMatch(c -> c.candidateId().equals(c.sourceEntryId() + ":naver:confirmation:1")))
            return AutoSaveDecision.IDENTITY_REVIEW;
        if (List.of("FAILED","TIMED_OUT","RATE_LIMITED").contains(response.status()))return AutoSaveDecision.RECOVERY_REQUIRED;
        boolean verifiedCoverage = response.verifiedNamedPlaceCoverage();
        boolean contextSucceeded = "SUCCEEDED".equals(response.contextStatus());
        if (response.incompletePlaceCoverage() || !verifiedCoverage && (!contextSucceeded && !"NO_CANDIDATE".equals(response.contextStatus())
                || List.of("PARTIAL", "SOURCE_INCOMPLETE").contains(response.status()))
                || response.warningCodes().stream().anyMatch(w -> blocksAutomaticSave(response, w)))
            return AutoSaveDecision.PARTIAL_RESULT;
        if (response.places().isEmpty() || response.places().stream().anyMatch(p -> p.lookup().candidates().isEmpty()))
            return AutoSaveDecision.NO_CANDIDATE;
        if (response.places().stream().anyMatch(p -> p.lookup().candidates().size() > 1)) return AutoSaveDecision.MULTIPLE_CANDIDATES;
        boolean verifiedAddress = !verifiedCoverage && verifiedAddressCandidate(response);
        boolean optionalAttributionOnly = "NEEDS_USER_INPUT".equals(response.recovery().reason())
                && "SELECT".equals(response.recovery().nextAction())
                && response.places().stream().anyMatch(row -> hasOptionalAttributionRecovery(response, row))
                && response.places().stream().allMatch(row -> canSaveDespiteRecovery(response, row));
        if (response.places().size() > 10 || !List.of("READY", "PARTIAL").contains(response.status())
                || !verifiedCoverage && (!"READY".equals(response.status()) || !contextSucceeded)
                || response.lookupDiagnostic() != null
                || !PlaceCandidateResolutionResponseV4.Recovery.NONE.equals(response.recovery()) && !optionalAttributionOnly && !verifiedAddress)
            return AutoSaveDecision.RECOVERY_REQUIRED;
        for (var row : response.places()) {
            var lookup = row.lookup();
            if (!verifiedAddress && (!"NAMED".equals(row.identityKind()) || !canSaveDespiteRecovery(response, row))
                    || lookup.status() != NaverPlaceLookup.Status.SINGLE_CANDIDATE || lookup.diagnostic() != null
                    || lookup.warningCodes().stream().anyMatch(warning -> !"CANDIDATE_LIMIT_REACHED".equals(warning))
                    || lookup.rejectionReasonCounts().candidateLimit() != 0
                    || row.regionStatus() == PlaceCandidateResolutionResponse.RegionStatus.RAW
                    || !verifiedCoverage && java.util.stream.Stream.of(row.placeName(),row.branchHint(),row.regionHint(),row.addressHint(),row.contextHint())
                        .anyMatch(f -> !f.warningCodes().isEmpty()))
                return AutoSaveDecision.IDENTITY_REVIEW;
            var candidate = lookup.candidates().getFirst();
            if (!safeMatch(candidate.regionMatch()) || !safeMatch(candidate.floorUnitMatch().floor())
                    || !safeMatch(candidate.floorUnitMatch().unit())
                    || candidate.identitySelection() == NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW)
                return AutoSaveDecision.IDENTITY_REVIEW;
        }
        return AutoSaveDecision.ELIGIBLE;
    }
    private static boolean verifiedAddressCandidate(PrepareNaverPlaceCandidatesUseCase.SourceProjection response) {
        if (response.verifiedAddressCandidateId() == null || response.places().size() != 1) return false;
        var row = response.places().getFirst();
        var lookup = row.lookup();
        if (!"ADDRESS_ONLY".equals(row.identityKind()) || !needsSelection(response.recovery())
                || !needsSelection(row.recovery()) || lookup.candidates().size() != 1) return false;
        var candidate = lookup.candidates().getFirst();
        return response.verifiedAddressCandidateId().equals(candidate.candidateId())
                && row.placeContextId().equals(candidate.sourceEntryId())
                && eligibleAddressCandidate(row.addressHint().value(), lookup, candidate);
    }

    private static boolean eligibleAddressCandidate(String address, NaverPlaceCandidateResolutionResponse.Lookup lookup,
            NaverPlaceCandidate candidate) {
        var rejected = lookup.rejectionReasonCounts();
        return lookup.status() == NaverPlaceLookup.Status.SINGLE_CANDIDATE && lookup.diagnostic() == null
                && lookup.warningCodes().isEmpty() && rejected.regionUnverifiable() == 0 && rejected.malformedDocument() == 0
                && rejected.duplicateIdentity() == 0 && rejected.candidateLimit() == 0
                && candidate.evidenceKind() == NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL
                && NaverCategoryPolicy.isSourceAddressAutoSaveCategory(candidate.providerCategoryRaw())
                && candidate.regionMatch() == NaverPlaceCandidate.Match.MATCHED
                && safeMatch(candidate.floorUnitMatch().floor()) && safeMatch(candidate.floorUnitMatch().unit())
                && candidate.identitySelection() != NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW
                && !conflictingLocalFloorOrUnit(candidate)
                && NaverBuildingAddress.addressOnly(address)
                && NaverAddressEvidence.exactAddressMatch(address, candidate.roadAddress(), candidate.lotAddress());
    }

    private static boolean conflictingLocalFloorOrUnit(NaverPlaceCandidate candidate) {
        var road = NaverBuildingAddress.parse(candidate.roadAddress());
        var lot = NaverBuildingAddress.parse(candidate.lotAddress());
        return road.isPresent() && lot.isPresent() && road.get().contradictsUnit(lot.get());
    }

    private static boolean needsSelection(PlaceCandidateResolutionResponseV4.Recovery recovery) {
        return "NEEDS_USER_INPUT".equals(recovery.reason()) && "SELECT".equals(recovery.nextAction());
    }

    private static boolean isSingleAddress(List<NaverPlaceSelection.Entry> places) {
        return places.size() == 1 && "ADDRESS_ONLY".equals(places.getFirst().identityKind());
    }

    private static boolean verifiedStoredAddress(Stored value) {
        var selection = value.selection();
        return CAPTION_SCHEMA.equals(value.schemaVersion()) && value.snapshotReference() != null
                && verifiedStoredAddress(selection.places(),selection.recovery(),selection.lookupDiagnostic(),
                        value.observations(),value.rightsBindings());
    }

    private static boolean verifiedStoredAddress(List<NaverPlaceSelection.Entry> places,
            PlaceCandidateResolutionResponseV4.Recovery recovery, PlaceProviderDiagnostic diagnostic,
            List<NaverSelectionProofUseCase.Observed> observations, List<NeutralPlaceAccessUseCase.Binding> rights) {
        if (!isSingleAddress(places) || !needsSelection(recovery)
                || diagnostic != null || observations.size() != 1
                || rights.stream().noneMatch(b -> b.source() == NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY))
            return false;
        var row = places.getFirst();
        var lookup = row.lookup();
        if (!needsSelection(row.recovery()) || lookup.candidates().size() != 1) return false;
        var candidate = lookup.candidates().getFirst();
        var observed = observations.getFirst();
        var observation = observed.observation().content();
        return candidate.candidateId().equals(observed.candidateId())
                && row.placeContextId().equals(observed.sourceEntryId())
                && eligibleAddressCandidate(row.addressHint().value(), lookup, candidate)
                && observation.evidenceKind() == NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL
                && candidate.name().equals(observation.name())
                && candidate.libraryCategory() == observation.libraryCategory()
                && Objects.equals(candidate.providerCategoryRaw(), observation.providerCategoryRaw())
                && Objects.equals(candidate.roadAddress(), observation.roadAddress())
                && Objects.equals(candidate.lotAddress(), observation.lotAddress())
                && candidate.regionMatch() == observed.regionMatch()
                && candidate.floorUnitMatch().equals(observed.floorUnitMatch())
                && candidate.identitySelection() == observed.identitySelection();
    }

    private static boolean canSaveDespiteRecovery(PrepareNaverPlaceCandidatesUseCase.SourceProjection response,
            NaverPlaceCandidateResolutionResponse.Place row) {
        return PlaceCandidateResolutionResponseV4.Recovery.NONE.equals(row.recovery())
                || hasOptionalAttributionRecovery(response, row);
    }
    private static boolean hasOptionalAttributionRecovery(PrepareNaverPlaceCandidatesUseCase.SourceProjection response,
            NaverPlaceCandidateResolutionResponse.Place row) {
        return "NEEDS_USER_INPUT".equals(row.recovery().reason()) && "SELECT".equals(row.recovery().nextAction())
                && response.optionalAttributionRows().contains(row.placeContextId());
    }
    private static boolean blocksAutomaticSave(PrepareNaverPlaceCandidatesUseCase.SourceProjection response,
            PlaceCandidateResolutionResponse.ResolutionWarningCode warning) {
        return switch (warning) {
            case SAVE_PROOF_UNAVAILABLE, CANDIDATE_LIMIT_REACHED -> false;
            // Source projection also uses this warning for candidates with no region constraint.
            case SOME_CANDIDATES_UNVERIFIED -> response.places().stream()
                    .flatMap(row -> row.lookup().candidates().stream())
                    .anyMatch(candidate -> !safeMatch(candidate.regionMatch()));
            default -> true;
        };
    }
    private static boolean safeMatch(NaverPlaceCandidate.Match match) {
        return match == NaverPlaceCandidate.Match.MATCHED || match == NaverPlaceCandidate.Match.NOT_CONSTRAINED;
    }
    @Override public NaverSelectionProofUseCase.Verified automaticSelection(UUID owner,UUID job,long revision,String digest,
            Instant expiry,UUID epoch,byte[] payload,long deadline) {
        var value = open(owner,epoch,payload,deadline);
        // This method is reached by the completion worker only on a fresh ELIGIBLE decision.
        // Recheck the authenticated result instead of deriving new authority from a displayed candidate.
        if (CONFIRMATION_SCHEMA.equals(value.schemaVersion()) || PHOTO_SCHEMA.equals(value.schemaVersion()) || value.selection().places().isEmpty() || value.selection().places().size() > 10
                || (!verifiedStoredAddress(value) && value.selection().places().stream().anyMatch(p -> !"NAMED".equals(p.identityKind())
                    || p.lookup().status() != NaverPlaceLookup.Status.SINGLE_CANDIDATE || p.lookup().candidates().size() != 1)))
            throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.IDENTITY_SELECTION_CHANGED);
        return automaticSelection(owner, job, revision, digest, expiry, epoch, value.source().normalizedUrl(),
                value.observations(), 7);
    }

    @Override public NaverSelectionProofUseCase.Verified automaticTikTokSelection(UUID owner, UUID job, long revision,
            String digest, Instant expiry, UUID epoch, byte[] payload, long deadline) {
        var value = openTikTok(owner, epoch, payload, deadline);
        if (!value.ocrEntryIds().isEmpty() || value.places().isEmpty() || "SEARCH".equals(value.recovery().nextAction())
                || (!verifiedStoredAddress(value.places(), value.recovery(), value.lookupDiagnostic(), value.observations(),
                    value.rightsBindings()) && value.places().stream().anyMatch(row -> !"NAMED".equals(row.identityKind())
                    || row.lookup().status() != NaverPlaceLookup.Status.SINGLE_CANDIDATE
                    || row.lookup().candidates().size() != 1)))
            throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.IDENTITY_SELECTION_CHANGED);
        return automaticSelection(owner, job, revision, digest, expiry, epoch, value.source().canonicalUrl(),
                value.observations(), 8);
    }

    private static NaverSelectionProofUseCase.Verified automaticSelection(UUID owner, UUID job, long revision,
            String digest, Instant expiry, UUID epoch, String sourceUrl,
            List<NaverSelectionProofUseCase.Observed> observations, int proofVersion) {
        var context = new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,revision);
        var selections = observations.stream().map(o -> {
            if (!safeMatch(o.regionMatch()) || !safeMatch(o.floorUnitMatch().floor()) || !safeMatch(o.floorUnitMatch().unit())
                    || o.identitySelection() == NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW)
                throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.IDENTITY_SELECTION_CHANGED);
            var selection = new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Selection(owner,epoch,
                new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.SelectionContext(com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContextKind.SOURCE_RESULT,job,revision),
                o.candidateId(),o.sourceEntryId(),com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.IdentitySelection.valueOf(o.identitySelection().name()),null,
                o.observation().observationDigest(),com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Match.valueOf(o.regionMatch().name()),
                com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Match.valueOf(o.floorUnitMatch().floor().name()),
                com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Match.valueOf(o.floorUnitMatch().unit().name()),o.identityOptionsSnapshotDigest(),
                o.rightsBindings().stream().map(b -> new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding(
                    com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.valueOf(b.source().name()),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline())).toList());
            // AUTO_SOURCE uses the original candidate digest in public V7 as well.
            String selectedDigest = com.pinpop.placeidentity.application.port.in.NeutralSelectionDigests.candidate(selection);
            return new NaverSelectionProofUseCase.Selected(o,null,selectedDigest,NaverSelectionProofUseCase.SourceAssociation.AUTO_SOURCE);
        }).toList();
        return new NaverSelectionProofUseCase.Verified(owner,epoch,context,sourceUrl,
                new NaverSelectionProofUseCase.SourceBinding(job,revision,digest,expiry),selections,
                NaverSourceSelectionClaimsV7.root(owner,epoch,context,selections),expiry,proofVersion);
    }
    @Override public boolean supportsCurrent(byte[] payload) {
        final Map<String,Object> root;
        try { root=RecoveryJson.parse(payload,262144).object(); }
        catch (RecoveryJson.TooLarge invalid) { throw new IllegalArgumentException("Naver durable size",invalid); }
        if (CONFIRMATION_SCHEMA.equals(root.get("schemaVersion"))
                && root.keySet().equals(Set.of("dataEpoch", "selection", "source", "observations", "rightsBindings",
                        "snapshotReference", "schemaVersion", "captionBoundEntryIds", "confirmations"))
                && root.get("confirmations") instanceof List<?>) return true;
        if (CAPTION_SCHEMA.equals(root.get("schemaVersion"))) return true;
        if (PHOTO_SCHEMA.equals(root.get("schemaVersion"))
                && root.keySet().equals(Set.of("dataEpoch", "selection", "source", "observations", "rightsBindings",
                        "snapshotReference", "schemaVersion", "captionBoundEntryIds"))
                && root.get("captionBoundEntryIds") instanceof List<?>) return true;
        // An exact pre-successor root is recognized only as an old result. Never
        // convert its observations or mint a current proof from those bytes.
        if (root.keySet().equals(Set.of("dataEpoch","selection","source","observations","rightsBindings","snapshotReference"))) return false;
        throw new IllegalArgumentException("Naver durable version");
    }
    @Override public Stored open(UUID owner,UUID epoch,byte[] payload,long deadline) {
        check(deadline);
        var root = RecoveryJson.parse(payload, 262144);
        Stored value = CONFIRMATION_SCHEMA.equals(root.object().get("schemaVersion"))
                ? RecoveryJson.convert(root, ConfirmationDurable.class)
                : PHOTO_SCHEMA.equals(root.object().get("schemaVersion"))
                ? RecoveryJson.convert(root, PhotoDurable.class) : RecoveryJson.convert(root, Durable.class);
        if(!Arrays.equals(payload,RecoveryJson.encode(value,262144))||!epoch.equals(value.dataEpoch())||value.observations().size()!=value.selection().candidateCount())throw new IllegalArgumentException("Naver durable projection invalid");
        var candidates=value.selection().places().stream().flatMap(p->p.lookup().candidates().stream()).toList();
        for(int i=0;i<candidates.size();i++) {
            var candidate=candidates.get(i);var observed=value.observations().get(i);
            NaverPlaceObservation.requireCoverage(observed.observation().content(),observed.rightsBindings());
            if(!candidate.dataEpoch().equals(epoch)||!candidate.candidateId().equals(observed.candidateId())||!Objects.equals(candidate.sourceEntryId(),observed.sourceEntryId())
                    ||!candidate.observationDigest().equals(observed.observation().observationDigest())
                    ||!observed.observation().content().digest().equals(observed.observation().observationDigest()))throw new IllegalArgumentException("Naver observation invalid");
        }
        access.require(owner,epoch,value.rightsBindings(),false);
        for(var observation:value.observations())access.require(owner,epoch,observation.rightsBindings(),false);
        check(deadline);return value;
    }
    @Override @SuppressWarnings("unchecked") public Projected project(UUID owner,UUID job,long revision,String digest,Instant expiry,UUID epoch,byte[] payload,long deadline) {
        var value=open(owner,epoch,payload,deadline);String proof=null;Instant proofExpiry=null;
        if(!value.observations().isEmpty()) {
            var issuer=proofs.get();if(issuer==null)throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.UNAVAILABLE);
            var issued=issuer.issue(new NaverSelectionProofUseCase.Inventory(owner,epoch,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,revision),
                    NaverSelectionProofUseCase.Origin.AUTO,value.source().normalizedUrl(),new NaverSelectionProofUseCase.SourceBinding(job,revision,digest,expiry),value.observations(),expiry),deadline);
            proof=issued.saveProof();proofExpiry=issued.expiresAt();
        }
        // Bound display metadata at read time too: already stored results must
        // remain openable without changing their encrypted bytes or proof binding.
        var selection=value.selection();
        boolean hasOcr=selection.places().stream().anyMatch(row -> value.isOcrEntry(row.placeContextId()));
        var recovery=hasOcr?ocrRecovery(selection.recovery(),selection.places()):selection.recovery();
        var displayed=new NaverPlaceSelection(boundedSource(selection.source()),selection.places(),recovery,selection.lookupDiagnostic());
        return new Projected(RecoveryJson.parse(RecoveryJson.encode(displayed,262144),262144).object(),proof,proofExpiry);
    }

    private static PlaceCandidateResolutionResponseV4.Recovery ocrRecovery(
            PlaceCandidateResolutionResponseV4.Recovery current, List<NaverPlaceSelection.Entry> rows) {
        if ("SOURCE_INCOMPLETE".equals(current.reason())
                || rows.stream().anyMatch(row -> "SOURCE_INCOMPLETE".equals(row.recovery().reason())))
            return new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE", "SEARCH");
        for (String action : List.of("SEARCH", "SELECT")) {
            if (rows.stream().anyMatch(row -> "NEEDS_USER_INPUT".equals(row.recovery().reason())
                    && action.equals(row.recovery().nextAction())))
                return new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", action);
        }
        if (!rows.isEmpty() && rows.stream().allMatch(row -> "NO_CANDIDATE_FOUND".equals(row.recovery().reason())))
            return new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND", "SEARCH");
        return PlaceCandidateResolutionResponseV4.Recovery.NONE;
    }
    @Override public TikTokDurableSelection openTikTok(UUID owner, UUID epoch, byte[] payload, long deadline) {
        check(deadline);
        var node = RecoveryJson.parse(payload, 262144);
        var version = node.object().get("schemaVersion");
        var value = switch (version instanceof String text ? text : "") {
            case TikTokDurableSelection.SCHEMA_VERSION -> RecoveryJson.convert(node, LegacyTikTokSelection.class).selection();
            case TikTokDurableSelection.OCR_SCHEMA_VERSION -> RecoveryJson.convert(node, TikTokDurableSelection.class);
            default -> throw new IllegalArgumentException("invalid TikTok durable version");
        };
        if (!Arrays.equals(payload, tiktokBytes(value)) || !epoch.equals(value.dataEpoch()))
            throw new IllegalArgumentException("invalid TikTok durable result");
        var post = com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(value.source().canonicalUrl())
                .orElseThrow(() -> new IllegalArgumentException("invalid TikTok canonical URL"));
        if (!post.postId().equals(value.source().postId())
                || value.source().contentType() == TikTokSelectionSource.ContentType.VIDEO
                    && post.route() != com.pinpop.extraction.application.port.in.TikTokPostUrl.Route.VIDEO)
            throw new IllegalArgumentException("TikTok result source identity mismatch");
        access.require(owner, epoch, value.rightsBindings(), false);
        for (var observation : value.observations()) access.require(owner, epoch, observation.rightsBindings(), false);
        check(deadline);
        return value;
    }

    private static byte[] tiktokBytes(TikTokDurableSelection value) {
        return RecoveryJson.encode(value.ocrEntryIds().isEmpty()
                ? new LegacyTikTokSelection(value.schemaVersion(), value.dataEpoch(), value.source(), value.places(),
                    value.recovery(), value.lookupDiagnostic(), value.observations(), value.rightsBindings())
                : value, 262144);
    }

    record LegacyTikTokSelection(String schemaVersion, UUID dataEpoch, TikTokSelectionSource source,
            List<NaverPlaceSelection.Entry> places, PlaceCandidateResolutionResponseV4.Recovery recovery,
            PlaceProviderDiagnostic lookupDiagnostic, List<NaverSelectionProofUseCase.Observed> observations,
            List<NeutralPlaceAccessUseCase.Binding> rightsBindings) {
        TikTokDurableSelection selection() {
            return new TikTokDurableSelection(schemaVersion, dataEpoch, source, places, recovery, lookupDiagnostic, observations, rightsBindings);
        }
    }

    @Override public Projected projectTikTok(UUID owner, UUID job, long revision, String digest, Instant expiry, UUID epoch, byte[] payload, long deadline) {
        var value = openTikTok(owner, epoch, payload, deadline);
        NaverSelectionProofUseCase.Issued issued = null;
        if (!value.observations().isEmpty()) {
            var issuer = proofs.get();
            if (issuer == null) throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.UNAVAILABLE);
            issued = issuer.issueTikTokInventory(new NaverSelectionProofUseCase.Inventory(owner, epoch,
                    new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT, job, revision),
                    NaverSelectionProofUseCase.Origin.AUTO, value.source().canonicalUrl(),
                    new NaverSelectionProofUseCase.SourceBinding(job, revision, digest, expiry), value.observations(), expiry), deadline);
        }
        var projection = new LinkedHashMap<String, Object>();
        projection.put("source", value.source());
        projection.put("places", value.places());
        projection.put("recovery", value.recovery());
        projection.put("lookupDiagnostic", value.lookupDiagnostic());
        check(deadline);
        return new Projected(projection, issued == null ? null : issued.saveProof(), issued == null ? null : issued.expiresAt());
    }

    @Override public YoutubeDurableSelection openYoutube(UUID owner, UUID epoch, byte[] payload, long deadline) {
        check(deadline);
        var value = RecoveryJson.convert(RecoveryJson.parse(payload, 262144), YoutubeDurableSelection.class);
        if (!epoch.equals(value.dataEpoch()) || !Arrays.equals(payload, RecoveryJson.encode(value, 262144))) {
            throw new IllegalArgumentException("Invalid YouTube durable result");
        }
        access.require(owner, epoch, value.rightsBindings(), false);
        for (var observation : value.observations()) access.require(owner, epoch, observation.rightsBindings(), false);
        check(deadline);
        return value;
    }

    @Override
    public Encoded encodeYoutube(PrepareNaverPlaceCandidatesUseCase.YoutubePrepared prepared) {
        var selection = prepared.selection();
        if (selection == null && "NO_CANDIDATE".equals(prepared.outcome())) {
            return new Encoded(prepared.outcome(), false, null, 0, false, List.of(), null, null,
                    clock.instant(), AutoSaveDecision.NO_CANDIDATE);
        }
        if (selection == null) return terminal(prepared.outcome(), prepared.retryable(), null);
        boolean lookupFailed = "PLACE_PROVIDER_UNAVAILABLE".equals(prepared.outcome());
        var decision = lookupFailed ? AutoSaveDecision.RECOVERY_REQUIRED
                : prepared.partial() ? AutoSaveDecision.PARTIAL_RESULT : youtubeDecision(selection);
        var diagnostic = lookupFailed ? selection.lookupDiagnostic() : null;
        return new Encoded(prepared.outcome(), prepared.retryable(), RecoveryJson.encode(selection, 262144),
                selection.observations().size(), prepared.partial(), selection.rightsBindings(), diagnostic, null,
                selection.observedAt(), decision);
    }

    @Override
    public NaverSelectionProofUseCase.Verified automaticYoutubeSelection(UUID owner, UUID job, long revision,
            String digest, Instant expiry, UUID epoch, byte[] payload, long deadline) {
        var value = openYoutube(owner, epoch, payload, deadline);
        if (youtubeDecision(value) != AutoSaveDecision.ELIGIBLE) {
            throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.IDENTITY_SELECTION_CHANGED);
        }
        return automaticSelection(owner, job, revision, digest, expiry, epoch, value.source().canonicalUrl(),
                value.observations(), 9);
    }

    private static AutoSaveDecision youtubeDecision(YoutubeDurableSelection value) {
        if ("SOURCE_INCOMPLETE".equals(value.recovery().reason())) return AutoSaveDecision.PARTIAL_RESULT;
        if (value.places().isEmpty() || value.places().stream().anyMatch(row -> row.lookup().candidates().isEmpty())) {
            return AutoSaveDecision.NO_CANDIDATE;
        }
        if (value.places().stream().anyMatch(row -> row.lookup().candidates().size() > 1)) {
            return AutoSaveDecision.MULTIPLE_CANDIDATES;
        }
        if (!PlaceCandidateResolutionResponseV4.Recovery.NONE.equals(value.recovery()) || value.lookupDiagnostic() != null) {
            return AutoSaveDecision.RECOVERY_REQUIRED;
        }
        return value.places().stream().allMatch(NaverDurableSourceService::youtubeCandidateQualified)
                ? AutoSaveDecision.ELIGIBLE : AutoSaveDecision.IDENTITY_REVIEW;
    }

    private static boolean youtubeCandidateQualified(NaverPlaceSelection.Entry row) {
        var lookup = row.lookup();
        var candidate = lookup.candidates().getFirst();
        if (!"NAMED".equals(row.identityKind()) || !PlaceCandidateResolutionResponseV4.Recovery.NONE.equals(row.recovery())
                || lookup.status() != NaverPlaceLookup.Status.SINGLE_CANDIDATE || lookup.diagnostic() != null
                || !lookup.warningCodes().isEmpty() || row.regionStatus() == PlaceCandidateResolutionResponse.RegionStatus.RAW
                || !safeMatch(candidate.regionMatch()) || !safeMatch(candidate.floorUnitMatch().floor())
                || !safeMatch(candidate.floorUnitMatch().unit())
                || candidate.identitySelection() == NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW) {
            return false;
        }
        String branch = row.branchHint().value();
        String name = row.placeName().value();
        var expectedAddress = NaverBuildingAddress.parseAnnotated(row.addressHint().value());
        boolean sameBuilding = expectedAddress.filter(address ->
                NaverBuildingAddress.parseAnnotated(candidate.roadAddress()).filter(address::sameBuilding).isPresent()
                || NaverBuildingAddress.parseAnnotated(candidate.lotAddress()).filter(address::sameBuilding).isPresent()).isPresent();
        if (expectedAddress.isPresent() && !sameBuilding) return false;
        if (branch != null) {
            return NaverSourceCandidateMatch.matches(name, branch, candidate.name())
                    && (NaverSourceCandidateMatch.exactlyMatches(name, candidate.name())
                        || NaverSourceCandidateMatch.exactlyMatches(name + " " + branch, candidate.name()));
        }
        return candidate.regionMatch() == NaverPlaceCandidate.Match.MATCHED
                && NaverSourceCandidateMatch.exactlyMatches(name, candidate.name()) && sameBuilding;
    }

    @Override public Projected projectYoutube(UUID owner, UUID job, long revision, String digest,
            Instant expiry, UUID epoch, byte[] payload, long deadline) {
        var value = openYoutube(owner, epoch, payload, deadline);
        NaverSelectionProofUseCase.Issued issued = null;
        if (!value.observations().isEmpty()) {
            var issuer = proofs.get();
            if (issuer == null) throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.UNAVAILABLE);
            issued = issuer.issueYoutubeInventory(new NaverSelectionProofUseCase.Inventory(owner, epoch,
                    new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT, job, revision),
                    NaverSelectionProofUseCase.Origin.AUTO, value.source().canonicalUrl(),
                    new NaverSelectionProofUseCase.SourceBinding(job, revision, digest, expiry), value.observations(), expiry), deadline);
        }
        var projection = new LinkedHashMap<String, Object>();
        projection.put("source", value.source());
        projection.put("places", value.places());
        projection.put("recovery", value.recovery());
        projection.put("lookupDiagnostic", value.lookupDiagnostic());
        check(deadline);
        return new Projected(projection, issued == null ? null : issued.saveProof(), issued == null ? null : issued.expiresAt());
    }

    @Override public Projected projectLegacy(UUID owner,UUID job,long revision,String digest,Instant expiry,UUID epoch,byte[] payload,long deadline) {
        return LegacyNaverSourceReader.project(access,legacyKeys,legacyCodec,clock,owner,job,revision,digest,expiry,epoch,payload,deadline);
    }
    private static PreparedAsyncPlaceCandidateResolution.Source boundedSource(PreparedAsyncPlaceCandidateResolution.Source source) {
        String title=source.title().codePointCount(0,source.title().length())>200?"공유한 장소":source.title();
        var tags=source.tags().stream().filter(tag->!tag.isBlank()&&tag.codePointCount(0,tag.length())<=30).distinct().limit(3).toList();
        return new PreparedAsyncPlaceCandidateResolution.Source(source.platform(),source.normalizedUrl(),source.resolvedContentType(),source.previewImageUrl(),title,tags);
    }
    private Encoded terminal(String outcome,boolean retry,PlaceProviderDiagnostic diagnostic){return new Encoded(outcome,retry,null,0,false,List.of(),diagnostic,null,clock.instant());}
    private static QualityPlaceSelection.Field field(PlaceCandidateResolutionResponse.NullableStringField field){return new QualityPlaceSelection.Field(field.value(),field.warningCodes().stream().map(Enum::name).toList());}
    private static void check(long deadline){if(Thread.currentThread().isInterrupted()||deadline-System.nanoTime()<=0)throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.UNAVAILABLE);}
}
