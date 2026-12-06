package com.pinpop.placeresolution.application.service;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.NaverDiscoveryMode;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.function.BooleanSupplier;

public final class BookmarkLocalLookupService implements LookupBookmarkLocalPlace {
    private final ProviderConcurrencyCoordinator concurrency;
    private final NaverDiscoveryDispatcher dispatcher;
    private final Clock clock;

    public BookmarkLocalLookupService(ProviderConcurrencyCoordinator concurrency, NaverDiscoveryDispatcher dispatcher, Clock clock) {
        this.concurrency = concurrency;
        this.dispatcher = dispatcher;
        this.clock = clock;
    }

    @Override public Result lookup(Query target, BooleanSupplier beforeDispatch) {
        var tuple = NaverPublicPlaceIdentity.fromProjection(target.name(), target.roadAddress(), target.lotAddress());
        var kind = PlaceDiscovery.Kind.NAMED_SEARCH;
        String query = tuple.title() + " " + tuple.fullAddress();
        if (query.getBytes(StandardCharsets.UTF_8).length > 512) return new Result(Outcome.NO_MATCH);
        if (!dispatcher.configured(kind)) return new Result(Outcome.DEFER);
        long start = System.nanoTime();
        long deadline = start + kind.budget().toNanos();
        var admitted = concurrency.acquireRequest(new RequestAdmissionCommand(ProviderRoute.MANUAL_PLACE_SEARCH,
                deadline, () -> Thread.currentThread().isInterrupted(), RequestAdmissionCommand.CallBudgetPolicy.LEGACY,
                start + Duration.ofMillis(100).toNanos()));
        if (!(admitted instanceof AdmissionResult.Granted granted)) return new Result(Outcome.DEFER);
        try (var request = granted.lease()) {
            concurrency.activateNaverDiscovery(request, NaverDiscoveryMode.MANUAL);
            var observedAt = clock.instant();
            var result = dispatcher.dispatch(request, kind, query, null, deadline,
                    () -> Thread.currentThread().isInterrupted(), beforeDispatch);
            if (result instanceof PlaceDiscovery.Delivered delivered) {
                if (delivered.observedCount() >= 5 || delivered.totalCount() > delivered.observedCount() || delivered.rejectedCount() != 0) {
                    return new Result(Outcome.AMBIGUOUS);
                }
                var exact = delivered.places().stream().filter(place -> matches(tuple, place)).toList();
                if (exact.isEmpty()) return new Result(Outcome.NO_MATCH);
                if (exact.size() != 1) return new Result(Outcome.AMBIGUOUS);
                var place = exact.getFirst();
                if (place.listingId() != null && !place.listingId().equals(target.bookmarkSid())) return new Result(Outcome.AMBIGUOUS);
                return new Result(Outcome.MATCH, NaverCandidateFactory.observation(place, NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL, observedAt));
            }
            if (result instanceof PlaceDiscovery.Failed failure) {
                return new Result(switch (failure.diagnostic().code()) {
                    case TRANSPORT_ERROR, TRANSPORT_TIMEOUT, UNKNOWN_UPSTREAM_ERROR -> Outcome.UNKNOWN;
                    case QUOTA_REJECTED -> Outcome.QUOTA;
                    case RATE_LIMITED, THROTTLED -> Outcome.RETRY;
                    default -> failure.diagnostic().retryable() ? Outcome.RETRY : Outcome.FAILED;
                });
            }
            return new Result(Outcome.DEFER);
        } catch (NaverDiscoveryDispatcher.Rejected rejected) {
            return new Result(rejected.stoppedAfterMark() ? Outcome.NOT_SENT : Outcome.DEFER);
        }
    }

    private static boolean matches(NaverPublicPlaceIdentity.Tuple tuple, PlaceDiscovery.Place place) {
        try { return tuple.equals(NaverPublicPlaceIdentity.fromProjection(place.name(), place.roadAddress(), place.lotAddress())); }
        catch (IllegalArgumentException malformed) { return false; }
    }
}
