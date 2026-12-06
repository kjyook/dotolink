package com.pinpop.modelinference.application.service;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;
import com.pinpop.modelinference.application.port.in.ModelInvocationLatencyBucket;
import com.pinpop.modelinference.application.port.in.ModelInvocationObservation;
import com.pinpop.modelinference.application.port.in.ModelInvocationOutcome;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransport;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;

/**
 * Runs one structured prompt on the session its own readiness check approved, with one call by default
 * and a bounded, explicitly opted-in Naver source recovery. A pre-dispatch cancellation, a session this service
 * did not issue, and an outbound transport that is not composed yet all fail closed with zero
 * provider calls.
 *
 * <p>Response-schema validation belongs to the outbound adapter, which owns both the provider
 * envelope and the sanitized diagnostic codes a rejection carries, so a delivered result that
 * reaches this service already satisfies the schema its command supplied.
 */
public final class StructuredPromptService implements RunStructuredPromptUseCase {

    private static final System.Logger LOG = System.getLogger(StructuredPromptService.class.getName());

	private final Optional<ModelTransport> transport;
	private final ProviderConcurrencyCoordinator concurrency;
	private final LongSupplier nanoTime;

	public StructuredPromptService(
			Optional<ModelTransport> transport,
			ProviderConcurrencyCoordinator concurrency,
			LongSupplier nanoTime) {
		this.transport = Objects.requireNonNull(transport, "transport");
		this.concurrency = Objects.requireNonNull(concurrency, "concurrency");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
	}

	@Override
    public RunStructuredPromptResult run(RunStructuredPromptCommand command) {
        Objects.requireNonNull(command, "command");
        long started = this.nanoTime.getAsLong();
        var attempts = new java.util.ArrayList<ModelInvocationObservation.Attempt>();
        ModelTransport outbound = this.transport.orElse(null);
        if (outbound == null || !(command.session() instanceof ProviderBoundSession session))
            return localFailure(command, ModelInferenceFailureReason.MISCONFIGURED, started, attempts);
        if (cancelled(command)) return localFailure(command, ModelInferenceFailureReason.CANCELLED, started, attempts);
        boolean recovery = command.recoveryPolicy() == RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY;
        long budget = Math.min(command.remainingBudget().toNanos(),
                recovery ? Duration.ofSeconds(45).toNanos() : Long.MAX_VALUE);
        var shared=command.sharedPermitBudget();
        long parentDeadline=shared==null?command.admissionLease().deadlineNanos()
                :Math.min(command.admissionLease().deadlineNanos(),shared.stageDeadlineNanos());
        long waitDeadline=Math.min(parentDeadline,saturatedAdd(started,shared==null?budget:Duration.ofSeconds(60).toNanos()));
        StageAdmissionResult admitted = this.concurrency.acquireStage(new StageAdmissionCommand(
                command.admissionLease(), ProviderStage.GEMINI, waitDeadline, () -> cancelled(command), started));
        if (admitted instanceof StageAdmissionResult.Rejected rejected){
            if (rejected.outcome() == AdmissionOutcome.DEADLINE_EXCEEDED
                    || rejected.outcome() == AdmissionOutcome.QUEUE_FULL) {
                try {
                    LOG.log(System.Logger.Level.INFO,"provider=GEMINI route={0} stage=PERMIT event=REJECTED reason={1} http_status=0 calls=0",
                            command.admissionLease().route(), rejected.outcome());
                } catch (RuntimeException ignored) {
                    // Diagnostics cannot change permit handling or trigger a provider call.
                }
            }
            if(shared!=null&&rejected.outcome()==AdmissionOutcome.DEADLINE_EXCEEDED&&!cancelled(command))
                shared.permitWaitTimedOut().run();
            return localFailure(command, failureReason(rejected.outcome()), started, attempts);
        }
        long deadline=shared==null?waitDeadline:Math.min(parentDeadline,saturatedAdd(nanoTime.getAsLong(),budget));
        var stage = ((StageAdmissionResult.Granted) admitted).lease();
        try (stage) {
            stage.bindExecutionOwner();
            for (int ordinal = 1; ordinal <= (recovery ? 2 : 1); ordinal++) {
                if (cancelled(command) || deadline - nanoTime.getAsLong() <= 0) {
                    stage.complete("CANCELLED", "REQUEST_CANCELLED");
                    return localFailure(command, ModelInferenceFailureReason.CANCELLED, started, attempts);
                }
                final int dispatchOrdinal = ordinal;
                AtomicBoolean dispatched = new AtomicBoolean();
                ModelTransportResult result;
                try {
                    result = outbound.send(new ModelTransportRequest(session.snapshot(), command.profile().modelId(),
                            command.profile().systemInstruction(), command.profile().responseSchemaJson(),
                            command.input().text(), command.profile().maxOutputBytes(),
                            Duration.ofNanos(Math.max(1L, deadline - nanoTime.getAsLong())),
                            () -> cancelled(command),
                            (json, verdict) -> command.outputObserver().safelyObserve(json,
                                    com.pinpop.modelinference.application.port.in.ModelOutputObserver.SchemaVerdict.valueOf(verdict)),
                            java.util.Set.of("gemini-place-collection-context-v2", "gemini-place-collection-context-v3")
                                    .contains(command.profile().profileVersion()) ? command.diagnosticId() : null,
                            recovery ? ModelTransportRequest.RecoveryPolicy.NAVER_SOURCE_RECOVERY : ModelTransportRequest.RecoveryPolicy.NONE,
                            command.outputArrayLimit() == null ? null : new ModelTransportRequest.OutputArrayLimit(
                                    command.outputArrayLimit().propertyName(), command.outputArrayLimit().maxItems()),
                            () -> {
                                // Rights/cancellation checks may perform synchronous I/O. Charge that
                                // time to the original window before granting a physical dispatch.
                                if (cancelled(command) || !command.dispatchAllowed().getAsBoolean())
                                    throw new java.util.concurrent.CancellationException();
                                if(shared!=null)shared.authorizeDispatch();
                                long remaining = deadline - nanoTime.getAsLong();
                                if (remaining <= 0) throw new java.util.concurrent.CancellationException();
                                if (dispatched.get()) throw new IllegalStateException("duplicate model dispatch");
                                stage.recordDispatch(dispatchOrdinal);
                                dispatched.set(true);
                                return Duration.ofNanos(remaining);
                            }, command.profile().acceptanceSchemaJson(),
                            () -> com.pinpop.modelinference.application.port.in.ModelDispatchObserver.started(command.dispatchObserver(), dispatchOrdinal),
                            command.admissionLease().route()));
                } catch (com.pinpop.modelinference.application.port.in.SharedPermitBudget.DispatchDenied denied) {
                    stage.complete("CANCELLED", "REQUEST_CANCELLED");
                    throw denied;
                } catch (java.util.concurrent.CancellationException cancelled) {
                    if (dispatched.get()) attempts.add(unknownAttempt(ordinal, "GEMINI_TIMED_OUT"));
                    stage.complete("CANCELLED", "REQUEST_CANCELLED");
                    return localFailure(command, ModelInferenceFailureReason.CANCELLED, started, attempts);
                } catch (RuntimeException failure) {
                    // Preserve uncertainty after a dispatch. No exception body becomes a diagnostic.
                    if (dispatched.get()) attempts.add(unknownAttempt(ordinal, "UPSTREAM_UNAVAILABLE"));
                    stage.complete("FAILED", "PROVIDER_TERMINAL");
                    return localFailure(command, ModelInferenceFailureReason.TRANSPORT_FAILED, started, attempts);
                }
                if (!dispatched.get()) {
                    if (!(result instanceof ModelTransportResult.Failed failed) || !failed.reason().isPreDispatch())
                        throw new IllegalStateException("transport returned a provider outcome without recording dispatch");
                    stage.complete("FAILED", "PROVIDER_TERMINAL");
                    return localFailure(command, inferenceReason(failed.reason()), started, attempts);
                }
                if (result instanceof ModelTransportResult.Failed failed && failed.reason().isPreDispatch())
                    throw new IllegalStateException("transport lost dispatch provenance");
                attempts.add(attempt(ordinal, result));
                if (cancelled(command) || deadline - nanoTime.getAsLong() <= 0) {
                    completeCancellationOrDeadline(stage, command);
                    return localFailure(command, ModelInferenceFailureReason.TIMED_OUT, started, attempts);
                }
                if (recovery && ordinal == 1 && result instanceof ModelTransportResult.Failed failed
                        && failed.completion() == ModelTransportResult.Completion.ENDED
                        && failed.recoveryTrigger() != ModelTransportResult.RecoveryTrigger.NONE) continue;
                if (result instanceof ModelTransportResult.Succeeded succeeded) {
                    stage.complete("SUCCEEDED", "PROVIDER_TERMINAL");
                    return new RunStructuredPromptResult.Succeeded(succeeded.modelJson(),
                            observation(command.profile(), ModelInvocationOutcome.SUCCEEDED, null, attempts, elapsedNanos(started)));
                }
                var failed = (ModelTransportResult.Failed) result;
                stage.complete(stageOutcome(failed), "PROVIDER_TERMINAL");
                var reason = inferenceReason(failed.reason());
                return new RunStructuredPromptResult.Failed(reason, failed.providerReasonCode(), failed.retryable(),
                        observation(command.profile(), reason.toOutcome(), failed.providerReasonCode(), attempts, elapsedNanos(started)));
            }
            throw new IllegalStateException("model attempt bound exhausted");
        } catch (java.util.concurrent.CancellationException cancelled) {
            return localFailure(command, ModelInferenceFailureReason.CANCELLED, started, attempts);
        }
    }

    private static ModelInvocationObservation.Attempt unknownAttempt(int ordinal, String code) {
        return new ModelInvocationObservation.Attempt(ordinal, "GEMINI_TIMED_OUT".equals(code)
                ? ModelInvocationOutcome.TIMED_OUT : ModelInvocationOutcome.TRANSPORT_FAILED,
                ModelInvocationObservation.Completion.UNKNOWN, code, null, null, null, null, null);
    }

    private static ModelInvocationObservation.Attempt attempt(int ordinal, ModelTransportResult result) {
        var failed = result instanceof ModelTransportResult.Failed f ? f : null;
        var usage = failed == null ? ((ModelTransportResult.Succeeded) result).tokenUsage() : failed.tokenUsage();
        return new ModelInvocationObservation.Attempt(ordinal,
                failed == null ? ModelInvocationOutcome.SUCCEEDED : inferenceReason(failed.reason()).toOutcome(),
                failed == null || failed.completion() == ModelTransportResult.Completion.ENDED
                        ? ModelInvocationObservation.Completion.ENDED : ModelInvocationObservation.Completion.UNKNOWN,
                failed == null ? null : failed.providerReasonCode(), usage.promptTokenCount(), usage.candidatesTokenCount(),
                usage.totalTokenCount(), usage.thoughtsTokenCount(), usage.cachedContentTokenCount());
    }

    private RunStructuredPromptResult localFailure(RunStructuredPromptCommand command,
            ModelInferenceFailureReason reason, long started, java.util.List<ModelInvocationObservation.Attempt> attempts) {
        if (!attempts.isEmpty()) reason = reason == ModelInferenceFailureReason.CANCELLED
                || reason == ModelInferenceFailureReason.TIMED_OUT ? ModelInferenceFailureReason.TIMED_OUT
                : ModelInferenceFailureReason.TRANSPORT_FAILED;
        String code = attempts.isEmpty() ? null : reason == ModelInferenceFailureReason.TIMED_OUT
                ? "GEMINI_TIMED_OUT" : "UPSTREAM_UNAVAILABLE";
        return new RunStructuredPromptResult.Failed(reason, code, false,
                observation(command.profile(), reason.toOutcome(), code, attempts, elapsedNanos(started)));
    }

    private static void completeCancellationOrDeadline(
            com.pinpop.providerconcurrency.application.port.in.StageLease stage,
            RunStructuredPromptCommand command) {
        if (command.admissionLease().isCancellationRequested()) stage.complete("SHUTDOWN", "EXECUTOR_SHUTDOWN");
        else if (cancelled(command)) stage.complete("CANCELLED", "REQUEST_CANCELLED");
        else stage.complete("TIMED_OUT", "REQUEST_DEADLINE_EXCEEDED");
    }

    private static boolean cancelled(RunStructuredPromptCommand command) {
        return command.cancellation().isCancelled() || !command.admissionLease().isActive()
                || command.admissionLease().isCancellationRequested() || Thread.currentThread().isInterrupted();
    }

    private static String stageOutcome(ModelTransportResult.Failed failed) {
        return switch (failed.reason()) {
            case TIMED_OUT -> "TIMED_OUT";
            case CANCELLED -> "CANCELLED";
            case RATE_LIMITED -> "RATE_LIMITED";
            default -> "FAILED";
        };
    }

    private static ModelInferenceFailureReason inferenceReason(com.pinpop.modelinference.application.port.out.ModelTransportFailureReason reason) {
        return ModelInferenceFailureReason.valueOf(reason.name());
    }

    private static ModelInvocationObservation observation(StructuredPromptProfile profile, ModelInvocationOutcome outcome,
            String code, java.util.List<ModelInvocationObservation.Attempt> attempts, long elapsed) {
        return new ModelInvocationObservation(profile.profileId(), profile.profileVersion(), profile.modelId(),
                PromptDigests.sha256OfUtf8(profile.systemInstruction()), PromptDigests.sha256OfUtf8(profile.responseSchemaJson()),
                attempts.size(), latencyBucket(elapsed), outcome, code,
                sum(attempts, ModelInvocationObservation.Attempt::promptTokenCount),
                sum(attempts, ModelInvocationObservation.Attempt::candidatesTokenCount),
                sum(attempts, ModelInvocationObservation.Attempt::totalTokenCount),
                sum(attempts, ModelInvocationObservation.Attempt::thoughtsTokenCount), attempts);
    }

    private static Long sum(java.util.List<ModelInvocationObservation.Attempt> attempts,
            java.util.function.Function<ModelInvocationObservation.Attempt, Long> field) {
        if (attempts.isEmpty()) return null;
        long total = 0;
        for (var attempt : attempts) {
            Long value = field.apply(attempt);
            if (value == null) return null;
            try { total = Math.addExact(total, value); } catch (ArithmeticException overflow) { return null; }
        }
        return total;
    }

	private long elapsedNanos(long started) {
		return Math.max(0L, this.nanoTime.getAsLong() - started);
	}

	private static ModelInferenceFailureReason failureReason(AdmissionOutcome outcome) {
		return switch (outcome) {
			case DEADLINE_EXCEEDED -> ModelInferenceFailureReason.TIMED_OUT;
			case CANCELLED, SHUTTING_DOWN -> ModelInferenceFailureReason.CANCELLED;
			case QUEUE_FULL -> ModelInferenceFailureReason.TRANSPORT_FAILED;
			case GRANTED -> throw new IllegalArgumentException("granted is not a rejection");
		};
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException ignored) {
			return Long.MAX_VALUE;
		}
	}

	private static ModelInvocationLatencyBucket latencyBucket(long nanos) {
		if (nanos < TimeUnit.MILLISECONDS.toNanos(100)) {
			return ModelInvocationLatencyBucket.LT_100_MS;
		}
		if (nanos < TimeUnit.SECONDS.toNanos(1)) {
			return ModelInvocationLatencyBucket.LT_1_S;
		}
		if (nanos < TimeUnit.SECONDS.toNanos(5)) {
			return ModelInvocationLatencyBucket.LT_5_S;
		}
		if (nanos < TimeUnit.SECONDS.toNanos(15)) {
			return ModelInvocationLatencyBucket.LT_15_S;
		}
		return ModelInvocationLatencyBucket.GTE_15_S;
	}
}
