package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeimage.application.port.in.PlaceImageCollectionUseCase;
import com.pinpop.placeimage.application.port.in.PlaceImages;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Branch.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Branch;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Consumption;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldResolution;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldState;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase.ObservationOutcome;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase.Reason;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase.Stage;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishResult;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.Route;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Attempt;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RetryPending;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstProviderFailure;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Failure;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Result;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.SubmissionAccessFailure;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Claimed;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.DatabaseAccessFailure;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Decision;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.PublishRetry;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Recheck;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Snapshot;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Terminal;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.TransportPoison;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;

/** Exact R7-R9 consumer state machine; all transport calls remain outside JDBC transactions. */
public final class PlaceEnrichmentConsumerService implements ConsumePlaceEnrichmentJobUseCase {

	private static final int MAX_REDECISIONS = 6;

	private static final List<AttemptReason> RETRY_PRIORITY = List.of(
			AttemptReason.PROVIDER_RATE_LIMITED,
			AttemptReason.PROVIDER_TIMEOUT,
			AttemptReason.PROVIDER_SERVER_ERROR,
			AttemptReason.PROVIDER_TRANSPORT_UNAVAILABLE);

	private static final List<AttemptReason> PERMANENT_PRIORITY = List.of(
			AttemptReason.SOURCE_IDENTITY_UNVERIFIED,
			AttemptReason.UNSUPPORTED_HOURS_SHAPE,
			AttemptReason.RETRY_AFTER_OUT_OF_POLICY,
			AttemptReason.PROVIDER_POLICY_REJECTED,
			AttemptReason.PROVIDER_CLIENT_ERROR,
			AttemptReason.PROVIDER_RESPONSE_TOO_LARGE,
			AttemptReason.PROVIDER_RESPONSE_INVALID);

	private final PlaceEnrichmentConsumerTransactions transactions;

	private final PlaceResearchPort research;

	private final PlaceEnrichmentMessagePublisherPort publisher;

	private final PlaceEnrichmentAggregateFactory aggregates;

	private final ObservePlaceEnrichmentConsumerUseCase observation;

	private final Supplier<UUID> identifiers;

	private final MapFirstWorkerPort mapFirst;
    private final PlaceImageCollectionUseCase images;

	public PlaceEnrichmentConsumerService(
			PlaceEnrichmentConsumerTransactions transactions,
			PlaceResearchPort research,
			PlaceEnrichmentMessagePublisherPort publisher,
			PlaceEnrichmentAggregateFactory aggregates,
			ObservePlaceEnrichmentConsumerUseCase observation,
			Supplier<UUID> identifiers) {
		this(transactions, research, publisher, aggregates, observation, identifiers, null);
	}

	public PlaceEnrichmentConsumerService(
			PlaceEnrichmentConsumerTransactions transactions, PlaceResearchPort research,
			PlaceEnrichmentMessagePublisherPort publisher, PlaceEnrichmentAggregateFactory aggregates,
			ObservePlaceEnrichmentConsumerUseCase observation, Supplier<UUID> identifiers,
			MapFirstWorkerPort mapFirst) {
        this(transactions, research, publisher, aggregates, observation, identifiers, mapFirst, null);
    }

    public PlaceEnrichmentConsumerService(
            PlaceEnrichmentConsumerTransactions transactions, PlaceResearchPort research,
            PlaceEnrichmentMessagePublisherPort publisher, PlaceEnrichmentAggregateFactory aggregates,
            ObservePlaceEnrichmentConsumerUseCase observation, Supplier<UUID> identifiers,
            MapFirstWorkerPort mapFirst, PlaceImageCollectionUseCase images) {
        this.images = images;
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.research = Objects.requireNonNull(research, "research");
		this.publisher = Objects.requireNonNull(publisher, "publisher");
		this.aggregates = Objects.requireNonNull(aggregates, "aggregates");
		this.observation = Objects.requireNonNull(observation, "observation");
		this.identifiers = Objects.requireNonNull(identifiers, "identifiers");
		this.mapFirst = mapFirst;
	}

	@Override
	public Consumption consume(Request request) {
		Objects.requireNonNull(request, "request");
		return consume(request, MAX_REDECISIONS);
	}

	@Override
	public HoldResolution reconcile(HoldState state) {
		Objects.requireNonNull(state, "state");
		diagnostic(RECONCILE, MapFirstDiagnosticEvent.Outcome.STARTED, MapFirstDiagnosticEvent.Reason.NONE);
		Snapshot snapshot;
		try {
			snapshot = this.transactions.reread(state.jobId());
		}
		catch (DatabaseAccessFailure failure) {
			diagnostic(RECONCILE, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.REREAD_FAILED);
			return HoldResolution.retry(HoldReason.DATABASE_NOT_READY);
		}
		if (snapshot.job().isEmpty()) {
			diagnostic(RECONCILE, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.MISSING_JOB);
			return HoldResolution.retry(HoldReason.DATABASE_NOT_READY);
		}
		Job job = snapshot.job().get();
		if (isTerminal(job.status())) {
            recoverImages(job);
			diagnostic(RECONCILE, terminalDiagnosticOutcome(job.status()), MapFirstDiagnosticEvent.Reason.TERMINAL_ADVANCED);
			return HoldResolution.resolved(job.status() == JobStatus.FAILED
					? HoldResolution.Status.REJECT_NO_REQUEUE : HoldResolution.Status.ACK);
		}
		if (state.kind() == HoldState.Kind.RETRY_PUBLISH_UPDATE) {
			Attempt last = snapshot.lastAttempt().orElse(null);
			if (last != null
					&& last.processingFence() == state.processingFence()
					&& last.status() == AttemptStatus.RETRY_PENDING) {
				diagnostic(RECONCILE, MapFirstDiagnosticEvent.Outcome.NACK, MapFirstDiagnosticEvent.Reason.RETRY_PENDING);
				return HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE);
			}
			diagnostic(RECONCILE, MapFirstDiagnosticEvent.Outcome.ACK,
					last != null && last.processingFence() == state.processingFence()
							&& last.status() == AttemptStatus.RETRY_PUBLISHED
							? MapFirstDiagnosticEvent.Reason.RETRY_PUBLISHED
							: MapFirstDiagnosticEvent.Reason.RETRY_STATE_ADVANCED);
			return HoldResolution.resolved(HoldResolution.Status.ACK);
		}
		diagnostic(RECONCILE, MapFirstDiagnosticEvent.Outcome.NACK, MapFirstDiagnosticEvent.Reason.RECONSUME);
		return HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE);
	}

	private Consumption consume(Request request, int remaining) {
		if (remaining <= 0) {
			return hold(Reason.UNEXPECTED_INTERNAL);
		}
		Decision decision;
        Job inspectedJob = null;
		long decisionStartedNanos = System.nanoTime();
		try {
			if (this.mapFirst != null) {
				var snapshot = this.transactions.reread(request.jobId());
				Job job = snapshot.job().orElse(null);
                inspectedJob = job;
				if (job != null && job.enrichmentVersion() == 2 && !isTerminal(job.status())
						&& !this.mapFirst.ready()) {
					if (job.providerPlaceExternalId().equals(request.providerPlaceId())
							&& job.requestedAt().equals(request.requestedAt())) {
						MapFirstDiagnosticContext.bindJob(job.id(), job.attemptCount(), -1);
					}
					return hold(Reason.PROVIDER_NOT_READY);
				}
			}
			decision = this.transactions.decide(request, nextId(), nextId());
		}
		catch (DatabaseAccessFailure failure) {
			record(Stage.READINESS,
					ObservationOutcome.PAUSED,
					Reason.DATABASE_NOT_READY);
			PublishAttempt published = publish(request);
			return published.result().confirmed() ? Consumption.ack()
					: hold(published.reason());
		}
		catch (RuntimeException failure) {
			return hold(Reason.UNEXPECTED_INTERNAL);
		}

		if (decision instanceof TransportPoison) { {
			diagnostic(CONSUMER_DECIDE, MapFirstDiagnosticEvent.Outcome.REJECTED, MapFirstDiagnosticEvent.Reason.POISON);
			record(Stage.MESSAGE_DECODE,
					ObservationOutcome.REJECTED,
					Reason.TRANSPORT_POISON);
			return Consumption.reject();
		} } else { }
		if (decision instanceof Terminal terminal) { {
            if (images != null) {
                if (inspectedJob != null) recoverImages(inspectedJob);
                else try { this.transactions.reread(request.jobId()).job().ifPresent(this::recoverImages); }
                catch (RuntimeException ignored) { /* Image recovery cannot change the text delivery outcome. */ }
            }
			return terminal(terminal.status());
		} } else { }
		if (decision instanceof PublishRetry retry) { {
			return publishRetry(request, retry, remaining);
		} } else { }
		if (decision instanceof Claimed claimed) { {
			return processClaimed(request, claimed, remaining, decisionStartedNanos);
		} } else { }
		if (decision instanceof Recheck) { {
			return consume(request, remaining - 1);
		} } else { }
		return hold(Reason.UNEXPECTED_INTERNAL);
	}

	private PublishAttempt publish(Request request) {
		diagnostic(RETRY_PUBLISH, MapFirstDiagnosticEvent.Outcome.STARTED, MapFirstDiagnosticEvent.Reason.NONE);
		PublishResult result;
		try {
			result = this.publisher.publish(new PublishRequest(
					request.jobId(), request.providerPlaceId(), request.requestedAt()),
					Route.RETRY_60_SECONDS);
		}
		catch (RuntimeException failure) {
			diagnostic(RETRY_PUBLISH, MapFirstDiagnosticEvent.Outcome.THROWN, MapFirstDiagnosticEvent.Reason.UNEXPECTED_INTERNAL);
			result = PublishResult.PUBLISH_UNKNOWN;
		}
		diagnostic(RETRY_PUBLISH, result.confirmed() ? MapFirstDiagnosticEvent.Outcome.PASSED : MapFirstDiagnosticEvent.Outcome.UNKNOWN, switch (result ){
			case CONFIRMED -> MapFirstDiagnosticEvent.Reason.PUBLISH_CONFIRMED;
			case PUBLISH_NACK -> MapFirstDiagnosticEvent.Reason.PUBLISH_NACK;
			case PUBLISH_RETURNED -> MapFirstDiagnosticEvent.Reason.PUBLISH_RETURNED;
			case PUBLISH_TIMEOUT -> MapFirstDiagnosticEvent.Reason.PUBLISH_TIMEOUT;
			case PUBLISH_UNKNOWN -> MapFirstDiagnosticEvent.Reason.PUBLISH_UNKNOWN;
		});
		HoldReason reason = result.confirmed()
				? HoldReason.NONE : HoldReason.valueOf(result.telemetryReason());
		return new PublishAttempt(result, reason);
	}

	private Consumption publishRetry(Request request, PublishRetry retry, int remaining) {
		diagnostic(CONSUMER_DECIDE, MapFirstDiagnosticEvent.Outcome.RETURNED, switch (retry.cause() ){
			case ACTIVE_CLAIM -> MapFirstDiagnosticEvent.Reason.ACTIVE_CLAIM;
			case NOT_DUE -> MapFirstDiagnosticEvent.Reason.NOT_DUE;
			case EXPIRED_LEASE -> MapFirstDiagnosticEvent.Reason.EXPIRED_LEASE;
			case RETRY_PENDING -> MapFirstDiagnosticEvent.Reason.RETRY_PENDING;
		});
		Reason reason = switch (retry.cause() ){
			case ACTIVE_CLAIM -> Reason.ACTIVE_CLAIM;
			case NOT_DUE -> Reason.NOT_DUE;
			case EXPIRED_LEASE -> Reason.PROCESSING_LEASE_EXPIRED;
			case RETRY_PENDING -> Reason.NONE;
		};
		record(Stage.JOB_CLAIM,
				ObservationOutcome.PAUSED, reason);
		PublishAttempt published = publish(request);
		if (!published.result().confirmed()) {
			return hold(published.reason());
		}
		if (retry.cause() != PlaceEnrichmentConsumerTransactions.RetryCause.RETRY_PENDING) {
			return Consumption.ack();
		}
		try {
			if (this.transactions.markRetryPublished(request.jobId(), retry.processingFence())) {
				diagnostic(RETRY_MARK, MapFirstDiagnosticEvent.Outcome.TRUE, MapFirstDiagnosticEvent.Reason.RETRY_PUBLISHED);
				record(Stage.DELIVERY,
						ObservationOutcome.RETRY_PUBLISHED,
						Reason.NONE);
				return Consumption.ack();
			}
			diagnostic(RETRY_MARK, MapFirstDiagnosticEvent.Outcome.FALSE, MapFirstDiagnosticEvent.Reason.RETRY_MARK_FALSE);
		}
		catch (DatabaseAccessFailure failure) {
			diagnostic(RETRY_MARK, MapFirstDiagnosticEvent.Outcome.THROWN, MapFirstDiagnosticEvent.Reason.RETRY_MARK_DATABASE_FAILURE);
			// A known broker confirm must be reconciled from authoritative DB state below.
		}
		return afterRetryPublish(request, retry.processingFence(), remaining - 1);
	}

	private Consumption afterRetryPublish(Request request, long fence, int remaining) {
		diagnostic(RETRY_REREAD, MapFirstDiagnosticEvent.Outcome.STARTED, MapFirstDiagnosticEvent.Reason.NONE);
		Snapshot snapshot;
		try {
			snapshot = this.transactions.reread(request.jobId());
		}
		catch (DatabaseAccessFailure failure) {
			diagnostic(RETRY_REREAD, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.REREAD_FAILED);
			return hold(Reason.DATABASE_NOT_READY,
					new HoldState(request.jobId(), fence, null,
							HoldState.Kind.RETRY_PUBLISH_UPDATE));
		}
		if (snapshot.job().isEmpty()) {
			diagnostic(RETRY_REREAD, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.MISSING_JOB);
			return hold(Reason.DATABASE_NOT_READY,
					new HoldState(request.jobId(), fence, null,
							HoldState.Kind.RETRY_PUBLISH_UPDATE));
		}
		Job job = snapshot.job().get();
		if (isTerminal(job.status())) {
            recoverImages(job);
			diagnostic(RETRY_REREAD, MapFirstDiagnosticEvent.Outcome.RETURNED, MapFirstDiagnosticEvent.Reason.TERMINAL_ADVANCED);
			return terminal(job.status());
		}
		Attempt last = snapshot.lastAttempt().orElse(null);
		if (last != null && last.processingFence() == fence) {
			if (last.status() == AttemptStatus.RETRY_PUBLISHED) {
				diagnostic(RETRY_REREAD, MapFirstDiagnosticEvent.Outcome.RETURNED, MapFirstDiagnosticEvent.Reason.RETRY_PUBLISHED);
				return Consumption.ack();
			}
			if (last.status() == AttemptStatus.RETRY_PENDING) {
				diagnostic(RETRY_REREAD, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.RETRY_PENDING);
				return hold(Reason.DATABASE_NOT_READY,
						new HoldState(request.jobId(), fence, null,
								HoldState.Kind.RETRY_PUBLISH_UPDATE));
			}
		}
		diagnostic(RETRY_REREAD, MapFirstDiagnosticEvent.Outcome.RETURNED, MapFirstDiagnosticEvent.Reason.RECONSUME);
		return consume(request, remaining);
	}

	private Consumption processClaimed(Request request, Claimed claimed, int remaining,
			long decisionStartedNanos) {
		AttemptLease lease = claimed.lease();
		ProviderObservation provider = claimed.observation();
		Result result;
		// Charge all claim/observation DB time conservatively before reserving finalization.
		long leaseMillis = Duration.between(lease.databaseNow(), lease.job().processingUntil())
				.toMillis();
		long elapsedMillis = Duration.ofNanos(System.nanoTime() - decisionStartedNanos).toMillis();
		long researchBudgetMillis = Math.max(0, Math.min(180_000,
				leaseMillis - elapsedMillis - 6_000));
		if (lease.job().enrichmentVersion() == 2) {
			return processMapFirst(request, claimed, remaining, Duration.ofMillis(researchBudgetMillis));
		}
		try {
			PlaceResearchTypes.Request researchRequest = new PlaceResearchTypes.Request(
					provider.providerPlaceExternalId(), provider.placeName(),
					provider.roadAddressName(), provider.addressName(), provider.categoryName(),
					claimed.observedAt());
			result = this.research.research(researchRequest,
					new PlaceResearchTypes.ExecutionContext(request.jobId(),
							lease.job().processingFence(), lease.job().processingToken()),
					researchBudgetMillis);
		}
		catch (SubmissionAccessFailure failure) {
			record(Stage.READINESS, ObservationOutcome.PAUSED, Reason.DATABASE_NOT_READY);
			return hold(Reason.DATABASE_NOT_READY);
		}
		catch (RuntimeException failure) {
			return hold(Reason.UNEXPECTED_INTERNAL);
		}

		Evaluation evaluation = evaluate(result, lease.attempt().attemptNumber());
		return switch (evaluation.action() ){
			case RETRY -> retry(request, lease, evaluation, remaining);
			case FAILED -> fail(request, lease, evaluation.attemptReason(),
					evaluation.attemptStatus(), evaluation.jobReason(), remaining);
			case SNAPSHOT -> persist(request, claimed, result, evaluation, remaining);
		};
	}

	private Consumption processMapFirst(Request request, Claimed claimed, int remaining, Duration budget) {
		if (this.mapFirst == null) return hold(Reason.PROVIDER_NOT_READY);
		AttemptLease lease = claimed.lease();
		MapFirstWorkerPort.Run run;
		try { run = this.mapFirst.execute(lease, claimed.observation(), claimed.observedAt(), budget); }
		catch (DatabaseAccessFailure failure) { return hold(Reason.DATABASE_NOT_READY, finalHoldState(lease)); }
		catch (RuntimeException failure) {
			MapFirstDiagnosticContext.unexpected(CONSUMER_WORKER);
			return hold(Reason.UNEXPECTED_INTERNAL, finalHoldState(lease));
		}
		try (run) {
        if (run.failure() != null && run.failure().reason() == MapFirstProviderFailure.Reason.LEASE_LOST)
			return afterFinalWrite(request, lease, true, remaining - 1);
		if (run.result().candidate().facts().isEmpty()) {
			// Caller cancellation/budget exhaustion is not a permanent provider rejection. Reconcile the
			// fenced processing state and let the existing held-delivery/lease recovery own it.
			if (Thread.currentThread().isInterrupted() || run.failure() != null
					&& (run.failure().reason() == MapFirstProviderFailure.Reason.DEADLINE
							|| run.failure().reason() == MapFirstProviderFailure.Reason.CALLER_CANCELLED))
				return afterFinalWrite(request, lease, true, remaining - 1);
			AttemptReason reason = mapFirstReason(run.failure());
			boolean transientReason = reason == AttemptReason.PROVIDER_TIMEOUT || reason == AttemptReason.PROVIDER_RATE_LIMITED
					|| reason == AttemptReason.PROVIDER_TRANSPORT_UNAVAILABLE || reason == AttemptReason.PROVIDER_SERVER_ERROR;
			boolean retryable = run.failure() != null && run.failure().retryable() && !run.failure().hardStop() && transientReason;
			if (retryable && lease.attempt().attemptNumber() < 3)
				return retry(request, lease, Evaluation.retry(reason, run.failure().retryAfterSeconds() == null ? 60 : run.failure().retryAfterSeconds()), remaining);
			return fail(request, lease, reason, retryable ? AttemptStatus.FAILED_EXHAUSTED : AttemptStatus.FAILED_PERMANENT,
					retryable ? JobTerminalReason.ATTEMPT_EXHAUSTED : JobTerminalReason.PROVIDER_PERMANENT_FAILURE, remaining,
                    () -> collectImages(claimed, run));
		}
		TerminalResult terminal;
		try { terminal = TerminalResult.mapFirst(request.jobId(), lease.job().processingFence(), lease.job().processingToken(),
				MapFirstSnapshotFactory.create(lease.job(), run, claimed.observedAt())); }
		catch (RuntimeException invalid) {
			MapFirstDiagnosticContext.unexpected(SNAPSHOT_BUILD);
			return hold(Reason.UNEXPECTED_INTERNAL, finalHoldState(lease));
		}
		try {
			diagnostic(CONSUMER_PERSIST, MapFirstDiagnosticEvent.Outcome.STARTED, MapFirstDiagnosticEvent.Reason.NONE);
			if (this.transactions.persist(terminal)) {
				diagnostic(CONSUMER_PERSIST, MapFirstDiagnosticEvent.Outcome.TRUE, MapFirstDiagnosticEvent.Reason.TRANSACTION_RETURNED);
				record(Stage.SUMMARY_RENDER, terminal.attemptStatus() == AttemptStatus.SUCCEEDED
						? ObservationOutcome.READY : ObservationOutcome.PARTIAL,
						terminal.attemptReason() == null ? Reason.NONE : Reason.valueOf(terminal.attemptReason().name()));
				collectImages(claimed, run);
                return Consumption.ack();
			}
			diagnostic(CONSUMER_PERSIST, MapFirstDiagnosticEvent.Outcome.FALSE, MapFirstDiagnosticEvent.Reason.FENCE_REJECTED);
			return afterFinalWrite(request, lease, false, remaining - 1);
		}
		catch (DatabaseAccessFailure failure) {
			diagnostic(CONSUMER_PERSIST, MapFirstDiagnosticEvent.Outcome.THROWN, MapFirstDiagnosticEvent.Reason.DATABASE_FAILURE);
			return afterFinalWrite(request, lease, true, remaining - 1);
		}
	    }
	}

    private void collectImages(Claimed claimed, MapFirstWorkerPort.Run run) {
        if (images == null || run.images() == null) return;
        var selected = run.images();
        var candidates = new java.util.ArrayList<PlaceImages.Candidate>();
        try {
            int ordinal = 0;
            for (var candidate : selected.candidates()) {
                candidates.add(new PlaceImages.Candidate(
                    candidate.url(), candidate.sourcePage(),
                    PlaceImages.Path.valueOf(selected.basis().name()), ++ordinal));
            }
            images.collect(claimed.observation().providerPlaceId(), claimed.lease().job().id(), candidates,
                new PlaceImages.SelectionSummary(
                    PlaceImages.Basis.valueOf(selected.basis().name()),
                    candidates.size(), selected.metadataExcludedCount()));
        } catch (RuntimeException ignored) {
            // No raw exception/candidate reaches text diagnostics, retry, or the queue envelope.
        } finally {
            candidates.forEach(PlaceImages.Candidate::release);
        }
    }

    private void recoverImages(Job job) {
        if (images == null || job.enrichmentVersion() != 2) return;
        try { images.recover(job.providerPlaceId(), job.id()); }
        catch (RuntimeException ignored) { /* Best effort, URL-free and independent of ACK/retry. */ }
    }

	static AttemptReason mapFirstReason(MapFirstProviderFailure failure) {
		if (failure == null) return AttemptReason.PROVIDER_RESPONSE_INVALID;
		return switch (failure.reason() ){
			case TIMEOUT -> (failure.retryable() ? AttemptReason.PROVIDER_TIMEOUT : AttemptReason.PROVIDER_POLICY_REJECTED);
			case RATE_LIMITED -> (failure.retryable() ? AttemptReason.PROVIDER_RATE_LIMITED : AttemptReason.PROVIDER_POLICY_REJECTED);
			case TRANSPORT_FAILED -> (failure.retryable() ? AttemptReason.PROVIDER_TRANSPORT_UNAVAILABLE : AttemptReason.PROVIDER_RESPONSE_INVALID);
			case RESPONSE_TOO_LARGE -> AttemptReason.PROVIDER_RESPONSE_TOO_LARGE;
			case INVALID_OUTPUT, INPUT_LIMIT -> AttemptReason.PROVIDER_RESPONSE_INVALID;
			case TAVILY_SERVER_ERROR -> AttemptReason.PROVIDER_SERVER_ERROR;
			case TAVILY_CLIENT_ERROR -> AttemptReason.PROVIDER_CLIENT_ERROR;
			case RETRY_AFTER_OUT_OF_POLICY -> AttemptReason.RETRY_AFTER_OUT_OF_POLICY;
			default -> AttemptReason.PROVIDER_POLICY_REJECTED;
		};
	}

	private Consumption retry(
			Request request, AttemptLease lease, Evaluation evaluation, int remaining) {
		RetryPending transition = new RetryPending(
				request.jobId(), lease.job().processingFence(), lease.job().processingToken(),
				evaluation.attemptReason(), evaluation.retryDelaySeconds());
		try {
			if (!this.transactions.markRetryPending(transition)) {
				return afterFinalWrite(request, lease, false, remaining - 1);
			}
		}
		catch (DatabaseAccessFailure failure) {
			return afterFinalWrite(request, lease, true, remaining - 1);
		}
		record(Stage.FACT_VALIDATION,
				ObservationOutcome.RETRY_PENDING,
				Reason.valueOf(evaluation.attemptReason().name()));
		return publishRetry(request, new PublishRetry(
				PlaceEnrichmentConsumerTransactions.RetryCause.RETRY_PENDING,
				lease.job().processingFence()), remaining);
	}

	private Consumption fail(
			Request request,
			AttemptLease lease,
			AttemptReason reason,
			AttemptStatus status,
			JobTerminalReason jobReason,
			int remaining) {
        return fail(request, lease, reason, status, jobReason, remaining, null);
    }

    private Consumption fail(Request request, AttemptLease lease, AttemptReason reason,
            AttemptStatus status, JobTerminalReason jobReason, int remaining, Runnable afterTerminal) {
		FailedTransition transition = new FailedTransition(
				request.jobId(), lease.job().processingFence(), lease.job().processingToken(),
				status, reason, jobReason);
		try {
			if (this.transactions.markFailed(transition)) {
				record(Stage.DELIVERY,
						ObservationOutcome.FAILED,
						Reason.valueOf(jobReason.name()));
                if (afterTerminal != null) afterTerminal.run();
				return Consumption.reject();
			}
			return afterFinalWrite(request, lease, false, remaining - 1);
		}
		catch (DatabaseAccessFailure failure) {
			return afterFinalWrite(request, lease, true, remaining - 1);
		}
	}

	private Consumption persist(
			Request request,
			Claimed claimed,
			Result result,
			Evaluation evaluation,
			int remaining) {
		PlaceEnrichmentAggregateFactory.Assembly assembly;
		try {
			assembly = this.aggregates.create(claimed.lease().job(), result,
					evaluation.snapshotStatus(), evaluation.partialReason(),
					claimed.observedAt());
		}
		catch (RuntimeException failure) {
			return hold(Reason.UNEXPECTED_INTERNAL);
		}
		SnapshotStatus snapshotStatus = assembly.aggregate().status();
		AttemptStatus attemptStatus = snapshotStatus == SnapshotStatus.READY
				? AttemptStatus.SUCCEEDED : AttemptStatus.PARTIAL;
		AttemptReason attemptReason = snapshotStatus == SnapshotStatus.READY ? null
				: AttemptReason.valueOf(assembly.aggregate().partialReason().name());
		TerminalResult terminal = new TerminalResult(
				request.jobId(), claimed.lease().job().processingFence(),
				claimed.lease().job().processingToken(), attemptStatus, attemptReason,
				assembly.aggregate());
		try {
			if (this.transactions.persist(terminal)) {
				record(Stage.SUMMARY_RENDER,
						snapshotStatus == SnapshotStatus.READY
								? ObservationOutcome.READY
								: ObservationOutcome.PARTIAL,
						attemptReason == null ? Reason.NONE
								: Reason.valueOf(attemptReason.name()));
				return Consumption.ack();
			}
			return afterFinalWrite(request, claimed.lease(), false, remaining - 1);
		}
		catch (DatabaseAccessFailure failure) {
			return afterFinalWrite(request, claimed.lease(), true, remaining - 1);
		}
	}

	private Consumption afterFinalWrite(
			Request request, AttemptLease lease, boolean unknown, int remaining) {
		diagnostic(FINAL_REREAD, MapFirstDiagnosticEvent.Outcome.STARTED, MapFirstDiagnosticEvent.Reason.NONE);
		Snapshot snapshot;
		try {
			snapshot = this.transactions.reread(request.jobId());
		}
		catch (DatabaseAccessFailure failure) {
			diagnostic(FINAL_REREAD, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.REREAD_FAILED);
			return hold(Reason.DATABASE_NOT_READY,
					finalHoldState(lease));
		}
		if (snapshot.job().isEmpty()) {
			diagnostic(FINAL_REREAD, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.MISSING_JOB);
			return hold(Reason.DATABASE_NOT_READY,
					finalHoldState(lease));
		}
		Job job = snapshot.job().get();
		if (isTerminal(job.status())) {
            recoverImages(job);
			diagnostic(FINAL_REREAD, terminalDiagnosticOutcome(job.status()), MapFirstDiagnosticEvent.Reason.TERMINAL_ADVANCED);
			return terminal(job.status());
		}
		if (unknown && job.status() == JobStatus.PROCESSING
				&& job.processingFence() == lease.job().processingFence()
				&& Objects.equals(job.processingToken(), lease.job().processingToken())) {
			diagnostic(FINAL_REREAD, MapFirstDiagnosticEvent.Outcome.HOLD, MapFirstDiagnosticEvent.Reason.FINAL_WRITE_UNCONFIRMED);
			return hold(Reason.UNEXPECTED_INTERNAL,
					finalHoldState(lease));
		}
		diagnostic(FINAL_REREAD, MapFirstDiagnosticEvent.Outcome.RETURNED, MapFirstDiagnosticEvent.Reason.RECONSUME);
		return consume(request, remaining);
	}

	private Evaluation evaluate(Result result, int attemptNumber) {
		List<StageResult> stages = List.of(result.general(), result.businessHours());
		int facts = stages.stream().mapToInt(stage -> stage.facts().size()).sum();
		AttemptReason retryable = selected(stages, true, RETRY_PRIORITY);
		AttemptReason permanent = selected(stages, false, PERMANENT_PRIORITY);
		boolean conflict = stages.stream().anyMatch(stage -> stage.status() == StageStatus.CONFLICTED);
		if (facts > 0) {
			JobTerminalReason partial = partialReason(result);
			return partial == null
					? Evaluation.snapshot(SnapshotStatus.READY, null)
					: Evaluation.snapshot(SnapshotStatus.PARTIAL, partial);
		}
		if (attemptNumber < 3 && retryable != null) {
			int delay = stages.stream().map(diagnosticInput -> diagnosticInput.failure()).filter(diagnosticInput -> Objects.nonNull(diagnosticInput))
					.filter(diagnosticInput -> diagnosticInput.retryable()).mapToInt(diagnosticInput -> diagnosticInput.retryAfterSeconds())
					.max().orElse(60);
			return Evaluation.retry(retryable, Math.max(60, delay));
		}
		if (conflict) {
			return Evaluation.snapshot(SnapshotStatus.PARTIAL, partialReason(result));
		}
		if (attemptNumber >= 3 && retryable != null) {
			return Evaluation.failed(AttemptStatus.FAILED_EXHAUSTED, retryable,
					JobTerminalReason.ATTEMPT_EXHAUSTED);
		}
		if (permanent != null) {
			return Evaluation.failed(AttemptStatus.FAILED_PERMANENT, permanent,
					JobTerminalReason.PROVIDER_PERMANENT_FAILURE);
		}
		return Evaluation.snapshot(SnapshotStatus.READY, null);
	}

	private static AttemptReason selected(
			List<StageResult> stages, boolean retryable, List<AttemptReason> priority) {
		return stages.stream().map(diagnosticInput -> diagnosticInput.failure()).filter(diagnosticInput -> Objects.nonNull(diagnosticInput))
				.filter(failure -> failure.retryable() == retryable)
				.map(failure -> AttemptReason.valueOf(failure.reason().name()))
				.min(Comparator.comparingInt(diagnosticInput -> priority.indexOf(diagnosticInput))).orElse(null);
	}

	private static JobTerminalReason partialReason(Result result) {
		if (result.general().status() == StageStatus.FAILED
				|| result.businessHours().status() == StageStatus.FAILED) {
			return JobTerminalReason.STAGE_FAILED;
		}
		if (result.general().status() == StageStatus.CONFLICTED) {
			return JobTerminalReason.GENERAL_CONFLICT;
		}
		if (result.businessHours().status() == StageStatus.CONFLICTED) {
			return JobTerminalReason.BUSINESS_HOURS_CONFLICT;
		}
		if (result.general().validSubsetOnly() || result.businessHours().validSubsetOnly()) {
			return JobTerminalReason.VALID_SUBSET_ONLY;
		}
		if (result.general().candidateCapDropped()
				|| result.businessHours().candidateCapDropped()) {
			return JobTerminalReason.CANDIDATE_CAP_DROPPED;
		}
		return null;
	}

	private Consumption terminal(JobStatus status) {
		diagnostic(CONSUMER_DECIDE, terminalDiagnosticOutcome(status), MapFirstDiagnosticEvent.Reason.TERMINAL_DUPLICATE);
		record(Stage.DELIVERY,
				status == JobStatus.FAILED ? ObservationOutcome.REJECTED
						: status == JobStatus.READY ? ObservationOutcome.READY
								: ObservationOutcome.PARTIAL,
				Reason.TERMINAL_DUPLICATE);
		return status == JobStatus.FAILED ? Consumption.reject() : Consumption.ack();
	}

	private Consumption hold(Reason reason) {
		record(Stage.DELIVERY,
				ObservationOutcome.PAUSED, reason);
		return Consumption.hold(HoldReason.valueOf(reason.name()));
	}

	private Consumption hold(HoldReason reason) {
		record(Stage.DELIVERY,
				ObservationOutcome.PAUSED,
				Reason.valueOf(reason.name()));
		return Consumption.hold(reason);
	}

	private Consumption hold(Reason reason, HoldState state) {
		record(Stage.DELIVERY,
				ObservationOutcome.PAUSED, reason);
		return Consumption.hold(HoldReason.valueOf(reason.name()), state);
	}

	private static HoldState finalHoldState(AttemptLease lease) {
		return new HoldState(lease.job().id(), lease.job().processingFence(),
				lease.job().processingToken(), HoldState.Kind.FINAL_WRITE);
	}

	private void record(
			Stage stage,
			ObservationOutcome outcome,
			Reason reason) {
		this.observation.record(new ObservePlaceEnrichmentConsumerUseCase.Event(
				stage, outcome, reason, Duration.ZERO, 1));
	}

	private static boolean isTerminal(JobStatus status) {
		return status == JobStatus.READY || status == JobStatus.PARTIAL
				|| status == JobStatus.FAILED;
	}

	private static MapFirstDiagnosticEvent.Outcome terminalDiagnosticOutcome(JobStatus status) {
		return switch (status) {
			case READY -> MapFirstDiagnosticEvent.Outcome.READY;
			case PARTIAL -> MapFirstDiagnosticEvent.Outcome.PARTIAL;
			default -> MapFirstDiagnosticEvent.Outcome.FAILED;
		};
	}

	private static void diagnostic(Branch branch, MapFirstDiagnosticEvent.Outcome outcome, MapFirstDiagnosticEvent.Reason reason) {
		MapFirstDiagnosticEvent.Stage stage = switch (branch ){
			case RETRY_PUBLISH -> MapFirstDiagnosticEvent.Stage.PUBLISH;
			case RETRY_MARK, CONSUMER_PERSIST -> MapFirstDiagnosticEvent.Stage.TRANSACTION;
			case RETRY_REREAD, FINAL_REREAD, RECONCILE -> MapFirstDiagnosticEvent.Stage.RECONCILIATION;
			default -> MapFirstDiagnosticEvent.Stage.CONSUMER;
		};
		MapFirstDiagnosticContext.report(stage, branch, outcome, reason);
	}

	private UUID nextId() {
		return Objects.requireNonNull(this.identifiers.get(), "generated identifier");
	}

	private enum Action {
		RETRY,
		SNAPSHOT,
		FAILED
	}

	private record Evaluation(
			Action action,
			SnapshotStatus snapshotStatus,
			JobTerminalReason partialReason,
			AttemptStatus attemptStatus,
			AttemptReason attemptReason,
			JobTerminalReason jobReason,
			int retryDelaySeconds) {

		private static Evaluation retry(AttemptReason reason, int delay) {
			return new Evaluation(Action.RETRY, null, null, null, reason, null, delay);
		}

		private static Evaluation snapshot(
				SnapshotStatus status, JobTerminalReason partialReason) {
			return new Evaluation(Action.SNAPSHOT, status, partialReason,
					null, null, null, 0);
		}

		private static Evaluation failed(
				AttemptStatus status, AttemptReason reason, JobTerminalReason jobReason) {
			return new Evaluation(Action.FAILED, null, null, status, reason, jobReason, 0);
		}
	}

	private record PublishAttempt(
			PublishResult result, HoldReason reason) {
	}
}
