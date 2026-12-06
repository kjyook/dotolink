package com.pinpop.extractionjob.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ExtractionJobWorkerServiceTest {

	private static final Instant NOW = Instant.parse("2026-09-15T00:00:00Z");
	private static final UUID JOB = UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	@Test
	void deadlineUsesInjectedClockAndNeverDispatchesAnExpiredLease() {
		FakeStore store = new FakeStore(NOW);
		AtomicInteger providerCalls = new AtomicInteger();
		var service = new ExtractionJobWorkerService(store, command -> {
			providerCalls.incrementAndGet();
			throw new AssertionError("expired lease must not reach provider");
		}, Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		assertThat(providerCalls).hasValue(0);
		assertThat(store.dispatchMarks).hasValue(0);
		assertThat(store.failureCode)
				.isEqualTo(ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED);
	}

	@Test
	void providerDoesNotStartWhenLessThanTheFullRequestBudgetRemains() {
		FakeStore store = new FakeStore(NOW.plusSeconds(119));
		AtomicInteger providerCalls = new AtomicInteger();
		var service = new ExtractionJobWorkerService(store, command -> {
			providerCalls.incrementAndGet();
			throw new AssertionError("short Job budget must not reach provider");
		}, Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		assertThat(providerCalls).hasValue(0);
		assertThat(store.dispatchMarks).hasValue(0);
		assertThat(store.failureCode)
				.isEqualTo(ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED);
	}

	@Test
	void providerDoesNotStartWhenTheDispatchCheckpointConsumesTheFullBudget() {
		FakeStore store = new FakeStore(NOW.plusSeconds(180));
		AtomicReference<Instant> current = new AtomicReference<>(NOW);
		store.afterDispatchMark = () -> current.set(NOW.plusSeconds(61));
		Clock advancing = new Clock() {
			@Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
			@Override public Clock withZone(java.time.ZoneId zone) { return this; }
			@Override public Instant instant() { return current.get(); }
		};
		AtomicInteger providerCalls = new AtomicInteger();
		var service = new ExtractionJobWorkerService(store, command -> {
			providerCalls.incrementAndGet();
			throw new AssertionError("a delayed checkpoint must not reach provider");
		}, advancing);

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		assertThat(providerCalls).hasValue(0);
		assertThat(store.dispatchMarks).hasValue(1);
		assertThat(store.failureCode)
				.isEqualTo(ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED);
	}

	@Test
	void providerResponseUnknownClosesTheLeaseWithoutAutomaticReplay() {
		FakeStore store = new FakeStore(NOW.plusSeconds(300));
		AtomicInteger providerCalls = new AtomicInteger();
		var service = new ExtractionJobWorkerService(store, command -> {
			providerCalls.incrementAndGet();
			throw new IllegalStateException("redacted");
		}, Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		assertThat(providerCalls).hasValue(1);
		assertThat(store.dispatchMarks).hasValue(1);
		assertThat(store.failureCode)
				.isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
	}

	@Test
	void activeLeaseDefersTheDuplicateDeliveryWithoutAcknowledgingIt() {
		FakeStore store = new FakeStore(NOW.plusSeconds(300));
		store.claim = new ExtractionJobWorkerStore.Defer();
		var service = new ExtractionJobWorkerService(store, command -> {
			throw new AssertionError("active lease must not reach provider");
		}, Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.NACK_REQUEUE);
		assertThat(store.dispatchMarks).hasValue(0);
	}

	@Test
	void failedPreDispatchCheckpointRequeuesWithoutCallingTheProvider() {
		FakeStore store = new FakeStore(NOW.plusSeconds(300));
		store.dispatchAccepted = false;
		AtomicInteger providerCalls = new AtomicInteger();
		var service = new ExtractionJobWorkerService(store, command -> {
			providerCalls.incrementAndGet();
			throw new AssertionError("a rejected checkpoint must not reach provider");
		}, Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.NACK_REQUEUE);
		assertThat(providerCalls).hasValue(0);
		assertThat(store.dispatchMarks).hasValue(1);
		assertThat(store.failureCode).isNull();
	}

	@Test
	void exhaustedProviderBudgetAcknowledgesTheTerminalJobWithoutProviderCallOrReplay() {
		FakeStore store = new FakeStore(NOW.plusSeconds(300));
		store.dispatchAdmission = ExtractionJobWorkerStore.DispatchAdmission.BUDGET_EXHAUSTED;
		AtomicInteger providerCalls = new AtomicInteger();
		var service = new ExtractionJobWorkerService(store, command -> {
			providerCalls.incrementAndGet();
			throw new AssertionError("exhausted budget must not reach provider");
		}, Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		assertThat(providerCalls).hasValue(0);
		assertThat(store.dispatchMarks).hasValue(1);
		assertThat(store.failureCode).isNull();
	}

	@Test
	void rejectedPublicationClosesTheStillOwnedLeaseBeforeAck() {
		FakeStore store = new FakeStore(NOW.plusSeconds(300));
		store.publicationAccepted = false;
		var service = new ExtractionJobWorkerService(store, command ->
				new PreparedAsyncPlaceCandidateResolution(PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE,
						false, null, null), Clock.fixed(NOW, ZoneOffset.UTC));
		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
	}

	@Test
	void readyCompletionDropsSnapshotTitleTagsAndCanonicalOutputBeforePersistence()
			throws Exception {
		FakeStore store = new FakeStore(NOW.plusSeconds(300));
		var selection = new PreparedAsyncPlaceCandidateResolution.Selection(
				new PreparedAsyncPlaceCandidateResolution.Source(
						"INSTAGRAM", "https://www.instagram.com/p/ABC123/", "POST",
						"https://cdn.test/preview.jpg", "PRIVATE TITLE", List.of("PRIVATE TAG")),
				List.of(new PreparedAsyncPlaceCandidateResolution.Place(
						"pc-1", "높은산", "CANDIDATES",
						List.of(new PreparedAsyncPlaceCandidateResolution.Candidate(
								"pc-1:kakao:1", "KAKAO", "1", "높은산", "카페", "CE7",
								"카페", null, "서울 성동구", "서울 성동구 성수이로 18-1",
								new BigDecimal("127.000000000000000"),
								new BigDecimal("37.000000000000000"),
								"https://place.map.kakao.com/1", 1, "VERIFIED")))));
		var snapshot = new PreparedAsyncPlaceCandidateResolution.SnapshotReference(
				UUID.randomUUID(), new byte[32], new byte[32], new byte[32],
				"{\"privateCanonical\":true}", NOW.minusSeconds(60));
		var service = new ExtractionJobWorkerService(store, command ->
				new PreparedAsyncPlaceCandidateResolution(
						PreparedAsyncPlaceCandidateResolution.Outcome.READY,
						false, selection, snapshot), Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		String durableJson = new ObjectMapper().writeValueAsString(store.completion);
		assertThat(durableJson)
				.doesNotContain("PRIVATE TITLE", "PRIVATE TAG", "privateCanonical", "canonicalOutputJson")
				.contains("높은산");
		assertThat(store.completion.snapshotIdentity().sourceContentSha256()).hasSize(32);
		assertThat(store.completion.snapshotIdentity().extractionContractSha256()).hasSize(32);
		assertThat(store.completion.snapshotIdentity().extractionOutputSha256()).hasSize(32);
	}

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void qualityDeadlineAfterPartialSuccessPreservesOnlyVerifiedCandidates(boolean publicationAccepted) {
        UUID owner = UUID.randomUUID();
        String url = "https://www.instagram.com/p/Daegu123/";
        var success = com.pinpop.placeresolution.application.service.PlaceCandidateResolutionV2ServiceTest
            .qualityPrepared(owner, JOB.toString(), url, "CANDIDATES", false);
        var timeout = com.pinpop.placeresolution.application.service.PlaceCandidateResolutionV2ServiceTest
            .qualityPrepared(owner, JOB.toString(), url, "TIMED_OUT", true);
        var good = ((com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)success.result()).response();
        var bad = ((com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)timeout.result()).response().places().getFirst();
        var failedRow = new com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4.Place(
            "pc-2",bad.placeName(),bad.branchHint(),bad.regionHint(),bad.addressHint(),bad.contextHint(),bad.effectiveRegion(),
            bad.regionStatus(),bad.lookup(),bad.identityKind(),bad.recovery(),bad.sourceInformation());
        var mixed = new com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4(
            good.schemaVersion(),good.requestId(),good.processingPolicy(),good.input(),good.access(),good.document(),
            good.acquisition(),good.cleanup(),good.contextExtraction(),good.collectionContext(),good.sourcePresentation(),
            List.of(good.places().getFirst(),failedRow),null,"TIMED_OUT","REQUEST_DEADLINE_EXCEEDED",good.warningCodes(),true,
            com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4.Recovery.NONE);
        var store = new FakeStore(NOW.plusSeconds(300));
        store.publicationAccepted = publicationAccepted;
        store.claim = new ExtractionJobWorkerStore.Execute(new ExtractionJobWorkerStore.Lease(JOB,owner,url,1,UUID.randomUUID(),
            NOW.plusSeconds(300),NOW.plusSeconds(86400),com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2));
        var observedOutcomes = new java.util.ArrayList<com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Outcome>();
        var service = new ExtractionJobWorkerService(store, ignored -> { throw new AssertionError("legacy dispatch"); },Clock.fixed(NOW,ZoneOffset.UTC))
            .withQuality((ignored,command) -> new com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase.Prepared(
                new com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved(mixed),success.candidates(),success.snapshotReference()))
            .withObservation((stage, profile, outcome, nanos) -> {
                if (stage == com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.RESULT_COMMIT)
                    observedOutcomes.add(outcome);
            });
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(observedOutcomes).containsExactly(publicationAccepted
                ? com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Outcome.ATTEMPTED
                : com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Outcome.UNKNOWN);
        assertThat(store.completion.outcome()).isEqualTo(ExtractionJobWorkerStore.Outcome.READY);
        assertThat(store.completion.quality().inventory()).hasSize(1).allSatisfy(candidate -> assertThat(candidate.placeContextId()).isEqualTo("pc-1"));
        assertThat(store.completion.snapshotIdentity()).isNotNull();
        var retained = store.completion.quality().selection().places().get(1);
        assertThat(retained.lookup().status().name()).isEqualTo("TIMED_OUT");
        assertThat(retained.sourceInformation()).isEqualTo(bad.sourceInformation());
        assertThat(store.failureCode).isEqualTo(publicationAccepted ? null : ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
        assertThat(store.dispatchMarks).hasValue(1);
    }

	@Test
	void observerFailuresAreIsolatedAfterDispatchAndAttemptedOnlyOncePerStage() {
		var store = new FakeStore(NOW.plusSeconds(300));
		store.failObservations = true;
		var calls = new AtomicInteger();
		var service = new ExtractionJobWorkerService(store, command -> {
			assertThat(store.dispatchMarks).hasValue(1);
			calls.incrementAndGet();
			for (int duplicate = 0; duplicate < 3; duplicate++) {
				for (var stage : com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.values())
					command.progressObserver().observed(stage);
			}
			return new PreparedAsyncPlaceCandidateResolution(PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE,
					false, null, null);
		}, Clock.fixed(NOW, ZoneOffset.UTC));
		assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
		assertThat(calls).hasValue(1);
		assertThat(store.observations).containsExactly(com.pinpop.extractionjob.domain.ExtractionProgressStage.values());
		assertThat(store.failureCode).isNull();
		assertThat(store.completion.outcome()).isEqualTo(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE);
	}

    @Test
    void observationsSeparateQueueProviderAndCommitAttemptsWithoutClaimingDurableTerminals() {
        FakeStore store = new FakeStore(NOW.plusSeconds(300));
        store.claim = new ExtractionJobWorkerStore.Execute(new ExtractionJobWorkerStore.Lease(
                JOB, UUID.randomUUID(), "https://www.instagram.com/p/ABC123/", 1,
                UUID.randomUUID(), NOW.plusSeconds(300), NOW.plusSeconds(86_400),
                com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1, NOW.minusSeconds(7), NOW));
        var stages = new java.util.ArrayList<com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage>();
        var elapsed = new java.util.ArrayList<Long>();
        var service = new ExtractionJobWorkerService(store,
                ignored -> new PreparedAsyncPlaceCandidateResolution(
                        PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE, false, null, null),
                Clock.fixed(NOW.plusSeconds(40), ZoneOffset.UTC)).withObservation((stage, profile, outcome, nanos) -> {
                    assertThat(profile).isEqualTo(com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1);
                    assertThat(outcome).isNotNull();
                    stages.add(stage);
                    elapsed.add(nanos);
                });

        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(store.completion.outcome()).isEqualTo(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE);
        assertThat(stages).containsExactly(
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.CLAIM,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.QUEUE_WAIT,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.DISPATCH_CHECKPOINT,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.PROVIDER_PIPELINE,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.RESULT_COMMIT);
        assertThat(elapsed.get(1)).isEqualTo(java.time.Duration.ofSeconds(7).toNanos());
    }

    @Test
    void failedCommitDoesNotCountTheProviderPipelineTwice() {
        var store = new FakeStore(NOW.plusSeconds(300));
        store.publicationFailure = new IllegalStateException("commit unavailable");
        var observations = new java.util.ArrayList<String>();
        var service = new ExtractionJobWorkerService(store,
                ignored -> new PreparedAsyncPlaceCandidateResolution(
                        PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE, false, null, null),
                Clock.fixed(NOW, ZoneOffset.UTC)).withObservation((stage, profile, outcome, nanos) ->
                        observations.add(stage.name() + "/" + outcome.name()));
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(observations.stream().filter(value -> value.startsWith("PROVIDER_PIPELINE/"))).containsExactly("PROVIDER_PIPELINE/NO_CANDIDATE");
        assertThat(observations).contains("RESULT_COMMIT/UNKNOWN").noneMatch(value -> value.startsWith("ACCEPT_TO_TERMINAL/"));
        assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
    }

    @Test
    void observationFailureCannotChangeUnknownTerminalization() {
        FakeStore store = new FakeStore(NOW.plusSeconds(300));
        var service = new ExtractionJobWorkerService(store, ignored -> {
            throw new IllegalStateException("private provider response");
        }, Clock.fixed(NOW, ZoneOffset.UTC)).withObservation((stage, profile, outcome, nanos) -> {
            throw new IllegalStateException("metrics backend unavailable");
        });
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
        assertThat(store.dispatchMarks).hasValue(1);
    }

    @Test
    void rejectedCompletionKeepsItsFirstDiagnosisWhenFailureRecordingAlsoThrows() {
        var store = new FakeStore(NOW.plusSeconds(300));
        store.publicationAccepted = false;
        store.firstFailureWriteThrows = true;
        var reasons = new java.util.ArrayList<com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure>();
        var service = new ExtractionJobWorkerService(store, ignored -> new PreparedAsyncPlaceCandidateResolution(
                PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE, false, null, null), Clock.fixed(NOW, ZoneOffset.UTC))
                .withObservation(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation() {
                    public void record(Stage stage, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, Outcome outcome, long nanos) { }
                    public void workerFailure(com.pinpop.extractionjob.domain.ExtractionResultProfile profile, WorkerFailure reason) { reasons.add(reason); }
                });
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(reasons).containsExactly(com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure.COMPLETION_REJECTED);
        assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
        assertThat(store.dispatchMarks).hasValue(1);
    }

    @Test
    void observesApplicationCodeLocationWithoutExportingTheExceptionOrItsMessage() {
        var store = new FakeStore(NOW.plusSeconds(300));
        var failure = new IllegalArgumentException("private-caption-and-token");
        failure.setStackTrace(new StackTraceElement[]{new StackTraceElement(
                "com.pinpop.placeresolution.application.service.NaverSourceResolutionService", "project", "NaverSourceResolutionService.java", 166)});
        var locations = new java.util.ArrayList<com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.FailureLocation>();
        var service = new ExtractionJobWorkerService(store, ignored -> {throw failure;}, Clock.fixed(NOW, ZoneOffset.UTC))
                .withObservation(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation() {
                    public void record(Stage stage, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, Outcome outcome, long nanos) { }
                    public void workerFailure(com.pinpop.extractionjob.domain.ExtractionResultProfile profile,
                            WorkerFailure reason, WorkerPhase phase, WorkerCause cause, FailureLocation location) { locations.add(location); }
                });
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(locations).containsExactly(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.FailureLocation(
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.FailureComponent.NAVER_SOURCE,166));
        assertThat(locations.toString()).doesNotContain("private-caption-and-token");
        assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
        assertThat(store.dispatchMarks).hasValue(1);
    }

    @Test
    void qualityDurableProjectionDateFailureIsDistinctFromProviderPreparation() {
        UUID owner = UUID.randomUUID();
        var prepared = com.pinpop.placeresolution.application.service.PlaceCandidateResolutionV2ServiceTest
                .qualityPrepared(owner, JOB.toString(), "https://www.instagram.com/p/Daegu123/", "CANDIDATES", false);
        var original = ((com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved)
                prepared.result()).response();
        var document = original.document(); var provenance = document.provenance();
        var invalidTime = new com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.Provenance(
                provenance.method(), provenance.actorId(), provenance.configuredBuild(), provenance.returnedBuild(),
                provenance.profileVersion(), "2026-13-15T00:00:00.000Z");
        var invalidDocument = new com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.SourceDocument(
                document.sourceUrl(), document.shortcode(), document.resolvedContentType(), document.caption(),
                document.coverage(), invalidTime, "https://cdninstagram.com/current-public.jpg");
        var response = new com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4(
                original.schemaVersion(), original.requestId(), original.processingPolicy(), original.input(),
                original.access(), invalidDocument, original.acquisition(), original.cleanup(),
                original.contextExtraction(), original.collectionContext(), original.sourcePresentation(),
                original.places(), original.saveProof(), original.status(), original.reasonCode(),
                original.warningCodes(), original.retryable(), original.recovery());
        var store = new FakeStore(NOW.plusSeconds(300));
        store.claim = new ExtractionJobWorkerStore.Execute(new ExtractionJobWorkerStore.Lease(JOB, owner,
                "https://www.instagram.com/p/Daegu123/", 1, UUID.randomUUID(), NOW.plusSeconds(300), NOW.plusSeconds(86400),
                com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2));
        var diagnoses = new java.util.ArrayList<String>();
        var service = new ExtractionJobWorkerService(store, ignored -> { throw new AssertionError("legacy dispatch"); },
                Clock.fixed(NOW, ZoneOffset.UTC)).withQuality((ignored, command) ->
                new com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase.Prepared(
                        new com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved(response),
                        prepared.candidates(), prepared.snapshotReference()))
                .withObservation(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation() {
                    public void record(Stage stage, com.pinpop.extractionjob.domain.ExtractionResultProfile profile,
                            Outcome outcome, long nanos) { }
                    public void workerFailure(com.pinpop.extractionjob.domain.ExtractionResultProfile profile,
                            WorkerFailure reason, WorkerPhase phase, WorkerCause cause) {
                        diagnoses.add(reason + "/" + phase + "/" + cause);
                    }
                });
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(diagnoses).containsExactly("PREPARATION_EXCEPTION/DURABLE_PROJECTION/DATE_TIME");
        assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
        assertThat(store.completion).isNull();
    }

    @Test
    void falseCommitReportsObservedReturnWithoutGuessingWhyItWasRejected() {
        var store = new FakeStore(NOW.plusSeconds(300)); store.publicationAccepted = false;
        var diagnoses = new java.util.ArrayList<String>();
        var service = new ExtractionJobWorkerService(store, ignored -> new PreparedAsyncPlaceCandidateResolution(
                PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE, false, null, null), Clock.fixed(NOW, ZoneOffset.UTC))
                .withObservation(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation() {
                    public void record(Stage stage, com.pinpop.extractionjob.domain.ExtractionResultProfile profile,
                            Outcome outcome, long nanos) { }
                    public void workerFailure(com.pinpop.extractionjob.domain.ExtractionResultProfile profile,
                            WorkerFailure reason, WorkerPhase phase, WorkerCause cause) {
                        diagnoses.add(reason + "/" + phase + "/" + cause);
                    }
                });
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(diagnoses).containsExactly("COMPLETION_REJECTED/RESULT_COMMIT/STORE_RETURNED_FALSE");
        assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
    }

    @Test
    void failedDiagnosticSinkPreservesUnknownAndNeverRetriesPreparation() {
        var store = new FakeStore(NOW.plusSeconds(300));
        var calls = new AtomicInteger();
        var service = new ExtractionJobWorkerService(store, ignored -> {
            calls.incrementAndGet(); throw new IllegalStateException("private provider response");
        }, Clock.fixed(NOW, ZoneOffset.UTC)).withObservation(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation() {
            public void record(Stage stage, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, Outcome outcome, long nanos) { }
            public void workerFailure(com.pinpop.extractionjob.domain.ExtractionResultProfile profile, WorkerFailure reason) {
                throw new IllegalStateException("diagnostics unavailable");
            }
        });
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(store.failureCode).isEqualTo(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
        assertThat(calls).hasValue(1);
        assertThat(store.dispatchMarks).hasValue(1);
    }


    @Test void sharedCapacityPrecedesClaimBudgetAndOneTimeBindingAndUsesOpaqueTicket() throws Exception {
        var store=new FakeStore(NOW.plusSeconds(900));
        var capacity=org.mockito.Mockito.mock(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class);
        org.mockito.Mockito.when(capacity.mode()).thenReturn(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.SHARED);
        UUID ticket=UUID.randomUUID();
        org.mockito.Mockito.when(capacity.awaitWorker(JOB,NOW.plusSeconds(780))).thenAnswer(invocation->{
            assertThat(store.claims).hasValue(0); assertThat(store.dispatchMarks).hasValue(0); return ticket;
        });
        org.mockito.Mockito.when(capacity.armWorkerOutcome(org.mockito.ArgumentMatchers.eq(ticket),org.mockito.ArgumentMatchers.eq(JOB),
                org.mockito.ArgumentMatchers.eq(1L),org.mockito.ArgumentMatchers.any())).thenAnswer(invocation->{
            assertThat(store.claims).hasValue(1); assertThat(store.dispatchMarks).hasValue(1); return com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.WorkerArmOutcome.ARMED;
        });
        var service=new ExtractionJobWorkerService(store,command->{
            assertThat(command.requestId()).isEqualTo(ticket.toString()).isNotEqualTo(JOB.toString());
            return new PreparedAsyncPlaceCandidateResolution(PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE,false,null,null);
        },Clock.fixed(NOW,ZoneOffset.UTC),capacity);
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        org.mockito.Mockito.verify(capacity).cancelBeforeStart(ticket);
    }
    @Test void capacityWaitRejectionAndCancellationConsumeNoClaimOrBudget() throws Exception {
        for(boolean interrupt:new boolean[]{false,true}) {
            var store=new FakeStore(NOW.plusSeconds(900));
            var capacity=org.mockito.Mockito.mock(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class);
            org.mockito.Mockito.when(capacity.mode()).thenReturn(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.SHARED);
            if(interrupt) org.mockito.Mockito.when(capacity.awaitWorker(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any()))
                    .thenThrow(new InterruptedException());
            var service=new ExtractionJobWorkerService(store,command->{throw new AssertionError("no provider");},Clock.fixed(NOW,ZoneOffset.UTC),capacity);
            try {
                assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.NACK_REQUEUE);
                assertThat(store.claims).hasValue(0); assertThat(store.dispatchMarks).hasValue(0);
                assertThat(Thread.currentThread().isInterrupted()).isEqualTo(interrupt);
            } finally { Thread.interrupted(); }
        }
    }
    @Test void exhaustedV12ReservationNeverArmsOrCallsProviderAndReturnsUnstartedTicket() throws Exception {
        var store=new FakeStore(NOW.plusSeconds(900)); store.dispatchAdmission=ExtractionJobWorkerStore.DispatchAdmission.BUDGET_EXHAUSTED;
        var capacity=org.mockito.Mockito.mock(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class);
        org.mockito.Mockito.when(capacity.mode()).thenReturn(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.SHARED);
        UUID ticket=UUID.randomUUID();
        org.mockito.Mockito.when(capacity.awaitWorker(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenReturn(ticket);
        var service=new ExtractionJobWorkerService(store,command->{throw new AssertionError("no provider");},Clock.fixed(NOW,ZoneOffset.UTC),capacity);
        assertThat(service.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        org.mockito.Mockito.verify(capacity,org.mockito.Mockito.never()).armWorkerOutcome(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(capacity).cancelBeforeStart(ticket);
    }
	private static final class FakeStore implements ExtractionJobWorkerStore {
		private final Instant deadline;
		private final AtomicInteger dispatchMarks = new AtomicInteger();
        private final AtomicInteger claims = new AtomicInteger();
        @Override public Eligibility eligibility(UUID id) { return new Eligibility(EligibilityKind.ELIGIBLE,deadline); }
		private ExtractionJobFailureCode failureCode;
		private Claim claim;
		private boolean publicationAccepted = true;
		private boolean dispatchAccepted = true;
		private DispatchAdmission dispatchAdmission;
		private Completion completion;
        private RuntimeException publicationFailure;
        private boolean firstFailureWriteThrows;
		private Runnable afterDispatchMark = () -> { };
		private final java.util.ArrayList<com.pinpop.extractionjob.domain.ExtractionProgressStage> observations = new java.util.ArrayList<>();
		private boolean failObservations;
		@Override public boolean recordProgress(Lease lease, com.pinpop.extractionjob.domain.ExtractionProgressStage stage) {
			observations.add(stage);
			if (failObservations) throw new org.springframework.dao.DataAccessResourceFailureException("synthetic");
			return true;
		}

		private FakeStore(Instant deadline) { this.deadline = deadline; }

		@Override
		public Claim claim(UUID jobId) {
            claims.incrementAndGet();
			if (this.claim != null) return this.claim;
			return new Execute(new Lease(jobId, UUID.randomUUID(),
					"https://www.instagram.com/p/ABC123/", 1, UUID.randomUUID(), deadline,
					NOW.plusSeconds(86_400)));
		}
		@Override public boolean markProviderDispatchStarted(Lease lease) {
			return admitProviderDispatch(lease) == DispatchAdmission.STARTED;
		}
		@Override public DispatchAdmission admitProviderDispatch(Lease lease) {
			dispatchMarks.incrementAndGet();
			this.afterDispatchMark.run();
			if (this.dispatchAdmission != null) return this.dispatchAdmission;
			return this.dispatchAccepted ? DispatchAdmission.STARTED : DispatchAdmission.STALE;
		}
		@Override public boolean complete(Lease lease, Completion result) {
            if (publicationFailure != null) throw publicationFailure;
			this.completion = result;
			return this.publicationAccepted;
		}
		@Override public void failAfterDispatch(
				Lease lease, ExtractionJobFailureCode code, boolean retryable) {
			if (firstFailureWriteThrows) { firstFailureWriteThrows = false; throw new IllegalStateException("failure write unavailable"); }
			this.failureCode = code;
		}
		@Override public int failOverdue() { return 0; }
		@Override public int reconcileRetentionWithdrawal() { return 0; }
		@Override public int sweepExpired() { return 0; }
	}
}
