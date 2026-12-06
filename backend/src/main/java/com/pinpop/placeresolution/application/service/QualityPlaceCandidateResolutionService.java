package com.pinpop.placeresolution.application.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4.*;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionWarningCode;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV4Service;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

/** Opt-in source-entry profile; shares acquisition/cache and the bounded K10 dispatcher with legacy. */
public final class QualityPlaceCandidateResolutionService implements ResolveQualityPlaceCandidatesUseCase, PrepareQualityPlaceCandidatesUseCase {
    private final PlaceCandidateResolutionService pipeline;
    private final SourceContextExtraction extraction;
    private final SourceContextSnapshot.Extraction metadata;
    private final SourceContextCacheIdentityUseCase identity;
    private final BooleanSupplier enabled, ready;
    private final Supplier<PlaceSaveProofV4Service> proofs;
    private final Clock clock;
    public QualityPlaceCandidateResolutionService(PlaceCandidateResolutionService pipeline, SourceContextExtraction extraction,
            SourceContextSnapshot.Extraction metadata, SourceContextCacheIdentityUseCase identity,
            BooleanSupplier enabled, BooleanSupplier ready, Supplier<PlaceSaveProofV4Service> proofs, Clock clock) {
        this.pipeline = pipeline; this.extraction = extraction; this.metadata = metadata; this.identity = identity;
        this.enabled = enabled; this.ready = ready; this.proofs = proofs; this.clock = clock;
    }
    @Override public Result resolveQuality(UUID ownerId, ResolvePlaceCandidatesCommand command) {
        return execute(ownerId, command, true).result();
    }
    @Override public Optional<Result> preflightUnavailable(UUID ownerId, ResolvePlaceCandidatesCommand command) {
        boolean featureEnabled = enabled.getAsBoolean() && pipeline.sourceFeatureEnabled();
        boolean capabilityReady = featureEnabled && ready.getAsBoolean() && pipeline.sourceRuntimeReady();
        if (capabilityReady) return Optional.empty();
        // Freeze the failed capability decision so a concurrent flag/readiness change cannot
        // start provider work on this path without a paid admission lease.
        return Optional.of(execute(ownerId, command, true, () -> featureEnabled, () -> capabilityReady).result());
    }
    @Override public Prepared prepareQuality(UUID ownerId, ResolvePlaceCandidatesCommand command) {
        return execute(ownerId, command, false);
    }
    private Prepared execute(UUID owner, ResolvePlaceCandidatesCommand command, boolean issue) {
        return execute(owner, command, issue, enabled, ready);
    }
    private Prepared execute(UUID owner, ResolvePlaceCandidatesCommand command, boolean issue,
            BooleanSupplier featureEnabled, BooleanSupplier capabilityReady) {
        var inventory = new ArrayList<VerifiedPlaceSaveHandoff.SelectedCandidate>();
        var snapshotReference = new java.util.concurrent.atomic.AtomicReference<VerifiedPlaceSaveHandoff.SourceContextReference>();
        Result result = pipeline.resolveSource(command, new PlaceCandidateResolutionService.SourceResolutionMode<Result>() {
            public boolean enabled() { return !issue || featureEnabled.getAsBoolean(); }
            public boolean ready() { return capabilityReady.getAsBoolean(); }
            public SourceContextCacheIdentityUseCase identity() { return identity; }
            public SourceContextExtraction extraction() { return extraction; }
            public SourceContextSnapshot.Extraction extractionMetadata() { return metadata; }
            public Result rejected(ResolvePlaceCandidatesResult.InputFailure failure) { return new Rejected(failure); }
            public Result terminal(PlaceCandidateResolutionResponseV3 response) { return new Resolved(terminalResponse(response)); }
            public Result winner(ResolvePlaceCandidatesCommand active, long deadline, PlaceResolutionProjectionMapper.Acquired acquired,
                    String caption, SourceContextCacheRecord record, PlaceCandidateResolutionResponseV3.ContextOrigin origin, AdmissionLease admission) {
                var snapshot = record.snapshot();
                if (!"source-context-snapshot.v2".equals(snapshot.schemaVersion())) throw new IllegalArgumentException("quality snapshot version");
                var lookups = pipeline.lookupSourceEntries(active, deadline, snapshot, caption, admission);
                var identities = PlaceResolutionProjectionMapper.placeContexts(snapshot, caption);
                var rows = new ArrayList<Place>();
                var reference = new VerifiedPlaceSaveHandoff.SourceContextReference(record.snapshotId(),
                        record.digests().sourceContentSha256(), record.digests().extractionContractSha256(), record.digests().extractionOutputSha256());
                snapshotReference.set(reference);
                long observed = clock.instant().getEpochSecond();
                for (int i = 0; i < identities.size(); i++) {
                    var fields = PlaceResolutionProjectionMapper.placeFields(identities.get(i));
                    var entry = snapshot.placeContexts().get(i);
                    var plan = lookups.plans().get(i); var lookup = lookups.lookups().get(i);
                    String reason = plan.failureReason() != null ? plan.failureReason() : lookup.reasonCode() == null ? null : lookup.reasonCode().name();
                    var effective = plan.region().effectiveRegion();
                    var region = effective == null ? null : new Region(effective.source().name(), effective.displayText(),
                            effective.canonicalFirstLevel(), effective.lowerLevelTokens(), effective.canonicalProvenance() == null ? null : effective.canonicalProvenance().name(), effective.policyVersion());
                    var recovery = recovery(entry, plan, lookup);
                    // The legacy dispatch DTO keeps its uniform grade. Apply per-candidate grades only at the quality boundary.
                    var candidates = lookup.candidates().stream().map(c -> new PlaceCandidateResolutionResponse.PlaceCandidate(
                            c.candidateId(), c.provider(), c.providerPlaceId(), c.placeName(), c.categoryName(), c.categoryGroupCode(),
                            c.categoryGroupName(), c.phone(), c.addressName(), c.roadAddressName(), c.longitude(), c.latitude(),
                            c.placeUrl(), c.providerRank(), PlaceCandidateResolutionResponse.CandidateRegionMatch.valueOf(
                                    com.pinpop.placeresolution.domain.region.RegionMatchPolicyV2.grade(plan.region(),
                                            plan.kind() == KakaoQueryPolicyV2.Kind.FULL_ADDRESS, c.addressName(), c.roadAddressName()).name()))).toList();
                    rows.add(new Place(fields.placeContextId(), fields.placeName(), fields.branchHint(), fields.regionHint(), fields.addressHint(), fields.contextHint(),
                            region, PlaceResolutionProjectionMapper.regionStatus(plan.region().matcherRegion()),
                            new Lookup(lookup.status(), reason, lookup.warningCodes(), lookup.retryable(), lookup.observedCount(), lookup.retainedCount(), lookup.rejectedCount(),
                                    com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV2.POLICY_VERSION, lookup.rejectionReasonCounts(), lookup.requiresSelection(), candidates), entry.identityKind().name(), recovery, sourceInformation(entry.placeContext())));
                    for (var c : candidates) inventory.add(new VerifiedPlaceSaveHandoff.SelectedCandidate(fields.placeContextId(), fields.placeName().value(),
                            fields.placeContextId() + ":kakao:" + c.providerPlaceId(), c.provider(), c.providerPlaceId(), c.placeName(), c.categoryName(), c.categoryGroupCode(),
                            c.categoryGroupName(), c.phone(), c.addressName(), c.roadAddressName(), c.longitude(), c.latitude(), c.placeUrl(), c.providerRank(), c.regionMatch().name(),
                            entry.identityKind() == SourceContextSnapshot.IdentityKind.NAMED ? "AUTO_CONTEXT" : "ADDRESS_ONLY", reference, observed));
                }
                var warnings = new ArrayList<ResolutionWarningCode>();
                if (rows.stream().flatMap(p -> p.lookup().candidates().stream()).anyMatch(c -> c.regionMatch() != PlaceCandidateResolutionResponse.CandidateRegionMatch.VERIFIED)) warnings.add(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED);
                if (rows.stream().anyMatch(p -> List.of("FAILED", "TIMED_OUT", "RATE_LIMITED").contains(p.lookup().status().name()))) warnings.add(ResolutionWarningCode.SOME_LOOKUPS_FAILED);
                if (rows.stream().anyMatch(p -> !p.lookup().warningCodes().isEmpty())) warnings.add(ResolutionWarningCode.CANDIDATE_LIMIT_REACHED);
                String proof = null;
                if (!inventory.isEmpty()) {
                    var issuer = issue ? proofs.get() : null;
                    try { if (issuer != null) proof = issuer.issueInventory(owner, command.requestId(), source(acquired.document()), inventory, null); }
                    catch (RuntimeException unavailable) { /* Preserve candidates with truthful unavailable save capability. */ }
                    if (proof == null) warnings.add(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
                }
                warnings.sort(java.util.Comparator.comparingInt(Enum::ordinal));
                var recovery = rootRecovery(snapshot, rows);
                return new Resolved(new PlaceCandidateResolutionResponseV4(PlaceCandidateResolutionResponseV4.SCHEMA, command.requestId(), PlaceCandidateResolutionResponseV4.POLICY,
                        acquired.input(), acquired.access(), PlaceCandidateResolutionService.v3Document(acquired.document()), PlaceCandidateResolutionService.v3Acquisition(acquired.acquisition()),
                        PlaceCandidateResolutionService.v3Cleanup(acquired.cleanup()), PlaceResolutionProjectionMapper.contextStage(snapshot, origin),
                        PlaceResolutionProjectionMapper.collectionContext(PlaceResolutionProjectionMapper.collectionContext(snapshot.collectionContext(), caption)),
                        PlaceResolutionProjectionMapper.sourcePresentation(snapshot), rows, proof, lookups.status().name(), lookups.reason(), warnings, lookups.retryable(), recovery));
            }
        });
        return new Prepared(result, inventory, snapshotReference.get());
    }
    static com.pinpop.placeresolution.application.port.in.PlaceSourceInformation sourceInformation(SourceContextSnapshot.PlaceContextDetails context) {
        if (context.status() != SourceContextSnapshot.PlaceContextStatus.AVAILABLE) return null;
        return new com.pinpop.placeresolution.application.port.in.PlaceSourceInformation(
                context.summary() == null ? null : context.summary().text(),
                context.keywords().stream().map(SourceContextSnapshot.Keyword::text).toList(),
                context.mentionedItems().stream().map(item -> new com.pinpop.placeresolution.application.port.in.PlaceSourceInformation.MentionedItem(
                    com.pinpop.placeresolution.application.port.in.PlaceSourceInformation.ItemType.valueOf(item.type().name()), item.text())).toList());
    }
    private static Recovery recovery(SourceContextSnapshot.Place entry, KakaoQueryPolicyV2.Plan plan, PlaceCandidateResolutionResponse.PlaceLookupResult lookup) {
        if (plan.region().localConflict()) return new Recovery("NEEDS_USER_INPUT", "SEARCH");
        if (!plan.eligible()) return new Recovery("SOURCE_INCOMPLETE", "SEARCH");
        if (!lookup.candidates().isEmpty()) return entry.identityKind() == SourceContextSnapshot.IdentityKind.ADDRESS_ONLY
                || lookup.candidates().size() > 1 || plan.region().sourceConflict()
                || entry.placeContext().status() == SourceContextSnapshot.PlaceContextStatus.AMBIGUOUS_ATTRIBUTION
                ? new Recovery("NEEDS_USER_INPUT", "SELECT") : Recovery.NONE;
        if (lookup.status() == PlaceCandidateResolutionResponse.PlaceLookupStatus.NO_CANDIDATE) return new Recovery("NO_CANDIDATE_FOUND", "SEARCH");
        return Recovery.NONE;
    }
    private static Recovery rootRecovery(SourceContextSnapshot snapshot, List<Place> rows) {
        var counts = snapshot.contextExtraction().qualityCounts();
        Integer declared = snapshot.collectionContext().declaredPlaceCount().value();
        if (counts.rawEntryCount() > counts.namedEntryCount() + counts.addressOnlyEntryCount() + counts.excludedEntryCount()
                || declared != null && declared > rows.size() || rows.stream().anyMatch(p -> p.recovery().reason().equals("SOURCE_INCOMPLETE")))
            return new Recovery("SOURCE_INCOMPLETE", "SEARCH");
        if (rows.stream().anyMatch(p -> p.recovery().reason().equals("NEEDS_USER_INPUT")))
            return new Recovery("NEEDS_USER_INPUT", rows.stream().anyMatch(p -> p.recovery().nextAction().equals("SEARCH")) ? "SEARCH" : "SELECT");
        if (!rows.isEmpty() && rows.stream().allMatch(p -> p.recovery().reason().equals("NO_CANDIDATE_FOUND"))) return new Recovery("NO_CANDIDATE_FOUND", "SEARCH");
        return rows.isEmpty() ? new Recovery("SOURCE_INCOMPLETE", "SEARCH") : Recovery.NONE;
    }
    public static VerifiedPlaceSaveHandoff.Source source(PlaceCandidateResolutionResponse.SourceDocument document) {
        return new VerifiedPlaceSaveHandoff.Source(document.sourceUrl(), "INSTAGRAM", document.resolvedContentType().name(), document.previewImageUrl() == null ? null
                : new VerifiedPlaceSaveHandoff.PreviewObservation(document.previewImageUrl(), Instant.parse(document.provenance().collectedAt()).getEpochSecond(), "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"));
    }
    private static PlaceCandidateResolutionResponseV4 terminalResponse(PlaceCandidateResolutionResponseV3 r) {
        var recovery = r.status() == PlaceCandidateResolutionResponseV3.ResolutionStatus.SOURCE_INCOMPLETE ? new Recovery("SOURCE_INCOMPLETE", "SEARCH") : Recovery.NONE;
        return new PlaceCandidateResolutionResponseV4(PlaceCandidateResolutionResponseV4.SCHEMA, r.requestId(), PlaceCandidateResolutionResponseV4.POLICY,
                r.input(), r.access(), r.document(), r.acquisition(), r.cleanup(), r.contextExtraction(), r.collectionContext(), r.sourcePresentation(), List.of(), null,
                r.status().name(), r.reasonCode() == null ? null : r.reasonCode().name(), r.warningCodes(), r.retryable(), recovery);
    }
}
