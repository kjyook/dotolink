package com.pinpop.petcompanion.application.service;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase;
import com.pinpop.petcompanion.application.port.out.PetInterpretationMetrics;
import com.pinpop.petcompanion.application.port.out.PetInterpretationMetrics.Outcome;
import com.pinpop.petcompanion.application.port.out.PetInterpretationMetrics.Reason;
import com.pinpop.petcompanion.domain.PetQuestionText;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Pet AI interpretation (R3–R5, R7, R9). Gate → decode → model readiness → coordinator lease (all before money) →
 * Tx A reserve → hourly provider budget → dispatch CAS → one model call → Tx B settle. Once charged, every failure
 * answers 200 REFUNDED. Without a ledger bean or with any flag off the gate answers 503 and touches no database.
 */
public final class PetInterpretationService implements PetInterpretationUseCase {
    /** Server deadline: Tx A ≤ 2 s, model ≤ 8 s, Tx B ≤ 2 s. */
    public static final Duration DEADLINE = Duration.ofSeconds(12);
    static final Duration ADMISSION_WAIT = Duration.ofSeconds(2);
    static final Duration SETTLE_RESERVE = Duration.ofSeconds(2);

    /** The three server flags of R7; the ledger bean and its {@code ready()} and model readiness are checked per request. */
    public record Settings(boolean myHomeEnabled, boolean petInterpretationEnabled, boolean paidExtractionEnabled) {
        boolean open() { return myHomeEnabled && petInterpretationEnabled && paidExtractionEnabled; }
    }

    private final Settings settings;
    private final Supplier<PetAcornUseCase> acorns;
    private final Supplier<CheckModelInferenceReadinessUseCase> readiness;
    private final Supplier<ProviderConcurrencyCoordinator> coordinators;
    private final Supplier<PaidProviderBudgetReservation> budgets;
    private final PetIntentInterpreter interpreter;
    private final PetInterpretationMetrics metrics;
    private final LongSupplier nanoTime;

    public PetInterpretationService(Settings settings, Supplier<PetAcornUseCase> acorns,
            Supplier<CheckModelInferenceReadinessUseCase> readiness, Supplier<ProviderConcurrencyCoordinator> coordinators,
            Supplier<PaidProviderBudgetReservation> budgets, PetIntentInterpreter interpreter, PetInterpretationMetrics metrics,
            LongSupplier nanoTime) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.acorns = Objects.requireNonNull(acorns, "acorns");
        this.readiness = Objects.requireNonNull(readiness, "readiness");
        this.coordinators = Objects.requireNonNull(coordinators, "coordinators");
        this.budgets = Objects.requireNonNull(budgets, "budgets");
        this.interpreter = interpreter;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    @Override
    public byte[] quota(UUID owner, Precheck precheck) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(precheck, "precheck");
        var gate = open();
        precheck.check();
        try {
            return PetWire.quota(gate.acorns().quota(owner));
        } catch (PetAcornUseCase.Rejected rejected) {
            throw mapped(rejected);
        } catch (RuntimeException unavailable) {
            throw new Rejected(Code.PET_UNAVAILABLE);
        }
    }

    @Override
    public byte[] interpret(UUID owner, RequestReader reader) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(reader, "reader");
        long started = nanoTime.getAsLong();
        try {
            return run(owner, reader, started);
        } catch (Rejected rejected) {
            metrics.record(Outcome.REJECTED, Reason.valueOf(rejected.code().name()), nanoTime.getAsLong() - started);
            throw rejected;
        }
    }

    private byte[] run(UUID owner, RequestReader reader, long started) {
        long deadline = started + DEADLINE.toNanos();
        var gate = open();
        Request request = Objects.requireNonNull(reader.read(), "request");
        String text = PetQuestionText.normalize(request.text()).orElseThrow(() -> new Rejected(Code.INVALID_REQUEST));
        var coordinator = coordinators.get();
        if (coordinator == null || interpreter == null) throw new Rejected(Code.PET_UNAVAILABLE);
        AdmissionResult admitted;
        try {
            admitted = coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PET_INTERPRETATION, deadline,
                Thread.currentThread()::isInterrupted, RequestAdmissionCommand.CallBudgetPolicy.LEGACY,
                Math.min(deadline, started + ADMISSION_WAIT.toNanos())));
        } catch (RuntimeException unavailable) {
            throw new Rejected(Code.PET_UNAVAILABLE);
        }
        if (!(admitted instanceof AdmissionResult.Granted granted)) throw new Rejected(Code.PET_UNAVAILABLE);
        try (AdmissionLease lease = granted.lease()) {
            return charged(owner, request.requestId(), text, gate, lease, deadline, started);
        }
    }

    private byte[] charged(UUID owner, UUID requestId, String text, Gate gate, AdmissionLease lease, long deadline, long started) {
        PetAcornUseCase.Reservation reservation;
        try {
            reservation = gate.acorns().reserve(new PetAcornUseCase.Reserve(owner, requestId, sha256(text), PetInterpretationService::expired));
        } catch (PetAcornUseCase.Rejected rejected) {
            throw mapped(rejected);
        } catch (RuntimeException unavailable) {
            throw new Rejected(Code.PET_UNAVAILABLE);
        }
        if (reservation instanceof PetAcornUseCase.Reservation.Replayed replayed) return replayed.terminalBody();

        if (!budgetAccepted()) return refund(gate, owner, requestId, PetAcornUseCase.RefundReason.UNAVAILABLE, started);

        var casPassed = new AtomicBoolean();
        Duration budget = Duration.ofNanos(deadline - SETTLE_RESERVE.toNanos() - nanoTime.getAsLong());
        PetIntentInterpreter.Result result;
        try {
            result = interpreter.interpret(text, gate.model(), lease, budget, () -> {
                try {
                    boolean allowed = gate.acorns().markDispatched(owner, requestId);
                    if (allowed) casPassed.set(true);
                    return allowed;
                } catch (RuntimeException unavailable) {
                    return false;
                }
            });
        } catch (RuntimeException failure) {
            result = new PetIntentInterpreter.Result.Failed(false);
        }
        if (result instanceof PetIntentInterpreter.Result.Understood understood) {
            byte[] body = settle(gate, new PetAcornUseCase.Settle(owner, requestId, PetAcornUseCase.Outcome.ANSWERED, null,
                settled -> PetWire.interpretation(own(settled, requestId), understood.intent(), understood.slots())));
            metrics.record(Outcome.CHARGED, Reason.NONE, nanoTime.getAsLong() - started);
            return body;
        }
        PetAcornUseCase.RefundReason reason = !casPassed.get() ? PetAcornUseCase.RefundReason.UNAVAILABLE
            : result instanceof PetIntentInterpreter.Result.NotUnderstood ? PetAcornUseCase.RefundReason.NOT_UNDERSTOOD
            : ((PetIntentInterpreter.Result.Failed) result).timedOut() ? PetAcornUseCase.RefundReason.MODEL_TIMEOUT
            : PetAcornUseCase.RefundReason.MODEL_FAILED;
        return refund(gate, owner, requestId, reason, started);
    }

    private byte[] refund(Gate gate, UUID owner, UUID requestId, PetAcornUseCase.RefundReason reason, long started) {
        byte[] body = settle(gate, new PetAcornUseCase.Settle(owner, requestId, PetAcornUseCase.Outcome.REFUNDED, reason,
            settled -> PetWire.interpretation(own(settled, requestId), null, null)));
        metrics.record(Outcome.REFUNDED, Reason.valueOf(reason.name()), nanoTime.getAsLong() - started);
        return body;
    }

    /** Tx B failure leaves the RESERVED row to expire and be refunded; the client re-checks with the same request id. */
    private static byte[] settle(Gate gate, PetAcornUseCase.Settle command) {
        try {
            return gate.acorns().settle(command);
        } catch (RuntimeException unavailable) {
            throw new Rejected(Code.PET_UNAVAILABLE);
        }
    }

    private boolean budgetAccepted() {
        try {
            var budget = budgets.get();
            return budget != null && budget.reserve(PaidExtractionOperation.PET_INTERPRETATION).accepted();
        } catch (RuntimeException rejected) {
            return false;
        }
    }

    /** R7: flags, then ledger bean presence (no database access before this), model readiness, then ledger readiness. */
    private Gate open() {
        if (!settings.open()) throw new Rejected(Code.PET_UNAVAILABLE);
        PetAcornUseCase acorn;
        try {
            acorn = acorns.get();
        } catch (RuntimeException absent) {
            acorn = null;
        }
        if (acorn == null) throw new Rejected(Code.PET_UNAVAILABLE);
        ModelInferenceSession session;
        try {
            var check = readiness.get();
            session = check != null && check.check() instanceof ModelInferenceReadiness.Ready ready ? ready.session() : null;
        } catch (RuntimeException notReady) {
            session = null;
        }
        if (session == null) throw new Rejected(Code.PET_UNAVAILABLE);
        boolean ready;
        try {
            ready = acorn.ready();
        } catch (RuntimeException notReady) {
            ready = false;
        }
        if (!ready) throw new Rejected(Code.PET_UNAVAILABLE);
        return new Gate(acorn, session);
    }

    private record Gate(PetAcornUseCase acorns, ModelInferenceSession model) { }

    private static PetAcornUseCase.Settled own(PetAcornUseCase.Settled settled, UUID requestId) {
        if (!settled.requestId().equals(requestId)) throw new IllegalStateException("settlement for another request");
        return settled;
    }

    /** Renders a reservation that Tx A expired and refunded after 30 seconds without a settlement. */
    static byte[] expired(PetAcornUseCase.Settled settled) {
        if (settled.refundReason() != PetAcornUseCase.RefundReason.EXPIRED) throw new IllegalStateException("only expiry is rendered by Tx A");
        return PetWire.interpretation(settled, null, null);
    }

    private static Rejected mapped(PetAcornUseCase.Rejected rejected) {
        return switch (rejected.code()) {
            case QUESTION_IN_PROGRESS -> new Rejected(Code.QUESTION_IN_PROGRESS);
            case IDEMPOTENCY_KEY_REUSED -> new Rejected(Code.IDEMPOTENCY_KEY_REUSED);
            case ACTIVITY_SYNC_PENDING -> new Rejected(Code.ACTIVITY_SYNC_PENDING);
            case PET_DAILY_LIMIT -> kstMidnight(rejected.resetsAt()) ? new Rejected(Code.PET_DAILY_LIMIT, -1, rejected.resetsAt())
                : new Rejected(Code.PET_UNAVAILABLE);
            case INSUFFICIENT_ACORNS -> new Rejected(Code.INSUFFICIENT_ACORNS, rejected.balance(), null);
            case BALANCE_LIMIT -> new Rejected(Code.BALANCE_LIMIT);
            case ACCOUNT_INACTIVE -> new Rejected(Code.PET_UNAVAILABLE);
        };
    }

    private static boolean kstMidnight(java.time.Instant resetsAt) {
        return resetsAt != null && resetsAt.equals(PetWire.resetsAt(resetsAt.atZone(java.time.ZoneOffset.UTC).toLocalDate()));
    }

    static byte[] sha256(String normalized) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
