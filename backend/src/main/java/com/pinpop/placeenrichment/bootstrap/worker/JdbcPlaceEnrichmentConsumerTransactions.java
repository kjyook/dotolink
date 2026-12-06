package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Request;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Attempt;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ExpiredRecovery;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RetryPending;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.infrastructure.persistence.PlaceEnrichmentPersistenceFailure;

import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;

/** JDBC implementation that keeps network calls strictly outside the primary transaction. */
public final class JdbcPlaceEnrichmentConsumerTransactions
		implements PlaceEnrichmentConsumerTransactions {

	private final PlaceEnrichmentJobPersistencePort jobs;

	private final PlaceEnrichmentResultPersistencePort results;

	private final TransactionTemplate transactions;

	public JdbcPlaceEnrichmentConsumerTransactions(
			PlaceEnrichmentJobPersistencePort jobs,
			PlaceEnrichmentResultPersistencePort results,
			TransactionTemplate transactions) {
		this.jobs = java.util.Objects.requireNonNull(jobs, "jobs");
		this.results = java.util.Objects.requireNonNull(results, "results");
		this.transactions = java.util.Objects.requireNonNull(transactions, "transactions");
	}

	@Override
	public Decision decide(Request request, UUID attemptId, UUID processingToken) {
		return database(() -> required(this.transactions.execute(ignored ->
				decideInTransaction(request, attemptId, processingToken))));
	}

	private Decision decideInTransaction(
			Request request, UUID attemptId, UUID processingToken) {
		Instant now = this.jobs.databaseNow();
		Job job = this.jobs.find(request.jobId(), true).orElse(null);
		if (job == null || !job.providerPlaceExternalId().equals(request.providerPlaceId())
				|| !job.requestedAt().equals(request.requestedAt())) {
			return new TransportPoison();
		}
		// Classify this invocation before the next lookup can fail; the original queries still run.
		MapFirstDiagnosticContext.observeJobProfile(job.enrichmentVersion());
		Optional<PlaceEnrichmentJobPersistencePort.ProviderObservation> observation =
				this.jobs.findCurrentProviderObservation(job.id());
		if (observation.isEmpty()
				|| !observation.get().providerPlaceExternalId()
						.equals(request.providerPlaceId())) {
			return new TransportPoison();
		}
		// Only map-first profiles can bind this already-read, request-validated Job.
		MapFirstDiagnosticContext.bindJob(job.id(), job.attemptCount(), -1);
		if (terminal(job.status())) {
			return new Terminal(job.status());
		}
		List<Attempt> history = this.jobs.attempts(job.id(), true);
		if (job.status() == JobStatus.PROCESSING) {
			if (job.processingUntil() == null || job.processingToken() == null) {
				throw new IllegalStateException("PROCESSING job lacks its lease");
			}
			if (job.processingUntil().isAfter(now)) {
				return new PublishRetry(RetryCause.ACTIVE_CLAIM, 0);
			}
			ExpiredRecovery recovered = this.jobs.recoverExpired(job.id());
			return switch (recovered.status() ){
				case RETRY_WAIT -> new PublishRetry(RetryCause.EXPIRED_LEASE, 0);
				case FAILED_EXHAUSTED -> new Terminal(JobStatus.FAILED);
				case NOT_EXPIRED -> new Recheck();
			};
		}
		if (job.status() == JobStatus.RETRY_WAIT) {
			if (history.isEmpty() || job.nextAttemptAt() == null) {
				throw new IllegalStateException("RETRY_WAIT job lacks its history");
			}
			Attempt last = history.getLast();
			if (last.status() == AttemptStatus.RETRY_PENDING) {
				return new PublishRetry(RetryCause.RETRY_PENDING, last.processingFence());
			}
			if (job.nextAttemptAt().isAfter(now)) {
				return new PublishRetry(RetryCause.NOT_DUE, 0);
			}
		}
		requireClaimableStatus(job.status());
		Optional<AttemptLease> lease = this.jobs.claimDue(job.id(), attemptId, processingToken);
		if (lease.isEmpty()) {
			return new Recheck();
		}
		// This is the one provider-attempt observation instant and is deliberately captured
		// after identity reload, immediately before both W3 calls are dispatched.
		Instant observedAt = this.jobs.databaseNow();
		return new Claimed(lease.get(), observation.orElseThrow(), observedAt);
	}

	private static void requireClaimableStatus(JobStatus status) {
		if (status != JobStatus.PENDING && status != JobStatus.RETRY_WAIT) {
			throw new IllegalStateException("unhandled nonterminal job state");
		}
	}

	@Override
	public boolean markRetryPending(RetryPending transition) {
		return (boolean) database(() -> Boolean.TRUE.equals(this.transactions.execute(
				ignored -> this.jobs.markRetryPending(transition))));
	}

	@Override
	public boolean markRetryPublished(UUID jobId, long processingFence) {
		return (boolean) database(() -> Boolean.TRUE.equals(this.transactions.execute(
				ignored -> this.jobs.markRetryPublished(jobId, processingFence))));
	}

	@Override
	public boolean markFailed(FailedTransition transition) {
		return (boolean) database(() -> Boolean.TRUE.equals(this.transactions.execute(
				ignored -> this.jobs.markFailed(transition))));
	}

	@Override
	public boolean persist(TerminalResult result) {
		return (boolean) database(() -> Boolean.TRUE.equals(this.transactions.execute(
				ignored -> this.results.persist(result))));
	}

	@Override
	public Snapshot reread(UUID jobId) {
		return database(() -> required(this.transactions.execute(ignored -> {
			Optional<Job> job = this.jobs.find(jobId, true);
			if (job.isEmpty()) {
				return new Snapshot(Optional.empty(), Optional.empty());
			}
			MapFirstDiagnosticContext.observeJobProfile(job.get().enrichmentVersion());
			List<Attempt> attempts = this.jobs.attempts(jobId, true);
			return new Snapshot(job, attempts.isEmpty()
					? Optional.empty() : Optional.of(attempts.getLast()));
		})));
	}

	private static boolean terminal(JobStatus status) {
		return status == JobStatus.READY || status == JobStatus.PARTIAL
				|| status == JobStatus.FAILED;
	}

	private static <T> T required(T value) {
		return java.util.Objects.requireNonNull(value, "transaction result");
	}

	private static <T> T database(Supplier<T> operation) {
		MapFirstDiagnosticContext.report(Stage.TRANSACTION, Branch.TRANSACTION_BEGIN, Outcome.STARTED, Reason.NONE);
		try {
			T result = operation.get();
			// TransactionTemplate.execute has already returned, including commit; not a call-intent receipt.
			MapFirstDiagnosticContext.report(Stage.TRANSACTION, Branch.TRANSACTION_NORMAL_RETURN,
					Outcome.RETURNED, Reason.TRANSACTION_RETURNED);
			return result;
		}
		catch (DataAccessException | TransactionException
				| PlaceEnrichmentPersistenceFailure failure) {
			MapFirstDiagnosticContext.report(Stage.TRANSACTION, Branch.TRANSACTION_FAILURE, Outcome.THROWN, Reason.DATABASE_FAILURE);
			throw new DatabaseAccessFailure();
		}
		catch (RuntimeException unexpected) {
			MapFirstDiagnosticContext.unexpected(Branch.TRANSACTION_FAILURE);
			throw unexpected;
		}
	}
}
