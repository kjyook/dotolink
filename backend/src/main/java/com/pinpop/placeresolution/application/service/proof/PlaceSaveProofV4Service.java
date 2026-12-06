package com.pinpop.placeresolution.application.service.proof;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import com.pinpop.placeresolution.application.port.in.PlaceSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff.SelectedCandidate;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSelectionAuthority;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolution;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolver;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;

/** Purpose-separated successor verifier and provider-free composition. Legacy wire stays unchanged. */
public final class PlaceSaveProofV4Service implements VerifyPlaceSaveProofUseCase, PlaceSelectionProofUseCase, com.pinpop.placeresolution.application.port.in.IssueQualityPlaceSaveProofUseCase {
    public static final String PURPOSE = "SOURCE_ENTRY_SAVED_PLACE_CARD_BATCH_V1";
    private final PlaceSaveProofKeyring keys;
    private final PlaceSaveProofWireCodec codec;
    private final Clock clock;
    private final VerifyPlaceSaveProofUseCase legacy;
    private final ManualPlaceSearchProofService searches;
    private final SourceContextReferenceResolver references;
    private final AsyncSelectionAuthority authority;

    public PlaceSaveProofV4Service(PlaceSaveProofKeyring keys, Clock clock, SecureRandom random,
            VerifyPlaceSaveProofUseCase legacy, ManualPlaceSearchProofService searches,
            SourceContextReferenceResolver references, AsyncSelectionAuthority authority) {
        this.keys = keys; this.clock = clock; this.codec = new PlaceSaveProofWireCodec(random);
        this.legacy = legacy; this.searches = searches; this.references = references; this.authority = authority;
    }

    private com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority manualSources =
            (owner, job, revision, budget) -> new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Rejected(
                    com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Reason.UNAVAILABLE);
    private java.util.function.BooleanSupplier manualContextReady = () -> false;
    public PlaceSaveProofV4Service withManualSourceAuthority(
            com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority sources,
            java.util.function.BooleanSupplier ready) {
        this.manualSources = Objects.requireNonNull(sources); this.manualContextReady = Objects.requireNonNull(ready); return this;
    }
    private java.util.function.BooleanSupplier compositionReady = () -> true;
    public PlaceSaveProofV4Service withCompositionReadiness(java.util.function.BooleanSupplier ready) {
        this.compositionReady = java.util.Objects.requireNonNull(ready); return this;
    }
    @Override public PlaceSelectionProofUseCase.Result compose(PlaceSelectionProofUseCase.Command command) {
        if (!keys.enabled() || !compositionReady.getAsBoolean()) return new PlaceSelectionProofUseCase.Rejected(Code.UNAVAILABLE);
        try {
            if (command.ownerId() == null || command.manualSearchProofs().size() > 10
                    || command.selections().isEmpty() || command.selections().size() > 10) throw invalid();
            long expiresAt = clock.instant().getEpochSecond() + 900;
            var source = new VerifiedPlaceSaveHandoff.Source(command.normalizedUrl(), "INSTAGRAM", "UNKNOWN", null);
            List<String> automaticIds = command.selections().stream().filter(s -> "AUTO".equals(s.origin()))
                    .map(Selection::candidateId).toList();
            Map<String, SelectedCandidate> automatic = new HashMap<>();
            PlaceSaveProofClaimsV4.AsyncBinding binding = null;
            if (command.baseSaveProof() != null) {
                byte[] bytes = open(command.baseSaveProof());
                try {
                    var node = RecoveryJson.parse(bytes);
                    int version = node.path("v").intValue();
                    if (version == 4) {
                        var base = parseV4(bytes);
                        checkTimeAndOwner(base, command.ownerId());
                        if (!"AUTO_INVENTORY".equals(base.mode())) throw invalid();
                        source = base.source(); expiresAt = Math.min(expiresAt, base.expiresAt()); binding = base.asyncBinding();
                        base.candidates().forEach(c -> automatic.put(c.candidateId(), c));
                    } else if (version == 2 || version == 3) {
                        PlaceSaveProofClaims.Source oldSource;
                        long oldExpiry;
                        if (version == 2) {
                            var base = CanonicalPlaceSaveProofJsonV2.parse(bytes);
                            PlaceSaveProofV2Contract.validate(base);
                            requireTime(base.issuedAt(), base.expiresAt());
                            oldSource = base.source(); oldExpiry = base.expiresAt();
                        } else {
                            var base = CanonicalPlaceSaveProofJsonV3.parse(bytes);
                            PlaceSaveProofV3Contract.validate(base);
                            requireTime(base.issuedAt(), base.expiresAt());
                            if (!base.ownerId().equals(command.ownerId())) throw invalid();
                            oldSource = base.source(); oldExpiry = Math.min(base.expiresAt(), base.resultExpiresAt());
                            binding = new PlaceSaveProofClaimsV4.AsyncBinding(base.jobId(), base.resultRevision(),
                                    base.resultDigest(), base.resultExpiresAt());
                        }
                        source = source(oldSource); expiresAt = Math.min(expiresAt, oldExpiry);
                        if (!automaticIds.isEmpty()) {
                            var result = legacy.verify(new VerifyPlaceSaveProofCommand(command.baseSaveProof(), automaticIds, command.ownerId()));
                            if (result instanceof VerifyPlaceSaveProofResult.Rejected rejected && rejected.reason() == VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE) throw new Unavailable();
                            if (!(result instanceof VerifiedPlaceSaveHandoff trusted)) throw invalid();
                            for (var c : trusted.selectedCandidates()) {
                                automatic.put(c.candidateId(), contextual(c, trusted.sourceContextReference(), trusted.providerSnapshotObservedAt()));
                            }
                        }
                    } else throw invalid();
                } finally { Arrays.fill(bytes, (byte) 0); }
            } else if (!automaticIds.isEmpty()) throw invalid();
            if (!source.normalizedUrl().equals(command.normalizedUrl())) throw invalid();
            com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Resolved manualSource = null;
            for (Selection selection : command.selections()) {
                var context = selection.sourceContext();
                if (context == null) continue;
                if (!"MANUAL".equals(selection.origin())) throw invalid();
                if (!manualContextReady.getAsBoolean()) throw new Unavailable();
                if (manualSource == null) {
                    manualSource = readManualSource(command.ownerId(), context.jobId(), context.resultRevision(), command.deadlineNanos());
                    var trusted = manualSource.binding();
                    if (!manualSource.source().normalizedUrl().equals(command.normalizedUrl())
                            || command.baseSaveProof() != null && (binding == null || !sameBinding(binding, trusted))) throw invalid();
                    source = source(manualSource.source());
                    binding = new PlaceSaveProofClaimsV4.AsyncBinding(trusted.jobId(), trusted.resultRevision(), trusted.resultDigest(), trusted.resultExpiresAt());
                } else if (!manualSource.binding().jobId().equals(context.jobId())
                        || manualSource.binding().resultRevision() != context.resultRevision()) throw invalid();
                if (!manualSource.placeContextIds().contains(context.placeContextId())) throw invalid();
            }
            checkAuthority(binding, command.ownerId(), command.deadlineNanos());
            Map<String, SelectedCandidate> manual = new HashMap<>();
            Map<String, Integer> manualTokenIndex = new HashMap<>();
            for (int index = 0; index < command.manualSearchProofs().size(); index++) {
                var search = searches.verify(command.manualSearchProofs().get(index), command.ownerId(), command.normalizedUrl());
                expiresAt = Math.min(expiresAt, search.expiresAt());
                for (var c : search.candidates()) {
                    if (manual.put(c.candidateId(), new SelectedCandidate(null, null, c.candidateId(), c.provider(),
                            c.providerPlaceId(), c.placeName(), c.categoryName(), c.categoryGroupCode(), c.categoryGroupName(),
                            c.phone(), c.addressName(), c.roadAddressName(), c.longitude(), c.latitude(), c.placeUrl(),
                            c.providerRank(), c.regionMatch(), "MANUAL_USER_SELECTED", null, search.providerObservedAt())) != null) throw invalid();
                    manualTokenIndex.put(c.candidateId(), index);
                }
            }
            List<SelectedCandidate> selected = new ArrayList<>();
            var candidateIds = new HashSet<String>(); var providerIds = new HashSet<String>();
            var contexts = new HashSet<String>(); var usedTokens = new HashSet<Integer>();
            for (Selection selection : command.selections()) {
                if (!candidateIds.add(selection.candidateId())) throw invalid();
                SelectedCandidate candidate = switch (selection.origin()) {
                    case "AUTO" -> automatic.get(selection.candidateId());
                    case "MANUAL" -> manual.get(selection.candidateId());
                    default -> throw invalid();
                };
                if (candidate == null) throw invalid();
                if (!providerIds.add(candidate.providerPlaceId())) return new PlaceSelectionProofUseCase.Rejected(Code.DUPLICATE_PROVIDER_SELECTION);
                String selectedContext = selection.sourceContext() == null ? candidate.placeContextId() : selection.sourceContext().placeContextId();
                if (selectedContext != null && !contexts.add(selectedContext)) throw invalid();
                if (selection.sourceContext() != null) candidate = linkManual(candidate, selection.sourceContext().placeContextId(), reference(manualSource.reference()), command.deadlineNanos());
                if ("MANUAL".equals(selection.origin())) usedTokens.add(manualTokenIndex.get(selection.candidateId()));
                selected.add(candidate);
            }
            if (usedTokens.size() != command.manualSearchProofs().size()) throw invalid();
            if (binding != null) expiresAt = Math.min(expiresAt, binding.resultExpiresAt());
            verifyReferences(selected, command.deadlineNanos());
            long now = clock.instant().getEpochSecond();
            if (now >= expiresAt) throw new Expired();
            var ids = selected.stream().map(SelectedCandidate::candidateId).toList();
            var claims = new PlaceSaveProofClaimsV4(4, PURPOSE, "COMPOSED_SELECTION", command.ownerId(),
                    UUID.randomUUID().toString(), now, expiresAt, source, selected, ids, binding);
            String token = seal(claims);
            requireBudget(command.deadlineNanos());
            return new PlaceSelectionProofUseCase.Response("place-selection-proof.v1", token, Instant.ofEpochSecond(expiresAt), ids);
        } catch (Expired | ManualPlaceSearchProofService.Expired expired) {
            return new PlaceSelectionProofUseCase.Rejected(Code.PROOF_EXPIRED);
        } catch (RecoveryJson.TooLarge | PlaceSaveProofWireCodec.TokenTooLargeException overflow) {
            return new PlaceSelectionProofUseCase.Rejected(Code.PAYLOAD_TOO_LARGE);
        } catch (Unavailable unavailable) {
            return new PlaceSelectionProofUseCase.Rejected(Code.UNAVAILABLE);
        } catch (CanonicalPlaceSaveProofJsonV2.InvalidPayloadException | RuntimeException invalid) {
            return new PlaceSelectionProofUseCase.Rejected(Code.PROOF_INVALID);
        }
    }

    @Override public com.pinpop.placeresolution.application.port.in.IssueQualityPlaceSaveProofUseCase.Issued issueQuality(
            UUID ownerId, UUID jobId, long revision, byte[] digest, Instant expiry,
            VerifiedPlaceSaveHandoff.Source source, List<SelectedCandidate> candidates) {
        var binding = new PlaceSaveProofClaimsV4.AsyncBinding(jobId, revision, digest, expiry.getEpochSecond());
        long deadline = System.nanoTime() + 750_000_000L;
        checkAuthority(binding, ownerId, deadline);
        verifyReferences(candidates, deadline);
        String token = issueInventory(ownerId, jobId.toString(), source, candidates, binding);
        return new com.pinpop.placeresolution.application.port.in.IssueQualityPlaceSaveProofUseCase.Issued(token,
                Instant.ofEpochSecond(Math.min(clock.instant().getEpochSecond() + 900, expiry.getEpochSecond())));
    }

    /** Issued by the quality pipeline; a fresh proof never extends an async result's expiry. */
    public String issueInventory(UUID ownerId, String requestId, VerifiedPlaceSaveHandoff.Source source,
            List<SelectedCandidate> candidates, PlaceSaveProofClaimsV4.AsyncBinding binding) {
        long now = clock.instant().getEpochSecond();
        long expiry = binding == null ? now + 900 : Math.min(now + 900, binding.resultExpiresAt());
        return seal(new PlaceSaveProofClaimsV4(4, PURPOSE, "AUTO_INVENTORY", ownerId, requestId,
                now, expiry, source, candidates, List.of(), binding));
    }

    @Override public VerifyPlaceSaveProofResult verify(VerifyPlaceSaveProofCommand command) {
        if (!keys.enabled()) return rejected(VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE);
        byte[] bytes = null;
        try {
            bytes = open(command.saveProof());
            if (RecoveryJson.parse(bytes).path("v").intValue() != 4) {
                if (command.requireComposedSelection()) throw invalid();
                return legacy.verify(command);
            }
            var claims = parseV4(bytes);
            if (command.requireComposedSelection() && !"COMPOSED_SELECTION".equals(claims.mode())) throw invalid();
            checkTimeAndOwner(claims, command.authenticatedOwnerId());
            List<String> ids = command.selectedCandidateIds();
            if (ids.isEmpty() || ids.size() > 10 || new HashSet<>(ids).size() != ids.size()) throw invalid();
            if ("COMPOSED_SELECTION".equals(claims.mode()) && !ids.equals(claims.selectedCandidateIds())) throw invalid();
            var inventory = new HashMap<String, SelectedCandidate>();
            claims.candidates().forEach(c -> inventory.put(c.candidateId(), c));
            var selected = new ArrayList<SelectedCandidate>();
            var providerIds = new HashSet<String>(); var contexts = new HashSet<String>();
            for (String id : ids) {
                SelectedCandidate c = inventory.get(id);
                if (c == null || !providerIds.add(c.providerPlaceId())
                        || (c.placeContextId() != null && !contexts.add(c.placeContextId()))) throw invalid();
                selected.add(c);
            }
            long deadline = System.nanoTime() + 750_000_000L;
            checkAuthority(claims.asyncBinding(), command.authenticatedOwnerId(), deadline);
            verifyManualBindings(claims, selected, deadline);
            verifyReferences(selected, deadline);
            long observedAt = selected.stream().mapToLong(c -> c.providerObservedAt()).max().orElseThrow();
            return new VerifiedPlaceSaveHandoff(claims.requestId(), claims.issuedAt(), claims.expiresAt(),
                    observedAt, 1, claims.source(), selected, null, 4, claims.asyncBinding() == null ? null : new VerifiedPlaceSaveHandoff.AsyncBinding(claims.asyncBinding().jobId(), claims.asyncBinding().resultRevision(), claims.asyncBinding().resultDigest(), claims.asyncBinding().resultExpiresAt()));
        } catch (Expired | ManualPlaceSearchProofService.Expired expired) { return rejected(VerifyPlaceSaveProofResult.Reason.EXPIRED);
        } catch (Unavailable unavailable) { return rejected(VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE);
        } catch (RuntimeException invalid) { return rejected(VerifyPlaceSaveProofResult.Reason.PAYLOAD_INVALID);
        } finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private String seal(PlaceSaveProofClaimsV4 claims) {
        validate(claims);
        byte[] bytes = RecoveryJson.encode(claims, 98304);
        try { return codec.encrypt(keys.activeKid(), keys.activeKey(), bytes); }
        catch (GeneralSecurityException failure) { throw new Unavailable(); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }
    private byte[] open(String token) {
        try {
            var parsed = PlaceSaveProofWireCodec.parse(token); var key = keys.key(parsed.kid());
            if (key == null) throw invalid();
            return PlaceSaveProofWireCodec.decrypt(parsed, key);
        } catch (GeneralSecurityException | PlaceSaveProofWireCodec.InvalidWireException failure) { throw invalid(); }
    }
    private static PlaceSaveProofClaimsV4 parseV4(byte[] bytes) {
        var claims = RecoveryJson.convert(RecoveryJson.parse(bytes), PlaceSaveProofClaimsV4.class);
        validate(claims);
        if (!Arrays.equals(bytes, RecoveryJson.encode(claims, 98304))) throw invalid();
        return claims;
    }
    private static void validate(PlaceSaveProofClaimsV4 claims) {
        if (claims.v() != 4 || !PURPOSE.equals(claims.purpose()) || claims.ownerId() == null
                || claims.requestId() == null || claims.source() == null || claims.issuedAt() < 0
                || claims.expiresAt() <= claims.issuedAt() || claims.expiresAt() - claims.issuedAt() > 900
                || claims.candidates().isEmpty() || claims.candidates().size() > 50) throw invalid();
        if ("AUTO_INVENTORY".equals(claims.mode())) {
            if (!claims.selectedCandidateIds().isEmpty()) throw invalid();
        } else if ("COMPOSED_SELECTION".equals(claims.mode())) {
            if (claims.candidates().size() > 10 || !claims.candidates().stream().map(SelectedCandidate::candidateId)
                    .toList().equals(claims.selectedCandidateIds())) throw invalid();
        } else throw invalid();
        var ids = new HashSet<String>();
        for (SelectedCandidate c : claims.candidates()) {
            if (c.sourceOrigin() == null || c.providerObservedAt() == null || c.providerObservedAt() > claims.issuedAt()
                    || !ids.add(c.candidateId()) || c.candidateId().length() > 80
                    || !"KAKAO".equals(c.provider()) || !c.placeUrl().equals("https://place.map.kakao.com/" + c.providerPlaceId())) throw invalid();
            new PlaceObservation(c.provider(), c.providerPlaceId(), c.placeName(), c.categoryName(), c.categoryGroupCode(),
                    c.categoryGroupName(), c.phone(), c.addressName(), c.roadAddressName(), c.longitude(), c.latitude(),
                    java.net.URI.create(c.placeUrl()), c.providerRank());
            if (!List.of("VERIFIED", "UNVERIFIED", "NOT_CONSTRAINED").contains(c.regionMatch())) throw invalid();
            if ("MANUAL_USER_SELECTED".equals(c.sourceOrigin())) {
                if ("AUTO_INVENTORY".equals(claims.mode()) || !c.candidateId().matches("ms:[0-9a-f-]{36}:kakao:[0-9]{1,32}")
                        || c.sourceContextReference() != null && claims.asyncBinding() == null) throw invalid();
            } else if (c.sourceContextReference() == null || !c.placeContextId().matches("pc-(?:[1-9]|10)")) throw invalid();
        }
        if (claims.asyncBinding() != null && (claims.asyncBinding().jobId() == null
                || claims.asyncBinding().resultRevision() < 1 || claims.asyncBinding().resultDigest().length != 32
                || claims.expiresAt() > claims.asyncBinding().resultExpiresAt())) throw invalid();
    }
    private void checkTimeAndOwner(PlaceSaveProofClaimsV4 claims, UUID owner) {
        if (!claims.ownerId().equals(owner)) throw invalid();
        requireTime(claims.issuedAt(), claims.expiresAt());
    }
    private void requireTime(long issuedAt, long expiresAt) {
        long now = clock.instant().getEpochSecond();
        if (issuedAt > now + 30) throw invalid();
        if (now >= expiresAt) throw new Expired();
    }
    private void checkAuthority(PlaceSaveProofClaimsV4.AsyncBinding binding, UUID owner, long deadline) {
        requireBudget(deadline);
        if (binding != null) {
            if (clock.instant().getEpochSecond() >= binding.resultExpiresAt()) throw new Expired();
            final boolean allowed;
            try { allowed = authority.permits(owner, binding.jobId(), binding.resultRevision(), binding.resultDigest(), binding.resultExpiresAt(), Math.max(1,(deadline-System.nanoTime())/1_000_000)); }
            catch (RuntimeException unavailable) { throw new Unavailable(); }
            requireBudget(deadline);
            if (clock.instant().getEpochSecond() >= binding.resultExpiresAt()) throw new Expired();
            if (!allowed) throw invalid();
        }
    }
    private com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Resolved readManualSource(
            UUID owner, UUID job, long revision, long deadline) {
        requireBudget(deadline);
        com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Result result;
        try { result = manualSources.read(owner, job, revision, Math.max(1, Math.min(750, (deadline - System.nanoTime()) / 1_000_000))); }
        catch (RuntimeException unavailable) { throw new Unavailable(); }
        requireBudget(deadline);
        if (result instanceof com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Rejected r) {
            switch (r.reason()) { case EXPIRED -> throw new Expired(); case UNAVAILABLE -> throw new Unavailable(); default -> throw invalid(); }
        }
        if (!(result instanceof com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Resolved resolved)
                || resolved.reference() == null || !resolved.binding().jobId().equals(job) || resolved.binding().resultRevision() != revision) throw invalid();
        return resolved;
    }
    private static VerifiedPlaceSaveHandoff.Source source(com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Source source) {
        var preview = source.preview();
        return new VerifiedPlaceSaveHandoff.Source(source.normalizedUrl(), source.platform(), source.resolvedContentType(),
                preview == null ? null : new VerifiedPlaceSaveHandoff.PreviewObservation(preview.url(), preview.observedAt(), preview.retentionClass()));
    }
    private static VerifiedPlaceSaveHandoff.SourceContextReference reference(com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Reference ref) {
        return new VerifiedPlaceSaveHandoff.SourceContextReference(ref.snapshotId(), ref.sourceContentSha256(), ref.extractionContractSha256(), ref.extractionOutputSha256());
    }
    private static boolean sameBinding(PlaceSaveProofClaimsV4.AsyncBinding a, com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Binding b) {
        return a.jobId().equals(b.jobId()) && a.resultRevision() == b.resultRevision()
                && a.resultExpiresAt() == b.resultExpiresAt() && Arrays.equals(a.resultDigest(), b.resultDigest());
    }
    private static boolean sameReference(VerifiedPlaceSaveHandoff.SourceContextReference a, VerifiedPlaceSaveHandoff.SourceContextReference b) {
        return a.snapshotId().equals(b.snapshotId()) && Arrays.equals(a.sourceContentSha256(), b.sourceContentSha256())
                && Arrays.equals(a.extractionContractSha256(), b.extractionContractSha256()) && Arrays.equals(a.extractionOutputSha256(), b.extractionOutputSha256());
    }
    private SelectedCandidate linkManual(SelectedCandidate c, String row, VerifiedPlaceSaveHandoff.SourceContextReference reference, long deadline) {
        requireBudget(deadline);
        SourceContextReferenceResolution result;
        try { result = references.resolve(new SourceContextReferenceQuery(reference.sourceContentSha256(), reference.extractionContractSha256(),
                reference.extractionOutputSha256(), List.of(row)), Math.max(1, Math.min(750, (deadline - System.nanoTime()) / 1_000_000))); }
        catch (RuntimeException unavailable) { throw new Unavailable(); }
        requireBudget(deadline);
        if (result instanceof SourceContextReferenceResolution.Rejected r) {
            if (r.reason() == SourceContextReferenceResolution.Reason.TIMED_OUT || r.reason() == SourceContextReferenceResolution.Reason.UNAVAILABLE) throw new Unavailable();
            throw invalid();
        }
        if (!(result instanceof SourceContextReferenceResolution.Resolved resolved) || !resolved.snapshotId().equals(reference.snapshotId())
                || !resolved.entries().containsKey(row) || !resolved.captionPlaceNames().containsKey(row)) throw invalid();
        var entry = resolved.entries().get(row);
        if (!Objects.equals(entry.placeName(), resolved.captionPlaceNames().get(row))) throw invalid();
        if (!com.pinpop.placeresolution.domain.region.ManualSourceIdentity.matches(entry.placeName(), entry.branchHint(), entry.addressHint(),
                c.placeName(), c.addressName(), c.roadAddressName())) return c;
        return new SelectedCandidate(row, entry.placeName(), c.candidateId(), c.provider(), c.providerPlaceId(), c.placeName(), c.categoryName(),
                c.categoryGroupCode(), c.categoryGroupName(), c.phone(), c.addressName(), c.roadAddressName(), c.longitude(), c.latitude(), c.placeUrl(),
                c.providerRank(), c.regionMatch(), "MANUAL_USER_SELECTED", reference, c.providerObservedAt());
    }
    private void verifyManualBindings(PlaceSaveProofClaimsV4 claims, List<SelectedCandidate> selected, long deadline) {
        var linked = selected.stream().filter(c -> "MANUAL_USER_SELECTED".equals(c.sourceOrigin()) && c.sourceContextReference() != null).toList();
        if (linked.isEmpty()) return;
        if (!manualContextReady.getAsBoolean()) throw new Unavailable();
        var binding = claims.asyncBinding();
        if (binding == null) throw invalid();
        var source = readManualSource(claims.ownerId(), binding.jobId(), binding.resultRevision(), deadline);
        if (!sameBinding(binding, source.binding()) || !claims.source().equals(source(source.source()))) throw invalid();
        for (var c : linked) {
            if (!sameReference(c.sourceContextReference(), reference(source.reference())) || !source.placeContextIds().contains(c.placeContextId())) throw invalid();
            var relinked = linkManual(c, c.placeContextId(), reference(source.reference()), deadline);
            if (relinked == c || !Objects.equals(c.captionPlaceName(), relinked.captionPlaceName())) throw invalid();
        }
    }
    private void verifyReferences(List<SelectedCandidate> candidates, long deadline) {
        // Group by immutable snapshot so ten selected rows still require a single normal cache query.
        Map<UUID, List<SelectedCandidate>> groups = new HashMap<>();
        for (var c : candidates) if (c.sourceContextReference() != null)
            groups.computeIfAbsent(c.sourceContextReference().snapshotId(), ignored -> new ArrayList<>()).add(c);
        for (var group : groups.values()) {
            requireBudget(deadline);
            var reference = group.getFirst().sourceContextReference();
            var query = new SourceContextReferenceQuery(reference.sourceContentSha256(), reference.extractionContractSha256(),
                    reference.extractionOutputSha256(), group.stream().map(SelectedCandidate::placeContextId).distinct().toList());
            SourceContextReferenceResolution result;
            try { result = references.resolve(query, Math.max(1, Math.min(750, (deadline - System.nanoTime()) / 1_000_000))); }
            catch (RuntimeException failure) { throw new Unavailable(); }
            requireBudget(deadline);
            if (result instanceof SourceContextReferenceResolution.Rejected r) {
                if (r.reason() == SourceContextReferenceResolution.Reason.TIMED_OUT || r.reason() == SourceContextReferenceResolution.Reason.UNAVAILABLE) throw new Unavailable();
                throw invalid();
            }
            if (!(result instanceof SourceContextReferenceResolution.Resolved resolved)) throw invalid();
            if (!resolved.snapshotId().equals(reference.snapshotId())) throw invalid();
            for (var c : group) {
                var own = c.sourceContextReference();
                if (!Arrays.equals(own.sourceContentSha256(), reference.sourceContentSha256())
                        || !Arrays.equals(own.extractionContractSha256(), reference.extractionContractSha256())
                        || !Arrays.equals(own.extractionOutputSha256(), reference.extractionOutputSha256())
                        || !resolved.captionPlaceNames().containsKey(c.placeContextId())
                        || !Objects.equals(c.captionPlaceName(), resolved.captionPlaceNames().get(c.placeContextId()))) throw invalid();
            }
        }
    }
    private static SelectedCandidate contextual(SelectedCandidate c, VerifiedPlaceSaveHandoff.SourceContextReference reference, long observedAt) {
        return new SelectedCandidate(c.placeContextId(), c.captionPlaceName(), c.candidateId(), c.provider(), c.providerPlaceId(),
                c.placeName(), c.categoryName(), c.categoryGroupCode(), c.categoryGroupName(), c.phone(), c.addressName(),
                c.roadAddressName(), c.longitude(), c.latitude(), c.placeUrl(), c.providerRank(), c.regionMatch(),
                "AUTO_CONTEXT", reference, observedAt);
    }
    private static VerifiedPlaceSaveHandoff.Source source(PlaceSaveProofClaims.Source s) {
        var p = s.previewObservation();
        return new VerifiedPlaceSaveHandoff.Source(s.normalizedUrl(), s.platform(), s.resolvedContentType(), p == null ? null
                : new VerifiedPlaceSaveHandoff.PreviewObservation(p.url(), p.observedAt(), p.retentionClass()));
    }
    private static void requireBudget(long deadline) { if (System.nanoTime() >= deadline) throw new Unavailable(); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid selection proof"); }
    private static VerifyPlaceSaveProofResult rejected(VerifyPlaceSaveProofResult.Reason reason) { return new VerifyPlaceSaveProofResult.Rejected(reason); }
    private static final class Expired extends RuntimeException { private static final long serialVersionUID = 1L; }
    private static final class Unavailable extends RuntimeException { private static final long serialVersionUID = 1L; }
}
