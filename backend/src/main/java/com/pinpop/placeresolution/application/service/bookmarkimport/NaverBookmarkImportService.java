package com.pinpop.placeresolution.application.service.bookmarkimport;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.*;
import com.pinpop.placeresolution.domain.bookmarkimport.*;
import com.pinpop.placeresolution.domain.region.NaverNamedQueryPlan;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import static com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase.*;

/** One bounded observation run; no cross-run union, candidate picker or fabricated Local evidence. */
public final class NaverBookmarkImportService implements NaverBookmarkImportUseCase {
    @FunctionalInterface public interface Pause { void sleep(long millis) throws InterruptedException; }
    private final BooleanSupplier enabled;
    private final String policy;
    private final BookmarkAcquisition acquisition;
    private final BookmarkTokens tokens;
    private final NeutralPlaceAccessUseCase access;
    private final NaverMapPlaceSearchUseCase searches;
    private final NaverSelectionProofUseCase proofs;
    private final Clock clock;
    private final LongSupplier nanos;
    private final Pause pause;
    private final BookmarkImportTelemetry telemetry;
    private final BookmarkDirectSaveAdmission directSave;
    private final boolean localPreparation;
    public NaverBookmarkImportService(BooleanSupplier enabled, String policy, BookmarkAcquisition acquisition,
            BookmarkTokens tokens, NeutralPlaceAccessUseCase access, NaverMapPlaceSearchUseCase searches,
            NaverSelectionProofUseCase proofs, Clock clock, LongSupplier nanos, Pause pause) {
        this(enabled, policy, acquisition, tokens, access, searches, proofs, clock, nanos, pause, BookmarkImportTelemetry.noop());
    }
    public NaverBookmarkImportService(BooleanSupplier enabled, String policy, BookmarkAcquisition acquisition,
            BookmarkTokens tokens, NeutralPlaceAccessUseCase access, NaverMapPlaceSearchUseCase searches,
            NaverSelectionProofUseCase proofs, Clock clock, LongSupplier nanos, Pause pause, BookmarkImportTelemetry telemetry) {
        this(enabled, policy, acquisition, tokens, access, searches, proofs, clock, nanos, pause, telemetry,
                (revision, deadline) -> false);
    }

    public NaverBookmarkImportService(BooleanSupplier enabled, String policy, BookmarkAcquisition acquisition,
            BookmarkTokens tokens, NeutralPlaceAccessUseCase access, NaverMapPlaceSearchUseCase searches,
            NaverSelectionProofUseCase proofs, Clock clock, LongSupplier nanos, Pause pause,
            BookmarkImportTelemetry telemetry, BookmarkDirectSaveAdmission directSave) {
        this(enabled, policy, acquisition, tokens, access, searches, proofs, clock, nanos, pause, telemetry, directSave, false);
    }

    public NaverBookmarkImportService(BooleanSupplier enabled, String policy, BookmarkAcquisition acquisition,
            BookmarkTokens tokens, NeutralPlaceAccessUseCase access, NaverMapPlaceSearchUseCase searches,
            NaverSelectionProofUseCase proofs, Clock clock, LongSupplier nanos, Pause pause,
            BookmarkImportTelemetry telemetry, BookmarkDirectSaveAdmission directSave, boolean localPreparation) {
        this.enabled = enabled; this.policy = policy; this.acquisition = acquisition; this.tokens = tokens;
        this.access = access; this.searches = searches; this.proofs = proofs; this.clock = clock; this.nanos = nanos; this.pause = pause;
        this.telemetry = BookmarkImportTelemetry.safe(telemetry);
        this.directSave = Objects.requireNonNull(directSave);
        this.localPreparation = localPreparation;
    }
    public Preview preview(UUID owner, String url, long deadline, BooleanSupplier cancelled) {
        long start = nanos.getAsLong();
        var outcome = BookmarkImportTelemetry.Outcome.ERROR;
        BookmarkImportTelemetry.Reason reason = null; int rows = 0;
        try {
            var result = acquire(owner, url, deadline, cancelled);
            outcome = BookmarkImportTelemetry.Outcome.valueOf(result.completeness().name()); rows = result.collectedCount();
            reason = result.reason() == null ? null : BookmarkImportTelemetry.Reason.valueOf(result.reason().name());
            return result;
        } catch (Rejected failure) {
            outcome = BookmarkImportTelemetry.Outcome.REJECTED; reason = BookmarkImportTelemetry.Reason.valueOf(failure.code().name()); throw failure;
        } finally {
            telemetry.finished(BookmarkImportTelemetry.Stage.ACQUISITION, outcome, reason, nanos.getAsLong() - start, rows);
        }
    }
    private Preview acquire(UUID owner, String url, long deadline, BooleanSupplier cancelled) {
        gate(owner); BookmarkTarget target;
        try { target = BookmarkTarget.parse(url); }
        catch (BookmarkTarget.Invalid invalid) { throw new Rejected(invalid.unsupported() ? Code.UNSUPPORTED_SOURCE : Code.INVALID_URL); }
        UUID epoch = access.state(owner).dataEpoch();
        Instant observed = clock.instant(), expires = observed.plusSeconds(1800);
        var run = new Run(owner, epoch, Math.min(deadline, nanos.getAsLong() + 120_000_000_000L), cancelled);
        String share;
        try { share = acquisition.shareId(target, run.deadline, run::check); }
        catch (BookmarkAcquisition.Failed failure) { throw map(failure); }
        var rows = new ArrayList<BookmarkSource.Row>();
        var ids = new HashSet<String>();
        BookmarkSource.Page first = null;
        CoverageReason reason = null;
        SelectionScope scope = SelectionScope.COMPLETE_LIST;
        try {
            first = run.page(share, 0);
            if (first.count() != null && first.count() > 1000) throw new Rejected(Code.LIST_LIMIT_EXCEEDED);
            expectedBound(first,0);
            collect(first, rows, ids);
            if (first.count() == null) { reason = CoverageReason.COUNT_UNVERIFIED; scope = SelectionScope.OBSERVED_ROWS; }
            else {
                if (first.rows().size() != Math.min(20, first.count())) throw new ShortPage();
                for (int start = 20; start < first.count(); start += 20) {
                    var page = run.page(share, start);
                    same(first, page);
                    expectedBound(page,start);
                    collect(page, rows, ids);
                    if (page.rows().size() != Math.min(20, first.count() - start)) throw new ShortPage();
                }
                var probe = run.page(share, 0);
                same(first, probe);
                expectedBound(probe,0);
                if (!first.rows().equals(probe.rows())) throw new Changed();
                if (rows.size() != first.count()) throw new ShortPage();
            }
        } catch (Changed changed) { reason = CoverageReason.SOURCE_CHANGED; scope = SelectionScope.NONE; }
        catch (ShortPage mismatch) { reason = CoverageReason.COUNT_MISMATCH; scope = SelectionScope.OBSERVED_ROWS; }
        catch (BookmarkAcquisition.Failed failure) {
            if (failure.kind() == BookmarkAcquisition.FailureKind.ACCESS_DENIED) throw map(failure);
            if (failure.kind() == BookmarkAcquisition.FailureKind.INVALID_SOURCE) {
                reason = CoverageReason.SOURCE_CHANGED; scope = SelectionScope.NONE;
            } else {
                if (first == null) throw map(failure);
                reason = CoverageReason.FETCH_INCOMPLETE; scope = SelectionScope.OBSERVED_ROWS;
            }
        }
        // A partial result cannot bypass a final current-policy/owner/epoch check.
        gate(owner);
        if (!epoch.equals(access.state(owner).dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        UUID snapshot = UUID.randomUUID();
        var complete = reason == null ? Completeness.COMPLETE : Completeness.PARTIAL;
        boolean eligible = scope != SelectionScope.NONE
                && rows.stream().anyMatch(row -> row.eligibility() == BookmarkSource.Eligibility.IMPORTABLE);
        UUID approval = eligible && localPreparation ? directSave.localApproval(policy).orElse(null) : null;
        if (eligible && localPreparation && approval == null) throw new Rejected(Code.IMPORT_ACCESS_DENIED);
        boolean direct = eligible && (localPreparation || directSave.active(policy, deadline));
        if (direct) {
            gate(owner);
            if (!epoch.equals(access.state(owner).dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        }
        var items = new ArrayList<Item>();
        for (int position = 0; position < rows.size(); position++) {
            var row = rows.get(position); UUID item = UUID.randomUUID(); String token = null;
            var eligibility = Eligibility.valueOf(row.eligibility().name());
            var itemReason = row.reason() == null ? null : ItemReason.valueOf(row.reason().name());
            if (scope != SelectionScope.NONE && eligibility == Eligibility.IMPORTABLE) {
                var claims = new BookmarkTokens.ItemClaims(direct ? 2 : 1, owner, epoch, snapshot, item,
                        row.name(), row.address(), complete, scope, reason, first.count(), rows.size(), policy,
                        direct ? BookmarkTokens.DirectItemClaims.MATCHER : "bookmark-import-match.v1", observed, expires);
                if (!direct) token = tokens.issue(claims);
                else {
                    var place = NaverBookmarkPlace.from(row);
                    if (place.isPresent()) {
                        var itemClaims = new BookmarkTokens.DirectItemClaims(claims, place.orElseThrow());
                        token = localPreparation ? tokens.issueLocal(new BookmarkTokens.LocalItemClaims(itemClaims, approval))
                                : tokens.issueDirect(itemClaims);
                    }
                    else {
                        eligibility = Eligibility.NEEDS_CHECK;
                        itemReason = ItemReason.FIELD_UNVERIFIED;
                    }
                }
            }
            items.add(new Item(item, position, row.name(), row.address(), eligibility, itemReason, token));
        }
        return new Preview("naver-bookmark-import.v1", snapshot, observed, expires,
                first == null ? null : first.title(), first == null ? null : first.count(), rows.size(), complete, scope, reason, items);
    }
    public Resolution resolve(UUID owner, String token, long deadline, BooleanSupplier cancelled) {
        long start = nanos.getAsLong();
        var stage = BookmarkImportTelemetry.Stage.LOCAL_PREPARATION;
        var outcome = BookmarkImportTelemetry.Outcome.ERROR;
        BookmarkImportTelemetry.Reason reason = null;
        try {
            gate(owner);
            var local = tokens.openLocal(owner, token, deadline);
            var direct = local.isEmpty() ? tokens.openDirect(owner, token, deadline)
                    : Optional.<BookmarkTokens.DirectItemClaims>empty();
            if (direct.isPresent()) stage = BookmarkImportTelemetry.Stage.DIRECT_PREPARATION;
            var result = local.isPresent() ? prepareLocal(owner, local.orElseThrow(), deadline, cancelled)
                    : direct.isPresent() ? prepareDirect(owner, direct.orElseThrow(), deadline, cancelled)
                    : prepare(owner, token, deadline, cancelled);
            outcome = BookmarkImportTelemetry.Outcome.valueOf(result.state().name());
            reason = result.reason() == null ? null : BookmarkImportTelemetry.Reason.valueOf(result.reason().name());
            return result;
        } catch (Rejected failure) {
            outcome = BookmarkImportTelemetry.Outcome.REJECTED; reason = BookmarkImportTelemetry.Reason.valueOf(failure.code().name()); throw failure;
        } finally {
            telemetry.finished(stage, outcome, reason, nanos.getAsLong() - start, 0);
        }
    }
    private Resolution prepareDirect(UUID owner, BookmarkTokens.DirectItemClaims item, long deadline, BooleanSupplier cancelled) {
        resolveActive(deadline, cancelled);
        if (!item.snapshot().epoch().equals(access.state(owner).dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        if (!directSave.active(item.snapshot().policyRevision(), deadline)) throw new Rejected(Code.IMPORT_ACCESS_DENIED);
        gate(owner);
        resolveActive(deadline, cancelled);
        if (!item.snapshot().epoch().equals(access.state(owner).dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        return tokens.prepareDirect(item);
    }
    private Resolution prepare(UUID owner, String token, long deadline, BooleanSupplier cancelled) {
        var item = tokens.open(owner, token, deadline);
        if (!item.epoch().equals(access.state(owner).dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        resolveActive(deadline,cancelled);
        String query = item.name() + " " + item.address();
        if (query.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 512)
            return needsCheck();
        var result = searches.search(new NaverMapPlaceSearchUseCase.Command(owner, query, deadline, cancelled));
        if (result instanceof NaverMapPlaceSearchUseCase.Rejected failure) {
            throw new Rejected(failure.code() == NaverMapPlaceSearchUseCase.Code.SEARCH_CONCURRENCY_LIMITED
                    || failure.userQuota() ? Code.RATE_LIMITED : Code.PROVIDER_UNAVAILABLE, failure.retryAfterSeconds());
        }
        if (!(result instanceof NaverMapPlaceSearchUseCase.Response response)) throw new Rejected(Code.PROVIDER_UNAVAILABLE);
        resolveActive(deadline,cancelled);
        if (!item.epoch().equals(response.dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        var matches = response.results().stream().filter(NaverPlaceCandidate.class::isInstance)
                .map(NaverPlaceCandidate.class::cast).filter(candidate -> matches(item, candidate)).toList();
        if (matches.size() != 1) return needsCheck();
        var selected = matches.getFirst();
        var proof = proofs.compose(new NaverSelectionProofUseCase.Command(owner,
                new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MAP_SEARCH, response.searchId(), 0),
                null, response.selectionProof(), null, List.of(),
                List.of(new NaverSelectionProofUseCase.Input(selected.candidateId(), null, null, null, null)), deadline));
        Instant expires = item.expiresAt().isBefore(proof.expiresAt()) ? item.expiresAt() : proof.expiresAt();
        gate(owner);
        resolveActive(deadline,cancelled);
        return new Resolution(ResolutionState.READY, null,
                new MapSaveRequest(proof.saveProof(), List.of(selected.candidateId()), List.of()),
                tokens.authorize(item, selected.candidateId(), proof.saveProof(), expires), item.epoch(), expires);
    }
    private Resolution prepareLocal(UUID owner, BookmarkTokens.LocalItemClaims local, long deadline, BooleanSupplier cancelled) {
        var item = local.source().snapshot();
        resolveActive(deadline, cancelled);
        if (!item.epoch().equals(access.state(owner).dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        String query;
        try { query = NaverNamedQueryPlan.sourceEntry(item.name(), item.address(), null).query(); }
        catch (IllegalArgumentException invalid) { return needsCheck(); }
        var result = searches.searchBookmark(new NaverMapPlaceSearchUseCase.Command(owner, query, deadline, cancelled),
                () -> directSave.localApproval(item.policyRevision()).filter(local.approvalId()::equals).isPresent()
                        && item.epoch().equals(access.state(owner).dataEpoch()),
                candidate -> BookmarkLocalCandidateSelection.rank(local.source().place(), candidate));
        gate(owner);
        if (directSave.localApproval(item.policyRevision()).filter(local.approvalId()::equals).isEmpty())
            throw new Rejected(Code.IMPORT_ACCESS_DENIED);
        if (result instanceof NaverMapPlaceSearchUseCase.Rejected failure) {
            throw new Rejected(failure.code() == NaverMapPlaceSearchUseCase.Code.SEARCH_CONCURRENCY_LIMITED
                    || failure.userQuota() ? Code.RATE_LIMITED : Code.PROVIDER_UNAVAILABLE, failure.retryAfterSeconds());
        }
        if (result instanceof NaverMapPlaceSearchUseCase.ProviderRejected failure
                && failure.problem().diagnostic().code() == PlaceProviderDiagnostic.Code.QUOTA_REJECTED)
            throw new Rejected(Code.RATE_LIMITED, 60);
        if (!(result instanceof NaverMapPlaceSearchUseCase.Response response)) throw new Rejected(Code.PROVIDER_UNAVAILABLE);
        resolveActive(deadline, cancelled);
        if (!item.epoch().equals(response.dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
        if (response.results().size() != 1 || !(response.results().getFirst() instanceof NaverPlaceCandidate selected)
                || selected.identitySelection() == NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW) return needsCheck();
        var proof = proofs.compose(new NaverSelectionProofUseCase.Command(owner,
                new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MAP_SEARCH, response.searchId(), 0),
                null, response.selectionProof(), null, List.of(),
                List.of(new NaverSelectionProofUseCase.Input(selected.candidateId(), null, null, null, null)), deadline));
        var expires = item.expiresAt().isBefore(proof.expiresAt()) ? item.expiresAt() : proof.expiresAt();
        resolveActive(deadline, cancelled);
        String saveProof = tokens.wrapLocalProof(proof.saveProof());
        return new Resolution(ResolutionState.READY, null,
                new MapSaveRequest(saveProof, List.of(selected.candidateId()), List.of()),
                tokens.authorizeLocal(local, selected.candidateId(), saveProof, expires), item.epoch(), expires);
    }

    private static boolean matches(BookmarkTokens.ItemClaims item, NaverPlaceCandidate c) {
        return c.evidenceKind() == NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL
                && c.identitySelection() != NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW
                && c.regionMatch() != NaverPlaceCandidate.Match.CONFLICTED
                && c.floorUnitMatch().floor() != NaverPlaceCandidate.Match.CONFLICTED
                && c.floorUnitMatch().unit() != NaverPlaceCandidate.Match.CONFLICTED
                && BookmarkText.normalize(item.name()).equals(BookmarkText.normalize(c.name()))
                && (BookmarkText.normalize(item.address()).equals(BookmarkText.normalize(c.roadAddress()))
                || BookmarkText.normalize(item.address()).equals(BookmarkText.normalize(c.lotAddress())));
    }
    private static Resolution needsCheck() { return new Resolution(ResolutionState.NEEDS_CHECK, ItemReason.NO_UNIQUE_MATCH, null, null, null, null); }
    private void resolveActive(long deadline,BooleanSupplier cancelled){if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted()||deadline<=nanos.getAsLong())throw new Rejected(Code.PROVIDER_UNAVAILABLE);}
    private void gate(UUID owner) {
        if (owner == null || !enabled.getAsBoolean() || !tokens.available()) throw new Rejected(Code.IMPORT_DISABLED);
        var state = access.state(owner);
        if (!state.producerEnabled() || state.rightsPurged()) throw new Rejected(Code.IMPORT_ACCESS_DENIED);
    }
    private static void same(BookmarkSource.Page first, BookmarkSource.Page next) {
        if (!Objects.equals(first.count(), next.count()) || !Objects.equals(first.marker(), next.marker())) throw new Changed();
    }
    private static void expectedBound(BookmarkSource.Page page,int start){
        if(page.rows().size()>20||page.count()!=null&&page.rows().size()>Math.max(0,Math.min(20,page.count()-start)))throw new Changed();
    }
    private static void collect(BookmarkSource.Page page, List<BookmarkSource.Row> rows, Set<String> ids) {
        // Validate the whole page before appending any of it.
        var pageIds = new HashSet<String>();
        for (var row : page.rows()) if (!pageIds.add(row.bookmarkId()) || ids.contains(row.bookmarkId())) throw new Changed();
        if (rows.size() + page.rows().size() > 1000) throw new Rejected(Code.LIST_LIMIT_EXCEEDED);
        rows.addAll(page.rows()); ids.addAll(pageIds);
    }
    private static Rejected map(BookmarkAcquisition.Failed failure) {
        return new Rejected(switch (failure.kind()) {
            case ACCESS_DENIED -> Code.IMPORT_ACCESS_DENIED;
            case RATE_LIMITED -> Code.RATE_LIMITED;
            case INVALID_SOURCE -> Code.UNSUPPORTED_SOURCE;
            default -> Code.PROVIDER_UNAVAILABLE;
        }, failure.retryAfterSeconds());
    }
    private static final class Changed extends RuntimeException { }
    private static final class ShortPage extends RuntimeException { }
    private final class Run {
        final UUID owner, epoch; final long deadline; final BooleanSupplier cancelled;
        int attempts, bytes; boolean sent;
        Run(UUID owner, UUID epoch, long deadline, BooleanSupplier cancelled) {
            this.owner = owner; this.epoch = epoch; this.deadline = deadline; this.cancelled = cancelled;
        }
        void check() {
            gate(owner);
            if (!epoch.equals(access.state(owner).dataEpoch())) throw new Rejected(Code.EPOCH_CHANGED);
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted() || deadline - nanos.getAsLong() <= 0)
                throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.RETRYABLE);
        }
        void waitFor(long millis) {
            check();
            if (deadline - nanos.getAsLong() <= millis * 1_000_000L)
                throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.RETRYABLE);
            try { pause.sleep(millis); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.RETRYABLE); }
            check();
        }
        BookmarkSource.Page page(String share, int start) {
            if (sent) waitFor(2000);
            for (int retry = 0; ; retry++) {
                check();
                if (++attempts > 153 || bytes >= 16 * 1_048_576-1) throw new BookmarkAcquisition.Failed(BookmarkAcquisition.FailureKind.TOO_LARGE);
                int cap=Math.min(1_048_576,16*1_048_576-bytes-1);
                sent = true;
                try {
                    var page = acquisition.page(share, start, cap, deadline, this::check);
                    bytes += page.decodedBytes(); return page;
                } catch (BookmarkAcquisition.Failed failure) {
                    // Charge the reserved upper bound, including the oversize sentinel. A timed-out
                    // physical request can finish later; discarded/invalid bytes never get a free retry.
                    bytes+=cap+1;
                    if (retry >= 2 || failure.kind() != BookmarkAcquisition.FailureKind.RETRYABLE
                            && failure.kind() != BookmarkAcquisition.FailureKind.RATE_LIMITED) throw failure;
                    waitFor(Math.max((retry + 1) * 2000L, failure.retryAfterSeconds() * 1000L));
                    telemetry.retry(failure.kind());
                }
            }
        }
    }
}
