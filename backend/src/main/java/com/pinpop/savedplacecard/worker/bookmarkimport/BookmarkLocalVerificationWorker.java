package com.pinpop.savedplacecard.worker.bookmarkimport;

import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.AddressKind;
import com.pinpop.placeidentity.application.port.in.NaverServicePolicy;
import com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcBookmarkLocalVerification;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcBookmarkLocalVerification.Claim;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcBookmarkLocalVerification.Target;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;

/** One Local exchange per poller. No transaction spans a provider exchange. */
public final class BookmarkLocalVerificationWorker {
    private static final UUID START = new UUID(0, 0);
    private static final int CAPACITY_DELAY_SECONDS = 30;
    private final JdbcBookmarkLocalVerification requests;
    private final NeutralPlaceTransactions transactions;
    private final LookupBookmarkLocalPlace lookup;
    private final Supplier<PaidProviderBudgetReservation> budgets;
    private final EnrichmentIntentService intents;
    private final MeterRegistry metrics;
    private UUID afterCard = START;
    private UUID lastOwner = START;

    public BookmarkLocalVerificationWorker(JdbcBookmarkLocalVerification requests, NeutralPlaceTransactions transactions,
            LookupBookmarkLocalPlace lookup, Supplier<PaidProviderBudgetReservation> budgets,
            EnrichmentIntentService intents, MeterRegistry metrics) {
        this.requests = requests;
        this.transactions = transactions;
        this.lookup = lookup;
        this.budgets = budgets;
        this.intents = intents;
        this.metrics = metrics;
    }

    public AutoCloseable start() {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("bookmark-local-verification").factory());
        executor.scheduleWithFixedDelay(() -> {
            try { tick(); }
            catch (RuntimeException unavailable) {
                observe("tick_unavailable");
                LoggerFactory.getLogger(BookmarkLocalVerificationWorker.class).warn("Bookmark Local verification tick unavailable");
            }
        }, 5, 5, TimeUnit.SECONDS);
        return executor::shutdownNow;
    }

    public void tick() {
        if (!read(requests::enabled)) return;
        afterCard = write(() -> requests.discover(afterCard));
        var claimed = write(() -> {
            requests.recoverExpired().stream().filter("UNKNOWN"::equals).forEach(this::observe);
            return requests.claim(lastOwner);
        });
        if (claimed.isEmpty()) return;
        var claim = claimed.orElseThrow();
        lastOwner = claim.owner();
        try {
            if (claim.local() != null) {
                write(() -> {
                    var local = requests.localForEnrichment(claim).orElse(null);
                    if (local != null) enqueue(claim, claim.local(), local.right(), local.observationDigest());
                    else finish(claim, "BLOCKED", null, 0);
                    return null;
                });
                return;
            }
            var target = write(() -> prepare(claim));
            if (target != null) verify(claim, target);
        } catch (NeutralPlaceAccessUseCase.Rejected denied) {
            boolean temporarilyUnavailable = denied.code() == NeutralPlaceAccessUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE
                    || denied.code() == NeutralPlaceAccessUseCase.Code.PLACE_PRODUCER_UNAVAILABLE;
            String state = !temporarilyUnavailable ? "BLOCKED" : claim.local() == null ? "DEFER" : "LOCAL_CONFIRMED";
            write(() -> finish(claim, state, null, CAPACITY_DELAY_SECONDS));
        } catch (NeutralPlacePersistenceStore.Rejected rejected) {
            if (rejected.code() != NeutralPlacePersistenceStore.Code.IDENTITY_CONFLICT) throw rejected;
            write(() -> finish(claim, "AMBIGUOUS", null, 0));
        }
    }

    private Target prepare(Claim claim) {
        var target = requests.target(claim, false).orElse(null);
        if (target == null) {
            finish(claim, "BLOCKED", null, 0);
            return null;
        }
        if (applyReusable(claim, target)) return null;
        requests.authorizeLocalLookup(claim);
        return target;
    }

    private boolean applyReusable(Claim claim, Target target) {
        var local = requests.reusable(claim, target).orElse(null);
        if (local == null) return false;
        var observation = requests.apply(claim, local);
        enqueue(claim, observation, local.right(), local.observation().observationDigest());
        observe("reused");
        return true;
    }

    private void verify(Claim claim, Target target) {
        var budget = budgets.get();
        if (budget == null) {
            write(() -> finish(claim, "DEFER", null, CAPACITY_DELAY_SECONDS));
            return;
        }
        var dispatch = new Dispatch();
        var tuple = target.tuple();
        boolean road = tuple.addressKind() == AddressKind.ROAD;
        var query = new LookupBookmarkLocalPlace.Query(tuple.title(), road ? tuple.fullAddress() : null,
                road ? null : tuple.fullAddress(), target.sid());
        var result = lookup.lookup(query, () -> write(() -> {
            if (requests.target(claim, false).filter(target::equals).isEmpty()) {
                dispatch.blocked = true;
                return false;
            }
            if (applyReusable(claim, target)) {
                dispatch.reused = true;
                return false;
            }
            requests.authorizeLocalLookup(claim);
            // NAVER_MANUAL is the existing one-Local-unit reservation, with zero geocodes.
            var reservation = budget.reserve(PaidExtractionOperation.NAVER_MANUAL);
            dispatch.budgetReset = Math.max(CAPACITY_DELAY_SECONDS, reservation.retryAfterSeconds());
            if (!reservation.accepted()) {
                dispatch.delay = dispatch.budgetReset;
                observe("budget_wait");
                return false;
            }
            dispatch.sent = requests.dispatch(claim);
            return dispatch.sent;
        }));
        if (dispatch.reused) return;
        write(() -> {
            var current = requests.target(claim, dispatch.sent).filter(target::equals);
            if (dispatch.blocked || current.isEmpty()) return finish(claim, "BLOCKED", null, 0);
            if (result.outcome() == LookupBookmarkLocalPlace.Outcome.MATCH && dispatch.sent) {
                var local = requests.publish(claim, target, result.observation());
                var observation = requests.apply(claim, local);
                enqueue(claim, observation, local.right(), local.observation().observationDigest());
                return null;
            }
            String state = switch (result.outcome()) {
                case MATCH -> "FAILED";
                case DEFER -> "DEFER";
                case UNKNOWN -> dispatch.sent ? "UNKNOWN" : "RETRY_UNSENT";
                case NOT_SENT -> dispatch.sent ? "RETRY" : "RETRY_UNSENT";
                case QUOTA -> "RETRY";
                default -> result.outcome().name();
            };
            int delay = switch (result.outcome()) {
                case RETRY -> 60;
                case UNKNOWN, NOT_SENT -> CAPACITY_DELAY_SECONDS;
                case QUOTA -> dispatch.budgetReset;
                default -> dispatch.delay;
            };
            return finish(claim, state, null, delay);
        });
    }

    private void enqueue(Claim claim, UUID local, Right right, String digest) {
        Instant deadline = NaverServicePolicy.cap(right.identityBinding(), Instant.MAX);
        boolean recorded = intents.tryRecordVerifiedBookmark(claim.owner(), claim.epoch(), claim.card(), claim.publicPlace(), digest, deadline);
        finish(claim, recorded ? "DONE" : "LOCAL_CONFIRMED", local, recorded ? 0 : CAPACITY_DELAY_SECONDS);
    }

    private Void finish(Claim claim, String state, UUID local, int delay) {
        var changed = requests.finish(claim, state, local, delay);
        if (changed.isEmpty() && local != null) throw new IllegalStateException("Bookmark verification lease ended");
        changed.ifPresent(value -> observe(state.equals("DEFER") && value.equals("WAITING") ? "capacity_wait" : value));
        return null;
    }

    private void observe(String outcome) {
        if (metrics != null) metrics.counter("pinpop.bookmark.local.verification", "outcome", outcome).increment();
    }

    private <T> T write(Supplier<T> action) {
        return transactions.write(System.nanoTime() + Duration.ofSeconds(3).toNanos(), () -> Optional.ofNullable(action.get())).orElse(null);
    }

    private <T> T read(Supplier<T> action) {
        return transactions.read(System.nanoTime() + Duration.ofSeconds(3).toNanos(), action);
    }

    private static final class Dispatch {
        boolean sent;
        boolean blocked;
        boolean reused;
        int budgetReset = 3600;
        int delay = CAPACITY_DELAY_SECONDS;
    }
}
