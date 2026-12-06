package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.Duration;
import java.util.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.SourceDocument;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.providerconcurrency.application.port.in.*;
import org.springframework.transaction.support.TransactionTemplate;

/** Per-delivery context: no bean-wide raw sources, no network inside database transactions. */
final class MapFirstJobControl implements MapFirstCallAccess, AutoCloseable {
	private final PlaceEnrichmentJobPersistencePort jobs;
	private final PlaceEnrichmentJobPersistencePort.Job job;
	private final TransactionTemplate transactions;
	private final ProviderConcurrencyCoordinator concurrency;
	private final AdmissionLease admission;
	private final long deadline;
	private final Map<String, MapFirstWorkerPort.Source> sources = new LinkedHashMap<>();
	private MapFirstProviderFailure failure;
	private boolean databaseFailed;
	boolean databaseFailed() { return this.databaseFailed; }
	private <T> T transaction(java.util.function.Supplier<T> operation) {
		try { return operation.get(); }
		catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException
				| com.pinpop.placeenrichment.infrastructure.persistence.PlaceEnrichmentPersistenceFailure failure) {
			this.databaseFailed = true;
			throw new com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.DatabaseAccessFailure();
		}
	}
	MapFirstJobControl(PlaceEnrichmentJobPersistencePort jobs, PlaceEnrichmentJobPersistencePort.Job job,
			TransactionTemplate transactions, ProviderConcurrencyCoordinator concurrency, Duration budget) {
		this.jobs = jobs; this.job = job; this.transactions = transactions; this.concurrency = concurrency;
		com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext.bindJob(job.id(), job.attemptCount(), -1);
		this.deadline = System.nanoTime() + Math.max(0, budget.toNanos());
		AdmissionResult result = concurrency.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT,
				this.deadline, () -> Thread.currentThread().isInterrupted(), job.hasDescriptionPolicy()
                        ? RequestAdmissionCommand.CallBudgetPolicy.MAP_FIRST_DESCRIPTION_V1
                        : RequestAdmissionCommand.CallBudgetPolicy.LEGACY));
		if (!(result instanceof AdmissionResult.Granted granted)) { throw admissionFailure(((AdmissionResult.Rejected) result).outcome()); } else { }
		this.admission = granted.lease();
	}
	AdmissionLease admission() { return this.admission; }
	List<MapFirstWorkerPort.Source> sources() { return List.copyOf(this.sources.values()); }
	MapFirstProviderFailure failure() { return this.failure; }
	@Override public void failure(MapFirstProviderFailure failure) {
		if (this.failure == null || !this.failure.hardStop() || failure.hardStop()) this.failure = failure;
	}
	@Override public void source(SourceDocument document, String method) {
		if (!Set.of("TAVILY_SEARCH", "TAVILY_EXTRACT").contains(method)) throw new IllegalArgumentException("unknown provenance");
		this.sources.put(document.sourceId(), new MapFirstWorkerPort.Source(document, method));
		if (this.sources.size() > 5) throw new IllegalArgumentException("source cap exceeded");
	}
	@Override public Duration remaining(Duration maximum) {
		check();
		long remaining = this.deadline - System.nanoTime();
		return remainingBudget(remaining, maximum);
	}
	private Duration remainingBudget(long remaining, Duration maximum) {
		if (remaining <= 0) {
			var fail = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.DEADLINE, false, true);
			failure(fail); throw fail;
		}
		return Duration.ofNanos(Math.min(maximum.toNanos(), remaining));
	}
	@Override public void check() {
		if (this.failure != null && this.failure.hardStop()) throw this.failure;
		MapFirstProviderFailure fail = timeFailure();
		if (fail == null && !Boolean.TRUE.equals(transaction(() -> this.transactions.execute(ignored ->
				this.jobs.hasMapFirstLease(this.job.id(), this.job.processingFence(), this.job.processingToken())))))
			fail = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.LEASE_LOST, false, true);
		if (fail == null) fail = timeFailure();
		if (fail != null) { failure(fail); throw fail; }
	}
	private MapFirstProviderFailure timeFailure() {
		return Thread.currentThread().isInterrupted() || this.admission.isCancellationRequested()
				? new MapFirstProviderFailure(MapFirstProviderFailure.Reason.CALLER_CANCELLED, false, true)
				: this.deadline - System.nanoTime() <= 0 ? new MapFirstProviderFailure(MapFirstProviderFailure.Reason.DEADLINE, false, true) : null;
	}
	@Override public Call reserve(MapFirstCallObservation.Stage stage) {
        return reserve(stage, false);
    }
    Call reserveDescription() { return reserve(MapFirstCallObservation.Stage.MODEL_DESCRIPTION, true); }
    boolean descriptionStopped() {
        checkDescriptionStop();
        return this.failure != null && this.failure.hardStop();
    }
    Duration descriptionBudget() {
        checkDescriptionStop();
        long available = this.deadline - System.nanoTime() - Duration.ofSeconds(6).toNanos();
        if (available <= 0) return Duration.ZERO;
        check();
        return Duration.ofNanos(Math.max(0, Math.min(Duration.ofSeconds(30).toNanos(),
                this.deadline - System.nanoTime() - Duration.ofSeconds(6).toNanos())));
    }
    void checkDescriptionStop() {
        var terminal = timeFailure();
        if (terminal != null) { failure(terminal); throw terminal; }
        if (this.failure != null && (this.failure.reason() == MapFirstProviderFailure.Reason.LEASE_LOST
                || this.failure.reason() == MapFirstProviderFailure.Reason.CALLER_CANCELLED
                || this.failure.reason() == MapFirstProviderFailure.Reason.DEADLINE)) throw this.failure;
    }
    private Call reserve(MapFirstCallObservation.Stage stage, boolean optional) {
		check(); StageLease permit = null;
		if (stage.name().startsWith("TAVILY_")) {
			StageAdmissionResult result = this.concurrency.acquireStage(new StageAdmissionCommand(this.admission, ProviderStage.TAVILY,
					this.deadline, () -> Thread.currentThread().isInterrupted()));
			if (!(result instanceof StageAdmissionResult.Granted granted)) { { var fail = admissionFailure(((StageAdmissionResult.Rejected) result).outcome()); failure(fail); throw fail; } } else { }
			permit = granted.lease();
		}
		StageLease granted = permit;
		try {
			check(); var reserved = Objects.requireNonNull(transaction(() -> this.transactions.execute(ignored ->
					this.jobs.reserveMapFirstCall(this.job.id(), this.job.processingFence(), this.job.processingToken(), stage))));
			if (reserved.status() != PlaceEnrichmentJobPersistencePort.CallReservationStatus.RESERVED) {
				MapFirstDiagnosticContext.ordinal(reserved.ordinal());
				MapFirstDiagnosticContext.report(diagnosticStage(stage), MapFirstDiagnosticEvent.Branch.CALL_RESERVATION,
						MapFirstDiagnosticEvent.Outcome.REJECTED,
						reserved.status() == PlaceEnrichmentJobPersistencePort.CallReservationStatus.FENCE_LOST
								? MapFirstDiagnosticEvent.Reason.LEASE_LOST : MapFirstDiagnosticEvent.Reason.CALL_LIMIT);
                if (optional && reserved.status() == PlaceEnrichmentJobPersistencePort.CallReservationStatus.CALL_LIMIT) return null;
				var fail = new MapFirstProviderFailure(reserved.status() == PlaceEnrichmentJobPersistencePort.CallReservationStatus.FENCE_LOST
						? MapFirstProviderFailure.Reason.LEASE_LOST : MapFirstProviderFailure.Reason.INPUT_LIMIT, false, true);
				failure(fail); throw fail;
			}
			com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext.ordinal(reserved.ordinal());
			MapFirstDiagnosticContext.report(diagnosticStage(stage), MapFirstDiagnosticEvent.Branch.CALL_RESERVATION,
					MapFirstDiagnosticEvent.Outcome.PASSED, MapFirstDiagnosticEvent.Reason.CALL_RESERVED);
			if (granted != null) { granted.bindExecutionOwner(); granted.recordDispatch(1); }
			return new Call() {
				private boolean completed;
				private String outcome = "FAILED";
				@Override public void complete(MapFirstCallObservation observation) {
					if (this.completed || observation.stage() != stage) throw new IllegalStateException("call observation drift");
					boolean saved = Boolean.TRUE.equals(transaction(() -> transactions.execute(ignored -> jobs.completeMapFirstCall(
							job.id(), job.processingFence(), job.processingToken(), reserved.ordinal(), observation))));
					this.completed = true;
					this.outcome = switch (observation.outcome() ){
						case SUCCEEDED -> "SUCCEEDED"; case TIMED_OUT -> "TIMED_OUT";
						case RATE_LIMITED -> "RATE_LIMITED"; case CANCELLED -> "CANCELLED"; default -> "FAILED";
					};
					if (!saved) { var fail = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.LEASE_LOST, false, true); failure(fail); throw fail; }
				}
				@Override public void close() { if (granted != null) { try { granted.complete(this.outcome, "PROVIDER_TERMINAL"); } finally { granted.close(); } } }
			};
		}
		catch (RuntimeException failure) { if (granted != null) granted.close(); throw failure; }
	}
	private static MapFirstDiagnosticEvent.Stage diagnosticStage(MapFirstCallObservation.Stage stage) {
		return switch (stage) {
			case TAVILY_MAP -> MapFirstDiagnosticEvent.Stage.CAPTURE;
			case TAVILY_SEARCH -> MapFirstDiagnosticEvent.Stage.SEARCH;
			case TAVILY_EXTRACT -> MapFirstDiagnosticEvent.Stage.EXTRACTION;
			case MODEL_MAP, MODEL_SELECTION, MODEL_WEB, MODEL_DESCRIPTION -> MapFirstDiagnosticEvent.Stage.MODEL;
		};
	}
	private static MapFirstProviderFailure admissionFailure(AdmissionOutcome outcome) {
		return new MapFirstProviderFailure(outcome == AdmissionOutcome.QUEUE_FULL ? MapFirstProviderFailure.Reason.TIMEOUT
				: outcome == AdmissionOutcome.DEADLINE_EXCEEDED ? MapFirstProviderFailure.Reason.DEADLINE : MapFirstProviderFailure.Reason.CALLER_CANCELLED,
				outcome == AdmissionOutcome.QUEUE_FULL, outcome != AdmissionOutcome.QUEUE_FULL);
	}
	@Override public void close() { this.sources.clear(); this.admission.close(); }
}
