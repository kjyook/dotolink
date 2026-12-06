package com.pinpop.placeenrichment.application.service.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates;
import com.pinpop.placeimage.application.port.in.PlaceImages;
import com.pinpop.placeimage.application.port.in.PlaceImageCollectionUseCase;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Consumption;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldResolution;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldState;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Attempt;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.AttemptLease;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.ProviderObservation;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.RetryPending;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Failure;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.FailureReason;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Result;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.SubmissionAccessFailure;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Claimed;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.DatabaseAccessFailure;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Decision;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.PublishRetry;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.RetryCause;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Snapshot;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.Terminal;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.TransportPoison;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RetrievalMethod;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SourceKind;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryPolicy;
import com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstProviderFailure;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes;
import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;

class PlaceEnrichmentConsumerServiceTest {

	private static final UUID JOB_ID = new UUID(0, 1);

	private static final UUID PLACE_ID = new UUID(0, 2);

	private static final UUID TOKEN = new UUID(0, 3);

	private static final Instant REQUESTED = Instant.parse("2026-09-03T00:00:00Z");

	private static final Instant OBSERVED = Instant.parse("2026-09-03T00:01:00Z");

	private static final ConsumePlaceEnrichmentJobUseCase.Request REQUEST =
			new ConsumePlaceEnrichmentJobUseCase.Request(JOB_ID, "12345", REQUESTED);

	@Test
	void mapFirstFailureMappingRetriesOnlyTransientZeroUsableAndExhaustsAttemptThree() {
		for (ModelInferenceFailureReason reason : ModelInferenceFailureReason.values()) {
			for (boolean retryable : List.of(false, true)) {
				MapFirstProviderFailure failure = modelFailure(reason, retryable);
				for (int attempt : List.of(1, 3)) {
					var transactions = new TestTransactions(mapClaimed(attempt));
					transactions.snapshot = new Snapshot(Optional.of(mapClaimed(attempt).lease().job()), Optional.of(mapClaimed(attempt).lease().attempt()));
					var publisher = new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);
					var research = new TestResearch(cleanEmpty());
					var result = service(transactions, research, publisher, (lease, place, now, budget) ->
							new MapFirstWorkerPort.Run(new MapFirstCompletionPolicy.Result(
									MapFirstCompletionPolicy.candidate(List.of()), List.of(), List.of(), List.of(), failure.hardStop()), List.of(), failure)).consume(REQUEST);
					boolean retry = failure.retryable() && !failure.hardStop()
							&& List.of(ModelInferenceFailureReason.TIMED_OUT, ModelInferenceFailureReason.RATE_LIMITED, ModelInferenceFailureReason.TRANSPORT_FAILED).contains(reason);
					if (retry && attempt == 1) {
						assertThat(result).isEqualTo(Consumption.ack());
						assertThat(transactions.retryPending.retryDelaySeconds()).isEqualTo(60);
						assertThat(transactions.retryPending.reason()).isEqualTo(PlaceEnrichmentConsumerService.mapFirstReason(failure));
						assertThat(publisher.calls).isOne();
					}
					else {
						assertThat(result).isEqualTo(Consumption.reject());
						assertThat(transactions.failed.attemptStatus()).isEqualTo(retry ? AttemptStatus.FAILED_EXHAUSTED : AttemptStatus.FAILED_PERMANENT);
						assertThat(transactions.failed.jobReason()).isEqualTo(retry ? JobTerminalReason.ATTEMPT_EXHAUSTED : JobTerminalReason.PROVIDER_PERMANENT_FAILURE);
						assertThat(publisher.calls).isZero();
					}
					assertThat(transactions.terminalResult).isNull();
					assertThat(research.calls).isZero();
				}
			}
		}
	}

	@Test
	void mapFirstZeroUsableCallerStopPreservesFencedRecoveryWithoutTerminalWriteOrPublish() {
		for (var reason : List.of(MapFirstProviderFailure.Reason.DEADLINE,
				MapFirstProviderFailure.Reason.CALLER_CANCELLED, MapFirstProviderFailure.Reason.CANCELLED)) {
			var transactions = new TestTransactions(mapClaimed(1));
			transactions.snapshot = new Snapshot(Optional.of(mapClaimed(1).lease().job()), Optional.of(mapClaimed(1).lease().attempt()));
			var publisher = new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);
			var calls = new AtomicInteger();
			var failure = new MapFirstProviderFailure(reason, false, true);
			var service = service(transactions, new TestResearch(cleanEmpty()), publisher, (lease, place, now, budget) -> {
				calls.incrementAndGet();
				if (reason == MapFirstProviderFailure.Reason.CANCELLED) Thread.currentThread().interrupt();
				return new MapFirstWorkerPort.Run(new MapFirstCompletionPolicy.Result(
						MapFirstCompletionPolicy.candidate(List.of()), List.of(), List.of(), List.of(), true), List.of(), failure);
			});
			try {
				var result = service.consume(REQUEST);
				assertThat(result.outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
				assertThat(result.holdState()).isEqualTo(new HoldState(JOB_ID, 1, TOKEN, HoldState.Kind.FINAL_WRITE));
				assertThat(service.reconcile(result.holdState()).status()).isEqualTo(HoldResolution.Status.NACK_REQUEUE);
				assertThat(transactions.failed).isNull();
				assertThat(transactions.retryPending).isNull();
				assertThat(transactions.terminalResult).isNull();
				assertThat(publisher.calls).isZero();
				assertThat(calls).hasValue(1);
			}
			finally { Thread.interrupted(); }
		}
	}

	@Test
	void mapFirstFinalCompletionIgnoresWarningsButHardStopKeepsValidSubsetPartial() {
		for (boolean hardStop : List.of(false, true)) {
			var transactions = new TestTransactions(mapClaimed(1));
			var failure = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.TIMEOUT, !hardStop, hardStop);
			var run = mapRun(failure);
			assertThat(service(transactions, new TestResearch(cleanEmpty()), new TestPublisher(
					PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED), (lease, place, now, budget) -> run).consume(REQUEST)).isEqualTo(Consumption.ack());
			assertThat(transactions.terminalResult.mapFirst().facts()).hasSize(4);
			assertThat(transactions.terminalResult.mapFirst().warnings()).isNotEmpty();
			assertThat(transactions.terminalResult.attemptStatus()).isEqualTo(hardStop ? AttemptStatus.PARTIAL : AttemptStatus.SUCCEEDED);
			assertThat(transactions.retryPending).isNull();
		}
	}

	@Test
	void mapFirstUnavailableAndDatabaseFailureNeverAcknowledgeUncommittedResult() {
		var transactions = new TestTransactions(mapClaimed(1));
		transactions.snapshot = new Snapshot(Optional.of(mapClaimed(1).lease().job()), Optional.of(mapClaimed(1).lease().attempt()));
		var called = new AtomicInteger();
		var disabled = new MapFirstWorkerPort() {
			@Override public boolean ready() { return false; }
			@Override public Run execute(AttemptLease lease, ProviderObservation place, Instant now, java.time.Duration budget) { called.incrementAndGet(); return mapRun(null); }
		};
		assertThat(service(transactions, new TestResearch(cleanEmpty()), new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED), disabled)
				.consume(REQUEST).holdReason()).isEqualTo(HoldReason.PROVIDER_NOT_READY);
		assertThat(called).hasValue(0);
		transactions.persistFailure = new DatabaseAccessFailure();
		assertThat(service(transactions, new TestResearch(cleanEmpty()), new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED),
				(lease, place, now, budget) -> mapRun(null)).consume(REQUEST).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
	}

	private static MapFirstProviderFailure modelFailure(ModelInferenceFailureReason reason, boolean retryable) {
		var mapped = switch (reason) {
			case TIMED_OUT -> MapFirstProviderFailure.Reason.TIMEOUT;
			case TRANSPORT_FAILED -> MapFirstProviderFailure.Reason.TRANSPORT_FAILED;
			case RATE_LIMITED -> MapFirstProviderFailure.Reason.RATE_LIMITED;
			default -> MapFirstProviderFailure.Reason.valueOf(reason.name());
		};
		boolean stop = switch (reason) { case DISABLED, MISCONFIGURED, SAFETY_BLOCKED, CANCELLED -> true;
			case TIMED_OUT, RATE_LIMITED -> !retryable; default -> false; };
		return new MapFirstProviderFailure(mapped, retryable, stop);
	}

    private static MapFirstImageCandidates.Selection imageSelection() {
        var source=java.net.URI.create("https://source.example.org/page");
        return MapFirstImageCandidates.select(List.of(source), List.of(MapFirstImageCandidates.capture(
            source,MapFirstImageCandidates.Layer.EXTRACT,
            "본문 ![정원](https://images.example.org/private-path/image.jpg?signature=worker-sentinel)",List.of())));
    }
    private static MapFirstWorkerPort.Run withImages(MapFirstWorkerPort.Run run, MapFirstImageCandidates.Selection images) {
        return new MapFirstWorkerPort.Run(run.result(),run.sources(),run.failure(),images);
    }
    @Test void imageFailuresCannotChangeConfirmedTextAckAndAllCandidateOwnersRelease() {
        for (boolean throwImageFailure:List.of(false,true)) {
            var transactions=new TestTransactions(mapClaimed(1));
            var publisher=new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);
            var research=new TestResearch(cleanEmpty()); var calls=new AtomicInteger();
            var selection=imageSelection(); var retained=new java.util.ArrayList<PlaceImages.Candidate>();
            var service=service(transactions,research,publisher,(lease,place,now,budget)->withImages(mapRun(null),selection),
                (place,delivery,candidates)->{
                    assertThat(transactions.terminalResult).isNotNull();
                    assertThat(place).isEqualTo(PLACE_ID); assertThat(delivery).isEqualTo(JOB_ID);
                    calls.incrementAndGet();retained.addAll(candidates);
                    if (throwImageFailure) throw new IllegalStateException("image-private-worker-sentinel");
                    return new PlaceImages.Result(PlaceImages.Status.FAILED,0,"STORAGE");
                });
            assertThat(service.consume(REQUEST)).isEqualTo(Consumption.ack());
            assertThat(calls).hasValue(1);assertThat(research.calls).isZero();assertThat(publisher.calls).isZero();
            assertThat(selection.candidates()).isEmpty();
            assertThat(retained).allSatisfy(c->{assertThat(c.image()).isNull();assertThat(c.sourcePage()).isNull();});
            assertThat(transactions.terminalResult.toString()).doesNotContain("worker-sentinel","images.example.org");
        }
    }
    @Test void retryLeaseLossCancellationAndUnconfirmedTextReleaseWithoutImageIo() {
        for (String branch:List.of("retry","lease","cancel","database","snapshot")) {
            var transactions=new TestTransactions(mapClaimed(1));
            transactions.snapshot=new Snapshot(Optional.of(mapClaimed(1).lease().job()),Optional.of(mapClaimed(1).lease().attempt()));
            var publisher=new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);
            var selection=imageSelection();var imageCalls=new AtomicInteger();
            if (branch.equals("database")) transactions.persistFailure=new DatabaseAccessFailure();
            var service=service(transactions,new TestResearch(cleanEmpty()),publisher,(lease,place,now,budget)->{
                if (branch.equals("retry") || branch.equals("cancel") || branch.equals("lease")) {
                    var reason=branch.equals("retry") ? MapFirstProviderFailure.Reason.TIMEOUT : branch.equals("lease")
                        ? MapFirstProviderFailure.Reason.LEASE_LOST : MapFirstProviderFailure.Reason.CALLER_CANCELLED;
                    var failure=new MapFirstProviderFailure(reason,branch.equals("retry"),!branch.equals("retry"));
                    return new MapFirstWorkerPort.Run(new MapFirstCompletionPolicy.Result(MapFirstCompletionPolicy.candidate(List.of()),
                        List.of(),List.of(),List.of(),failure.hardStop()),List.of(),failure,selection);
                }
                var run=mapRun(null);
                return new MapFirstWorkerPort.Run(run.result(),branch.equals("snapshot") ? List.of() : run.sources(),null,selection);
            },(place,delivery,candidates)->{imageCalls.incrementAndGet();throw new AssertionError("unexpected image I/O");});
            service.consume(REQUEST);
            assertThat(imageCalls).hasValue(0);assertThat(selection.candidates()).isEmpty();
            assertThat(publisher.calls).isEqualTo(branch.equals("retry") ? 1 : 0);
        }
    }
    @Test void terminalFailureMayCollectButCannotChangeTextRejectAndEnabledEmptyIsDistinctFromOff() {
        var transactions=new TestTransactions(mapClaimed(1));var selection=imageSelection();var calls=new AtomicInteger();
        var failure=new MapFirstProviderFailure(MapFirstProviderFailure.Reason.TAVILY_CLIENT_ERROR,false,true);
        var service=service(transactions,new TestResearch(cleanEmpty()),new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED),
            (lease,place,now,budget)->new MapFirstWorkerPort.Run(new MapFirstCompletionPolicy.Result(MapFirstCompletionPolicy.candidate(List.of()),
                List.of(),List.of(),List.of(),true),List.of(),failure,selection),
            (place,delivery,candidates)->{assertThat(transactions.failed).isNotNull();calls.incrementAndGet();throw new IllegalStateException();});
        assertThat(service.consume(REQUEST)).isEqualTo(Consumption.reject());assertThat(calls).hasValue(1);assertThat(selection.candidates()).isEmpty();
        for (boolean enabled:List.of(false,true)) {
            var count=new AtomicInteger();
            var selected=enabled ? MapFirstImageCandidates.empty() : null;
            var next=service(new TestTransactions(mapClaimed(1)),new TestResearch(cleanEmpty()),new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED),
                (lease,place,now,budget)->withImages(mapRun(null),selected),
                (place,delivery,candidates)->{assertThat(candidates).isEmpty();count.incrementAndGet();return new PlaceImages.Result(PlaceImages.Status.EMPTY,0,"NO_IMAGE");});
            assertThat(next.consume(REQUEST)).isEqualTo(Consumption.ack());assertThat(count).hasValue(enabled ? 1 : 0);
        }
    }
    @Test void terminalRedeliveryAndHeldReconciliationOnlyRecoverStateWithoutProviderCalls() {
        for (JobStatus status:List.of(JobStatus.READY,JobStatus.PARTIAL,JobStatus.FAILED)) {
            var old=terminalJob(status);
            var terminal=new Job(old.id(),old.providerPlaceId(),old.providerPlaceExternalId(),old.status(),old.requestedAt(),old.nextAttemptAt(),
                old.attemptCount(),old.processingFence(),old.processingToken(),old.processingUntil(),old.terminalReason(),old.terminalAt(),2,0);
            var transactions=new TestTransactions(new Terminal(status));transactions.snapshot=new Snapshot(Optional.of(terminal),Optional.empty());
            var calls=new AtomicInteger();var research=new TestResearch(cleanEmpty());var publisher=new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);
            PlaceImageCollectionUseCase images=new PlaceImageCollectionUseCase() {
                public PlaceImages.Result collect(UUID p,UUID d,List<PlaceImages.Candidate> candidates){throw new AssertionError("terminal image collection");}
                public void recover(UUID p,UUID d){assertThat(p).isEqualTo(PLACE_ID);assertThat(d).isEqualTo(JOB_ID);calls.incrementAndGet();throw new IllegalStateException("private-recovery-sentinel");}
            };
            var service=service(transactions,research,publisher,(lease,place,now,budget)->{throw new AssertionError("terminal provider");},images);
            assertThat(service.consume(REQUEST)).isEqualTo(status==JobStatus.FAILED ? Consumption.reject() : Consumption.ack());
            assertThat(service.reconcile(new HoldState(JOB_ID,1,TOKEN,HoldState.Kind.FINAL_WRITE)).status())
                .isEqualTo(status==JobStatus.FAILED ? HoldResolution.Status.REJECT_NO_REQUEUE : HoldResolution.Status.ACK);
            assertThat(calls).hasValue(2);assertThat(research.calls).isZero();assertThat(publisher.calls).isZero();
        }
    }

	private static Claimed mapClaimed(int number) {
		var legacy = claimed(number); var old = legacy.lease().job();
		var job = new Job(old.id(), old.providerPlaceId(), old.providerPlaceExternalId(), old.status(), old.requestedAt(), old.nextAttemptAt(),
				old.attemptCount(), old.processingFence(), old.processingToken(), old.processingUntil(), old.terminalReason(), old.terminalAt(), 2, 0);
		return new Claimed(new AttemptLease(job, legacy.lease().attempt(), legacy.lease().databaseNow()), legacy.observation(), legacy.observedAt());
	}

	private static MapFirstWorkerPort.Run mapRun(MapFirstProviderFailure failure) {
		var source = new MapFirstTypes.SourceDocument("S1", java.net.URI.create("https://example.org/synthetic"), "합성 자료", "합성 원문", null, 0);
		var fields = List.of(MapFirstTypes.Field.MENU, MapFirstTypes.Field.PRICE, MapFirstTypes.Field.PARKING, MapFirstTypes.Field.BUSINESS_HOURS, MapFirstTypes.Field.FEATURE_REVIEW);
		var facts = fields.stream().map(field -> new MapFirstTypes.CandidateFact(field.name(), field, "합성 값", List.of(new MapFirstTypes.EvidenceLocator("S1", "합성 원문")))).toList();
		return new MapFirstWorkerPort.Run(new MapFirstCompletionPolicy.Result(MapFirstCompletionPolicy.candidate(facts), List.of(),
				List.of(new MapFirstCompletionPolicy.Warning(MapFirstCompletionPolicy.WarningCode.STAGE_FAILURE, null)), List.of(), failure != null && failure.hardStop()),
				List.of(new MapFirstWorkerPort.Source(source, "TAVILY_EXTRACT")), failure);
	}

	@Test
	void transportPoisonAndTerminalDuplicatesNeverCallProvider() {
		TestResearch research = new TestResearch(cleanEmpty());
		TestTransactions transactions = new TestTransactions(new TransportPoison());
		TestPublisher publisher = new TestPublisher(
				PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);
		assertThat(service(transactions, research, publisher).consume(REQUEST))
				.isEqualTo(Consumption.reject());
		assertThat(research.calls).isZero();
		assertThat(publisher.calls).isZero();

		for (JobStatus status : List.of(JobStatus.READY, JobStatus.PARTIAL)) {
			transactions.decision = new Terminal(status);
			assertThat(service(transactions, research, publisher).consume(REQUEST))
					.isEqualTo(Consumption.ack());
		}
		transactions.decision = new Terminal(JobStatus.FAILED);
		assertThat(service(transactions, research, publisher).consume(REQUEST))
				.isEqualTo(Consumption.reject());
		assertThat(research.calls).isZero();
	}

	@Test
	void preDecisionDatabaseFailurePublishesCurrentRetryBeforeAck() {
		TestTransactions transactions = new TestTransactions(null);
		transactions.decideFailure = new DatabaseAccessFailure();
		TestPublisher confirmed = new TestPublisher(
				PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);

		assertThat(service(transactions, new TestResearch(cleanEmpty()), confirmed)
				.consume(REQUEST)).isEqualTo(Consumption.ack());
		assertThat(confirmed.calls).isEqualTo(1);
		assertThat(confirmed.lastRequest.requestedAt()).isEqualTo(REQUESTED);
		assertThat(confirmed.lastRoute)
				.isEqualTo(PlaceEnrichmentMessagePublisherPort.Route.RETRY_60_SECONDS);

		TestPublisher unknown = new TestPublisher(
				PlaceEnrichmentMessagePublisherPort.PublishResult.PUBLISH_TIMEOUT);
		assertThat(service(transactions, new TestResearch(cleanEmpty()), unknown)
				.consume(REQUEST)).isEqualTo(Consumption.hold(HoldReason.PUBLISH_TIMEOUT));
		for (PlaceEnrichmentMessagePublisherPort.PublishResult result : List.of(
				PlaceEnrichmentMessagePublisherPort.PublishResult.PUBLISH_NACK,
				PlaceEnrichmentMessagePublisherPort.PublishResult.PUBLISH_RETURNED,
				PlaceEnrichmentMessagePublisherPort.PublishResult.PUBLISH_UNKNOWN)) {
			assertThat(service(transactions, new TestResearch(cleanEmpty()),
					new TestPublisher(result)).consume(REQUEST))
					.isEqualTo(Consumption.hold(HoldReason.valueOf(result.telemetryReason())));
		}
	}

	@Test
	void retryPendingRecoveryPrecedesClaimAndCommitsPublishedAfterKnownConfirm() {
		TestTransactions transactions = new TestTransactions(
				new PublishRetry(RetryCause.RETRY_PENDING, 1));
		TestPublisher publisher = new TestPublisher(
				PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);
		TestResearch research = new TestResearch(cleanEmpty());

		assertThat(service(transactions, research, publisher).consume(REQUEST))
				.isEqualTo(Consumption.ack());
		assertThat(transactions.markRetryPublishedCalls).isEqualTo(1);
		assertThat(publisher.calls).isEqualTo(1);
		assertThat(research.calls).isZero();
	}

	@Test
	void knownConfirmWithStillPendingAuthoritativeRereadHoldsForExplicitNack() {
		TestTransactions transactions = new TestTransactions(
				new PublishRetry(RetryCause.RETRY_PENDING, 1));
		transactions.markRetryPublished = false;
		transactions.snapshot = retryPendingSnapshot();

		assertThat(service(transactions, new TestResearch(cleanEmpty()),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).satisfies(held -> {
					assertThat(held.outcome()).isEqualTo(
							ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
					assertThat(held.holdReason()).isEqualTo(HoldReason.DATABASE_NOT_READY);
					assertThat(held.holdState().kind()).isEqualTo(
							ConsumePlaceEnrichmentJobUseCase.HoldState.Kind.RETRY_PUBLISH_UPDATE);
				});
	}

	@Test
	void knownConfirmUpdateFailureUsesAuthoritativePublishedOrTerminalDisposition() {
		TestTransactions published = new TestTransactions(
				new PublishRetry(RetryCause.RETRY_PENDING, 1));
		published.markRetryPublishedFailure = new DatabaseAccessFailure();
		published.snapshot = retryPublishedSnapshot();
		assertThat(service(published, new TestResearch(cleanEmpty()),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.ack());

		TestTransactions failed = new TestTransactions(
				new PublishRetry(RetryCause.RETRY_PENDING, 1));
		failed.markRetryPublished = false;
		failed.snapshot = new Snapshot(Optional.of(terminalJob(JobStatus.FAILED)), Optional.empty());
		assertThat(service(failed, new TestResearch(cleanEmpty()),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.reject());
	}

	@Test
	void activeNotDueAndExpiredRecoveryRepublishWithoutProviderAttempt() {
		for (RetryCause cause : List.of(
				RetryCause.ACTIVE_CLAIM, RetryCause.NOT_DUE, RetryCause.EXPIRED_LEASE)) {
			TestTransactions transactions = new TestTransactions(new PublishRetry(cause, 0));
			TestResearch research = new TestResearch(cleanEmpty());
			assertThat(service(transactions, research,
					new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
					.consume(REQUEST)).isEqualTo(Consumption.ack());
			assertThat(research.calls).isZero();
		}
	}

	@Test
	void cleanProviderResultPersistsReadyWithCapturedDatabaseTimestampBeforeAck() {
		TestTransactions transactions = new TestTransactions(claimed(1));
		TestResearch research = new TestResearch(usableClean());

		assertThat(service(transactions, research,
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.ack());
		assertThat(research.calls).isEqualTo(1);
		assertThat(research.lastRequest.observedAt()).isEqualTo(OBSERVED);
		assertThat(research.lastExecution)
				.isEqualTo(new PlaceResearchTypes.ExecutionContext(JOB_ID, 1, TOKEN));
		assertThat(research.lastBudgetMillis).isBetween(1L, 180_000L);
		assertThat(transactions.terminalResult.aggregate().researchedAt()).isEqualTo(OBSERVED);
		assertThat(transactions.terminalResult.aggregate().citations())
				.allSatisfy(citation -> assertThat(citation.observedAt()).isEqualTo(OBSERVED));
		assertThat(transactions.terminalResult.attemptStatus())
				.isEqualTo(AttemptStatus.SUCCEEDED);
	}

	@Test
	void usableSiblingPlusRetryableFailureImmediatelyPersistsPartialWithoutRetry() {
		TestTransactions transactions = new TestTransactions(claimed(1));
		TestResearch research = new TestResearch(new Result(
				usableGeneral(), failed(FailureReason.PROVIDER_SERVER_ERROR, true, 60)));
		TestPublisher publisher = new TestPublisher(
				PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);

		assertThat(service(transactions, research, publisher).consume(REQUEST))
				.isEqualTo(Consumption.ack());
		assertThat(transactions.terminalResult.attemptStatus())
				.isEqualTo(AttemptStatus.PARTIAL);
		assertThat(transactions.terminalResult.attemptReason())
				.isEqualTo(AttemptReason.STAGE_FAILED);
		assertThat(transactions.retryPending).isNull();
		assertThat(publisher.calls).isZero();
	}

	@Test
	void usableRetryableAndPermanentSiblingsAreDirectionIndependentOnEveryAttempt() {
		List<Failure> failures = List.of(
				new Failure(FailureReason.PROVIDER_SERVER_ERROR, true, 60),
				new Failure(FailureReason.PROVIDER_CLIENT_ERROR, false, 0));
		for (int attempt = 1; attempt <= 3; attempt++) {
			for (boolean generalSurvives : List.of(false, true)) {
				for (Failure failure : failures) {
					StageResult failed = StageResult.failed(failure);
					Result mixed = generalSurvives
							? new Result(usableGeneral(), failed)
							: new Result(failed, usableHours());
					TestTransactions transactions = new TestTransactions(claimed(attempt));
					TestPublisher publisher = new TestPublisher(
							PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED);

					assertThat(service(transactions, new TestResearch(mixed), publisher)
							.consume(REQUEST)).isEqualTo(Consumption.ack());
					assertThat(transactions.terminalResult.attemptStatus())
							.isEqualTo(AttemptStatus.PARTIAL);
					assertThat(transactions.terminalResult.attemptReason())
							.isEqualTo(AttemptReason.STAGE_FAILED);
					assertThat(transactions.retryPending).isNull();
					assertThat(publisher.calls).isZero();
				}
			}
		}
	}

	@Test
	void zeroUsableRetryableRetriesAttemptsOneTwoAndExhaustsAttemptThree() {
		Result retryable = new Result(
				failed(FailureReason.PROVIDER_SERVER_ERROR, true, 120), notFound());
		TestTransactions first = new TestTransactions(claimed(1));
		assertThat(service(first, new TestResearch(retryable),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.ack());
		assertThat(first.retryPending.reason()).isEqualTo(AttemptReason.PROVIDER_SERVER_ERROR);
		assertThat(first.retryPending.retryDelaySeconds()).isEqualTo(120);

		TestTransactions third = new TestTransactions(claimed(3));
		assertThat(service(third, new TestResearch(retryable),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.reject());
		assertThat(third.failed.attemptStatus()).isEqualTo(AttemptStatus.FAILED_EXHAUSTED);
		assertThat(third.failed.jobReason())
				.isEqualTo(JobTerminalReason.ATTEMPT_EXHAUSTED);
	}

	@Test
	void zeroUsableConflictRetryPriorityChangesOnlyAtFinalAttempt() {
		Result mixed = new Result(
				new StageResult(StageStatus.CONFLICTED, List.of(), null, false, false),
				failed(FailureReason.PROVIDER_TIMEOUT, true, 60));
		TestTransactions first = new TestTransactions(claimed(1));
		assertThat(service(first, new TestResearch(mixed),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.ack());
		assertThat(first.retryPending.reason()).isEqualTo(AttemptReason.PROVIDER_TIMEOUT);

		TestTransactions third = new TestTransactions(claimed(3));
		assertThat(service(third, new TestResearch(mixed),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.ack());
		assertThat(third.terminalResult.attemptStatus()).isEqualTo(AttemptStatus.PARTIAL);
		assertThat(third.terminalResult.attemptReason()).isEqualTo(AttemptReason.STAGE_FAILED);
	}

	@Test
	void zeroUsableMixedPriorityIsDirectionIndependentOnEveryAttempt() {
		StageResult conflict = new StageResult(
				StageStatus.CONFLICTED, List.of(), null, false, false);
		StageResult retryable = failed(FailureReason.PROVIDER_TIMEOUT, true, 60);
		StageResult permanent = failed(FailureReason.PROVIDER_CLIENT_ERROR, false, 0);
		for (int attempt = 1; attempt <= 3; attempt++) {
			for (boolean reverse : List.of(false, true)) {
				Result conflictRetry = pair(conflict, retryable, reverse);
				TestTransactions conflictTransactions =
						new TestTransactions(claimed(attempt));
				assertThat(service(conflictTransactions, new TestResearch(conflictRetry),
						new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
						.consume(REQUEST)).isEqualTo(Consumption.ack());
				if (attempt < 3) {
					assertThat(conflictTransactions.retryPending.reason())
							.isEqualTo(AttemptReason.PROVIDER_TIMEOUT);
				}
				else {
					assertThat(conflictTransactions.terminalResult.attemptStatus())
							.isEqualTo(AttemptStatus.PARTIAL);
				}

				Result retryPermanent = pair(retryable, permanent, reverse);
				TestTransactions retryTransactions = new TestTransactions(claimed(attempt));
				Consumption retryDisposition = service(retryTransactions,
						new TestResearch(retryPermanent),
						new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
						.consume(REQUEST);
				if (attempt < 3) {
					assertThat(retryDisposition).isEqualTo(Consumption.ack());
					assertThat(retryTransactions.retryPending.reason())
							.isEqualTo(AttemptReason.PROVIDER_TIMEOUT);
				}
				else {
					assertThat(retryDisposition).isEqualTo(Consumption.reject());
					assertThat(retryTransactions.failed.attemptStatus())
							.isEqualTo(AttemptStatus.FAILED_EXHAUSTED);
				}

				Result conflictPermanent = pair(conflict, permanent, reverse);
				TestTransactions permanentTransactions =
						new TestTransactions(claimed(attempt));
				assertThat(service(permanentTransactions, new TestResearch(conflictPermanent),
						new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
						.consume(REQUEST)).isEqualTo(Consumption.ack());
				assertThat(permanentTransactions.terminalResult.attemptStatus())
						.isEqualTo(AttemptStatus.PARTIAL);
			}
		}
	}

	@Test
	void finalCommitUnknownRereadsTerminalOrHoldsSameFenceWithoutAnotherProviderCall() {
		TestTransactions terminal = new TestTransactions(claimed(1));
		terminal.persistFailure = new DatabaseAccessFailure();
		terminal.snapshot = new Snapshot(Optional.of(terminalJob(JobStatus.READY)), Optional.empty());
		TestResearch terminalResearch = new TestResearch(usableClean());
		assertThat(service(terminal, terminalResearch,
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.ack());
		assertThat(terminalResearch.calls).isEqualTo(1);

		TestTransactions sameFence = new TestTransactions(claimed(1));
		sameFence.persistFailure = new DatabaseAccessFailure();
		sameFence.snapshot = processingSnapshot();
		TestResearch heldResearch = new TestResearch(usableClean());
		assertThat(service(sameFence, heldResearch,
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).satisfies(held -> {
					assertThat(held.holdReason()).isEqualTo(HoldReason.UNEXPECTED_INTERNAL);
					assertThat(held.holdState().kind()).isEqualTo(
							ConsumePlaceEnrichmentJobUseCase.HoldState.Kind.FINAL_WRITE);
				});
		assertThat(heldResearch.calls).isEqualTo(1);
	}

	@Test
	void caughtUnexpectedAndUnreadableFinalStateUseTypedHoldWithoutExtraProviderCall() {
		TestTransactions preClaim = new TestTransactions(null);
		preClaim.decideFailure = new IllegalStateException("sanitized by boundary");
		assertThat(service(preClaim, new TestResearch(cleanEmpty()),
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.hold(HoldReason.UNEXPECTED_INTERNAL));

		TestTransactions postClaim = new TestTransactions(claimed(1));
		PlaceResearchPort unexpected = ignored -> {
			throw new IllegalStateException("sanitized by boundary");
		};
		assertThat(service(postClaim, unexpected,
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.hold(HoldReason.UNEXPECTED_INTERNAL));

		TestTransactions researchDatabase = new TestTransactions(claimed(1));
		PlaceResearchPort submissionUnavailable = ignored -> {
			throw new SubmissionAccessFailure();
		};
		assertThat(service(researchDatabase, submissionUnavailable,
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).isEqualTo(Consumption.hold(HoldReason.DATABASE_NOT_READY));
		assertThat(researchDatabase.failed).isNull();
		assertThat(researchDatabase.terminalResult).isNull();

		TestTransactions unreadable = new TestTransactions(claimed(1));
		unreadable.persistFailure = new DatabaseAccessFailure();
		unreadable.rereadFailure = new DatabaseAccessFailure();
		TestResearch research = new TestResearch(usableClean());
		assertThat(service(unreadable, research,
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED))
				.consume(REQUEST)).satisfies(held -> {
					assertThat(held.holdReason()).isEqualTo(HoldReason.DATABASE_NOT_READY);
					assertThat(held.holdState().kind()).isEqualTo(
							ConsumePlaceEnrichmentJobUseCase.HoldState.Kind.FINAL_WRITE);
				});
		assertThat(research.calls).isEqualTo(1);
	}

	@Test
	void heldStateReconciliationNeverCallsProviderAndClosesOnlyFromAuthoritativeState() {
		TestTransactions transactions = new TestTransactions(null);
		TestResearch research = new TestResearch(usableClean());
		PlaceEnrichmentConsumerService service = service(transactions, research,
				new TestPublisher(PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED));
		HoldState state = new HoldState(JOB_ID, 1L, TOKEN, HoldState.Kind.FINAL_WRITE);

		transactions.rereadFailure = new DatabaseAccessFailure();
		assertThat(service.reconcile(state)).isEqualTo(
				HoldResolution.retry(HoldReason.DATABASE_NOT_READY));
		transactions.rereadFailure = null;
		transactions.snapshot = new Snapshot(Optional.of(terminalJob(JobStatus.READY)),
				Optional.empty());
		assertThat(service.reconcile(state)).isEqualTo(
				HoldResolution.resolved(HoldResolution.Status.ACK));
		transactions.snapshot = processingSnapshot();
		assertThat(service.reconcile(state)).isEqualTo(
				HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE));

		HoldState retryUpdate = new HoldState(JOB_ID, 1L, null,
				HoldState.Kind.RETRY_PUBLISH_UPDATE);
		transactions.snapshot = retryPublishedSnapshot();
		assertThat(service.reconcile(retryUpdate)).isEqualTo(
				HoldResolution.resolved(HoldResolution.Status.ACK));
		transactions.snapshot = retryPendingSnapshot();
		assertThat(service.reconcile(retryUpdate)).isEqualTo(
				HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE));
		for (Snapshot advanced : List.of(
				processingSnapshot(2), retryPendingSnapshot(2), retryPublishedSnapshot(2))) {
			transactions.snapshot = advanced;
			assertThat(service.reconcile(retryUpdate)).isEqualTo(
					HoldResolution.resolved(HoldResolution.Status.ACK));
		}
		assertThat(research.calls).isZero();
	}

	private static PlaceEnrichmentConsumerService service(
			TestTransactions transactions, PlaceResearchPort research, TestPublisher publisher) {
		return service(transactions, research, publisher, null);
	}
	private static PlaceEnrichmentConsumerService service(
			TestTransactions transactions, PlaceResearchPort research, TestPublisher publisher, MapFirstWorkerPort worker) {
        return service(transactions,research,publisher,worker,null);
    }
    private static PlaceEnrichmentConsumerService service(TestTransactions transactions, PlaceResearchPort research,
            TestPublisher publisher, MapFirstWorkerPort worker, PlaceImageCollectionUseCase images) {
		AtomicInteger sequence = new AtomicInteger();
		return new PlaceEnrichmentConsumerService(transactions, research, publisher,
				new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(),
						() -> new UUID(2, sequence.incrementAndGet())),
				ignored -> { }, () -> new UUID(3, sequence.incrementAndGet()), worker, images);
	}

	private static Claimed claimed(int attemptNumber) {
		Job job = processingJob(attemptNumber);
		Attempt attempt = new Attempt(new UUID(0, 10 + attemptNumber), JOB_ID,
				attemptNumber, attemptNumber, TOKEN, AttemptStatus.PROCESSING,
				OBSERVED.minusSeconds(1), null, null, null);
		ProviderObservation provider = new ProviderObservation(JOB_ID, PLACE_ID,
				new UUID(0, 9), "12345", "카페 온", "서울 마포구 길 12", null,
				"카페", "https://place.map.kakao.com/12345");
		return new Claimed(new AttemptLease(job, attempt, OBSERVED.minusSeconds(1)),
				provider, OBSERVED);
	}

	private static Job processingJob(int attemptNumber) {
		return new Job(JOB_ID, PLACE_ID, "12345", JobStatus.PROCESSING, REQUESTED, null,
				attemptNumber, attemptNumber, TOKEN, OBSERVED.plusSeconds(30), null, null);
	}

	private static Job terminalJob(JobStatus status) {
		return new Job(JOB_ID, PLACE_ID, "12345", status, REQUESTED, null,
				1, 1, null, null,
				status == JobStatus.READY ? null : status == JobStatus.PARTIAL
						? JobTerminalReason.STAGE_FAILED
						: JobTerminalReason.PROVIDER_PERMANENT_FAILURE,
				OBSERVED);
	}

	private static Snapshot processingSnapshot() {
		return processingSnapshot(1);
	}

	private static Snapshot processingSnapshot(int fence) {
		Attempt attempt = new Attempt(new UUID(0, 10 + fence), JOB_ID, fence, fence, TOKEN,
				AttemptStatus.PROCESSING, OBSERVED.minusSeconds(1), null, null, null);
		return new Snapshot(Optional.of(processingJob(fence)), Optional.of(attempt));
	}

	private static Snapshot retryPendingSnapshot() {
		return retryPendingSnapshot(1);
	}

	private static Snapshot retryPendingSnapshot(int fence) {
		Job job = new Job(JOB_ID, PLACE_ID, "12345", JobStatus.RETRY_WAIT, REQUESTED,
				OBSERVED.plusSeconds(60), fence, fence, null, null, null, null);
		Attempt attempt = new Attempt(new UUID(0, 10 + fence), JOB_ID, fence, fence, TOKEN,
				AttemptStatus.RETRY_PENDING, OBSERVED.minusSeconds(2), OBSERVED.minusSeconds(1),
				OBSERVED.plusSeconds(60), AttemptReason.PROVIDER_TIMEOUT);
		return new Snapshot(Optional.of(job), Optional.of(attempt));
	}

	private static Snapshot retryPublishedSnapshot() {
		return retryPublishedSnapshot(1);
	}

	private static Snapshot retryPublishedSnapshot(int fence) {
		Job job = new Job(JOB_ID, PLACE_ID, "12345", JobStatus.RETRY_WAIT, REQUESTED,
				OBSERVED.plusSeconds(60), fence, fence, null, null, null, null);
		Attempt attempt = new Attempt(new UUID(0, 10 + fence), JOB_ID, fence, fence, TOKEN,
				AttemptStatus.RETRY_PUBLISHED, OBSERVED.minusSeconds(2),
				OBSERVED.minusSeconds(1), OBSERVED.plusSeconds(60),
				AttemptReason.PROVIDER_TIMEOUT);
		return new Snapshot(Optional.of(job), Optional.of(attempt));
	}

	private static Result usableClean() {
		return new Result(usableGeneral(), notFound());
	}

	private static StageResult usableGeneral() {
		ResearchFact.Citation citation = new ResearchFact.Citation(
				SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_SEARCH,
				"https://example.org/menu", "메뉴", null, OBSERVED);
		ResearchFact fact = new ResearchFact(
				new ResearchFact.RepresentativeMenu("말차"), List.of(citation));
		return new StageResult(StageStatus.AVAILABLE, List.of(fact), null, false, false);
	}

	private static StageResult usableHours() {
		ResearchFact.Citation citation = new ResearchFact.Citation(
				SourceKind.KAKAO_MAP_PLACE_PAGE, RetrievalMethod.TAVILY_EXTRACT,
				"https://place.map.kakao.com/12345", null, null, OBSERVED);
		List<ResearchFact.DayHours> days = java.util.Arrays.stream(ResearchFact.Day.values())
				.map(day -> new ResearchFact.DayHours(day, ResearchFact.HoursStatus.CLOSED,
						List.of(), List.of()))
				.toList();
		ResearchFact fact = new ResearchFact(
				new ResearchFact.BusinessHours("Asia/Seoul", days, List.of()),
				List.of(citation));
		return new StageResult(StageStatus.AVAILABLE, List.of(fact), null, false, false);
	}

	private static Result cleanEmpty() {
		return new Result(notFound(), notFound());
	}

	private static StageResult notFound() {
		return new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false);
	}

	private static StageResult failed(
			FailureReason reason, boolean retryable, int retryAfter) {
		return StageResult.failed(new Failure(reason, retryable, retryAfter));
	}

	private static Result pair(StageResult first, StageResult second, boolean reverse) {
		return reverse ? new Result(second, first) : new Result(first, second);
	}

	private static final class TestResearch implements PlaceResearchPort {

		private final Result result;
		private int calls;
		private PlaceResearchTypes.Request lastRequest;
		private PlaceResearchTypes.ExecutionContext lastExecution;
		private long lastBudgetMillis;

		private TestResearch(Result result) {
			this.result = result;
		}

		@Override
		public Result research(PlaceResearchTypes.Request request) {
			this.calls++;
			this.lastRequest = request;
			return this.result;
		}

		@Override
		public Result research(PlaceResearchTypes.Request request,
				PlaceResearchTypes.ExecutionContext execution, long budgetMillis) {
			this.lastExecution = execution;
			this.lastBudgetMillis = budgetMillis;
			return research(request);
		}
	}

	private static final class TestPublisher implements PlaceEnrichmentMessagePublisherPort {

		private final PublishResult result;
		private int calls;
		private PublishRequest lastRequest;
		private Route lastRoute;

		private TestPublisher(PublishResult result) {
			this.result = result;
		}

		@Override
		public PublishResult publish(PublishRequest request, Route route) {
			this.calls++;
			this.lastRequest = request;
			this.lastRoute = route;
			return this.result;
		}
	}

	private static final class TestTransactions implements PlaceEnrichmentConsumerTransactions {

		private Decision decision;
		private RuntimeException decideFailure;
		private boolean markRetryPublished = true;
		private RuntimeException markRetryPublishedFailure;
		private int markRetryPublishedCalls;
		private RetryPending retryPending;
		private FailedTransition failed;
		private TerminalResult terminalResult;
		private RuntimeException persistFailure;
		private RuntimeException rereadFailure;
		private Snapshot snapshot = processingSnapshot();

		private TestTransactions(Decision decision) {
			this.decision = decision;
		}

		@Override
		public Decision decide(ConsumePlaceEnrichmentJobUseCase.Request request,
				UUID attemptId, UUID processingToken) {
			if (this.decideFailure != null) {
				throw this.decideFailure;
			}
			return this.decision;
		}

		@Override
		public boolean markRetryPending(RetryPending transition) {
			this.retryPending = transition;
			return true;
		}

		@Override
		public boolean markRetryPublished(UUID jobId, long processingFence) {
			this.markRetryPublishedCalls++;
			if (this.markRetryPublishedFailure != null) {
				throw this.markRetryPublishedFailure;
			}
			return this.markRetryPublished;
		}

		@Override
		public boolean markFailed(FailedTransition transition) {
			this.failed = transition;
			return true;
		}

		@Override
		public boolean persist(TerminalResult result) {
			this.terminalResult = result;
			if (this.persistFailure != null) {
				throw this.persistFailure;
			}
			return true;
		}

		@Override
		public Snapshot reread(UUID jobId) {
			if (this.rereadFailure != null) {
				throw this.rereadFailure;
			}
			return this.snapshot;
		}
	}
}
