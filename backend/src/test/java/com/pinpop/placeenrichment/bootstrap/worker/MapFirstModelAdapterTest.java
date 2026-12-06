package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;

import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.*;

class MapFirstModelAdapterTest {
	private final PlaceEnrichmentJobPersistencePort jobs = mock(PlaceEnrichmentJobPersistencePort.class);
	private final TransactionTemplate transactions = mock(TransactionTemplate.class);
	private final RunStructuredPromptUseCase model = mock(RunStructuredPromptUseCase.class);
	private final List<MapFirstCallObservation> observations = new ArrayList<>();
	private MapFirstJobControl control;
	private MapFirstModelAdapter adapter;
	private PlaceEnrichmentJobPersistencePort.Job job;
	@BeforeEach @SuppressWarnings("unchecked") void setup() {
		when(transactions.execute(any())).thenAnswer(call -> ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
		when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenReturn(true);
		AtomicInteger ordinal = new AtomicInteger();
		when(jobs.reserveMapFirstCall(any(), anyLong(), any(), any())).thenAnswer(call -> new PlaceEnrichmentJobPersistencePort.CallReservation(PlaceEnrichmentJobPersistencePort.CallReservationStatus.RESERVED, ordinal.getAndIncrement()));
		when(jobs.completeMapFirstCall(any(), anyLong(), any(), anyInt(), any())).thenAnswer(call -> { observations.add(call.getArgument(4)); return true; });
		Instant now = Instant.parse("2026-10-05T01:00:00Z");
		job = new PlaceEnrichmentJobPersistencePort.Job(UUID.randomUUID(), UUID.randomUUID(), "123", PlaceEnrichmentPersistenceTypes.JobStatus.PROCESSING,
				now, now, 1, 1, UUID.randomUUID(), now.plusSeconds(240), null, null, 2, 0);
		control = new MapFirstJobControl(jobs, job, transactions, new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}), Duration.ofSeconds(180));
		adapter = new MapFirstModelAdapter(model, new ModelInferenceSession() {}, control);
	}
	@AfterEach void close() { Thread.interrupted(); control.close(); }
	@Test void primaryUsesPublicPortExactPreparedInputAndNativeUsage() {
		when(model.run(any())).thenReturn(success(fact("PARKING", "자체 주차장 없음·인근 유료주차 가능")));
		var input = generation("합성 원문 \"따옴표\"과 역슬래시\\");
		int bytes = adapter.requestBytes(input);
		assertThat(bytes).isGreaterThan(MapFirstTypes.bytes(input.sources().sources().getFirst().text()));
		assertThat(adapter.generate(input).candidate().facts()).singleElement().satisfies(value -> assertThat(value.value()).contains("인근 유료주차"));
		verify(model).run(argThat(command -> command.admissionLease() == control.admission()
				&& command.input().text().contains("따옴표") && !command.profile().responseSchemaJson().contains("maxItems")));
		assertThat(observations).singleElement().satisfies(value -> { assertThat(value.promptTokens()).isEqualTo(20); assertThat(value.totalTokens()).isEqualTo(30); assertThat(value.tavilyCredits()).isNull(); });
	}
	@Test void outputLimitRecoversThreeGroupsAndMalformedGroupCannotDiscardValidGroups() {
		when(model.run(any())).thenReturn(failure(ModelInferenceFailureReason.INVALID_OUTPUT, false, "GEMINI_OUTPUT_LIMIT"),
				success(fact("FEATURE_REVIEW", "혼밥")), success(fact("PARKING", "잘못된 그룹")), success(fact("PARKING", "주차 불가")));
		var output = adapter.generate(generation("합성 본문"));
		assertThat(output.candidate().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
		assertThat(output.candidate().facts()).extracting(CandidateFact::field).containsExactly(Field.FEATURE_REVIEW, Field.PARKING);
		assertThat(control.failure().reason()).isEqualTo(MapFirstProviderFailure.Reason.INVALID_OUTPUT);
		verify(model, times(4)).run(any()); assertThat(observations).hasSize(4);
	}
	@Test void safetyBlockDuringRecoveryPreservesEarlierFactsAndStopsRemainingGroups() {
		when(model.run(any())).thenReturn(failure(ModelInferenceFailureReason.RESPONSE_TOO_LARGE, false, "GEMINI_RESPONSE_TOO_LARGE"), success(fact("FEATURE_REVIEW", "혼밥")), failure(ModelInferenceFailureReason.SAFETY_BLOCKED, false, "GEMINI_SAFETY_BLOCKED"));
		var output = adapter.generate(generation("합성 본문"));
		assertThat(output.candidate().facts()).hasSize(1); assertThat(control.failure().hardStop()).isTrue();
		verify(model, times(3)).run(any()); assertThatThrownBy(control::check).isInstanceOf(MapFirstProviderFailure.class);
	}
	@Test void serializedInputLimitStopsBeforeReservationOrPublicModelCall() {
		var input = generation("x".repeat(INPUT_BYTE_CAP - 20));
		assertThat(adapter.requestBytes(input)).isGreaterThan(INPUT_BYTE_CAP);
		assertThatThrownBy(() -> adapter.generate(input)).isInstanceOfSatisfying(MapFirstProviderFailure.class, failure -> {
			assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.INPUT_LIMIT); assertThat(failure.hardStop()).isTrue();
		});
		verifyNoInteractions(model); verify(jobs, never()).reserveMapFirstCall(any(), anyLong(), any(), any());
	}
	@ParameterizedTest @EnumSource(ModelInferenceFailureReason.class) void preservesEveryPublicFailureAndRetryableFlag(ModelInferenceFailureReason reason) {
		for (boolean retryable : List.of(false, true)) {
			var mapped = MapFirstModelAdapter.mapped(failure(reason, retryable, null));
			assertThat(mapped.retryable()).isEqualTo(retryable);
			boolean hard = switch (reason) { case DISABLED, MISCONFIGURED, SAFETY_BLOCKED, CANCELLED -> true; case TIMED_OUT, RATE_LIMITED -> !retryable; default -> false; };
			assertThat(mapped.hardStop()).isEqualTo(hard);
		}
	}
	@Test void lostFencePreventsDispatch() {
		when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenReturn(false);
		assertThatThrownBy(() -> adapter.generate(generation("합성"))).isInstanceOfSatisfying(MapFirstProviderFailure.class, error -> assertThat(error.reason()).isEqualTo(MapFirstProviderFailure.Reason.LEASE_LOST));
		verifyNoInteractions(model);
	}
	@Test void budgetExpiringDuringLeaseReadIsRecordedAsDeadlineAndNeverDispatches() {
		control.close();
		when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenAnswer(call -> { Thread.sleep(300); return true; });
		Instant now = Instant.parse("2026-10-05T01:00:00Z");
		var job = new PlaceEnrichmentJobPersistencePort.Job(UUID.randomUUID(), UUID.randomUUID(), "123", PlaceEnrichmentPersistenceTypes.JobStatus.PROCESSING,
				now, now, 1, 1, UUID.randomUUID(), now.plusSeconds(240), null, null, 2, 0);
		control = new MapFirstJobControl(jobs, job, transactions, new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}), Duration.ofMillis(200));
		assertThatThrownBy(() -> control.remaining(Duration.ofSeconds(60))).isInstanceOfSatisfying(MapFirstProviderFailure.class, error -> {
			assertThat(error.reason()).isEqualTo(MapFirstProviderFailure.Reason.DEADLINE);
			assertThat(error.hardStop()).isTrue(); assertThat(error.retryable()).isFalse();
		});
		assertThat(control.failure().reason()).isEqualTo(MapFirstProviderFailure.Reason.DEADLINE);
		assertThatThrownBy(control::check).isSameAs(control.failure());
		verify(jobs).hasMapFirstLease(any(), anyLong(), any());
		verify(jobs, never()).reserveMapFirstCall(any(), anyLong(), any(), any()); verifyNoInteractions(model);
	}
	@Test void cumulativeCallCapNeverDispatchesAnotherCall() {
		when(jobs.reserveMapFirstCall(any(), anyLong(), any(), any())).thenReturn(new PlaceEnrichmentJobPersistencePort.CallReservation(PlaceEnrichmentJobPersistencePort.CallReservationStatus.CALL_LIMIT, -1));
		assertThatThrownBy(() -> adapter.generate(generation("합성"))).isInstanceOfSatisfying(MapFirstProviderFailure.class, error -> assertThat(error.hardStop()).isTrue());
		verifyNoInteractions(model);
	}
	@Test void cancellationOutranksLateSuccessfulResponse() {
		when(model.run(any())).thenAnswer(call -> { Thread.currentThread().interrupt(); return success("{\"facts\":[],\"conflicts\":[]}"); });
		assertThatThrownBy(() -> adapter.generate(generation("합성"))).isInstanceOfSatisfying(MapFirstProviderFailure.class,
				failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.CALLER_CANCELLED));
		verify(model).run(any());
	}
	@Test void callerInterruptionBeforeDispatchDoesNotBecomeModelCancellationOrReserveACall() {
		Thread.currentThread().interrupt();
		assertThatThrownBy(() -> adapter.generate(generation("합성"))).isInstanceOfSatisfying(MapFirstProviderFailure.class,
				failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.CALLER_CANCELLED));
		assertThat(Thread.currentThread().isInterrupted()).isTrue();
		verifyNoInteractions(model); verify(jobs, never()).reserveMapFirstCall(any(), anyLong(), any(), any());
	}
	@Test void requestShutdownAndCancellationStopBeforeClaimedProviderDispatch() {
		for (var outcome : List.of(AdmissionOutcome.CANCELLED, AdmissionOutcome.SHUTTING_DOWN)) {
			var concurrency = mock(ProviderConcurrencyCoordinator.class);
			when(concurrency.acquireRequest(any())).thenReturn(new AdmissionResult.Rejected(outcome));
			assertThatThrownBy(() -> new MapFirstJobControl(jobs, job, transactions, concurrency, Duration.ofSeconds(180)))
					.isInstanceOfSatisfying(MapFirstProviderFailure.class,
							failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.CALLER_CANCELLED));
		}
		verifyNoInteractions(model); verify(jobs, never()).reserveMapFirstCall(any(), anyLong(), any(), any());
	}
	@Test void cancelledAdmissionAndStageShutdownUseCallerRecoveryInsteadOfProviderPolicyFailure() {
		for (var outcome : List.of(AdmissionOutcome.CANCELLED, AdmissionOutcome.SHUTTING_DOWN)) {
			control.close();
			var concurrency = mock(ProviderConcurrencyCoordinator.class);
			var admission = mock(AdmissionLease.class);
			when(concurrency.acquireRequest(any())).thenReturn(new AdmissionResult.Granted(admission));
			when(concurrency.acquireStage(any())).thenReturn(new StageAdmissionResult.Rejected(outcome));
			control = new MapFirstJobControl(jobs, job, transactions, concurrency, Duration.ofSeconds(180));
			assertThatThrownBy(() -> control.reserve(MapFirstCallObservation.Stage.TAVILY_MAP))
					.isInstanceOfSatisfying(MapFirstProviderFailure.class,
							failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.CALLER_CANCELLED));
			assertThat(control.failure().hardStop()).isTrue();
			assertThat(control.failure().retryable()).isFalse();
		}
		verifyNoInteractions(model); verify(jobs, never()).reserveMapFirstCall(any(), anyLong(), any(), any());
	}
	@Test void admissionCancellationSignalStopsBeforeAnotherProviderReservation() {
		control.close();
		var concurrency = mock(ProviderConcurrencyCoordinator.class);
		var admission = mock(AdmissionLease.class);
		when(concurrency.acquireRequest(any())).thenReturn(new AdmissionResult.Granted(admission));
		when(admission.isCancellationRequested()).thenReturn(true);
		control = new MapFirstJobControl(jobs, job, transactions, concurrency, Duration.ofSeconds(180));
		assertThatThrownBy(control::check).isInstanceOfSatisfying(MapFirstProviderFailure.class,
				failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.CALLER_CANCELLED));
		verifyNoInteractions(model); verify(jobs, never()).reserveMapFirstCall(any(), anyLong(), any(), any());
	}
	@Test void unknownNativeUsageIsNotInventedAsZero() {
		when(model.run(any())).thenReturn(new RunStructuredPromptResult.Succeeded("{\"facts\":[],\"conflicts\":[]}", observation(ModelInvocationOutcome.SUCCEEDED, null, 1, null, null, null)));
		adapter.generate(generation("합성"));
		assertThat(observations).singleElement().satisfies(value -> { assertThat(value.promptTokens()).isNull(); assertThat(value.outputTokens()).isNull(); assertThat(value.totalTokens()).isNull(); });
	}
	@Test void databaseFailureIsHeldAndCannotBecomeAProviderRetry() {
		when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic database failure"));
		assertThatThrownBy(() -> adapter.generate(generation("합성"))).isInstanceOf(com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.DatabaseAccessFailure.class);
		assertThat(control.databaseFailed()).isTrue(); verifyNoInteractions(model);
	}
	private MapFirstModelPort.Generation generation(String text) {
		var target = new MapFirstSourceSelection.TargetProfile(new Target("합성카페 성수점", "서울 성동구 합성로 1", null, null, Instant.parse("2026-10-05T01:00:00Z")), "성수점");
		var map = KakaoMapEvidence.capture("123", new MapFirstEvidence.BasicBatch(List.of(), List.of()));
		var source = new SourceDocument("kakao-map-basic", URI.create("https://place.map.kakao.com/123"), "", text, null, 0);
		return new MapFirstModelPort.Generation(MapFirstModelPort.Stage.MAP, target, Set.of(), List.of(), map,
				new MapFirstEvidence.FlashInput(MapFirstEvidence.FlashInputOutcome.READY, List.of(source)), () -> {});
	}
	private static String fact(String field, String value) {
		return "{\"facts\":[{\"field\":\"" + field + "\",\"value\":\"" + value + "\",\"evidence\":[{\"sourceId\":\"kakao-map-basic\",\"quote\":\"합성\"}]}],\"conflicts\":[]}";
	}
	private static RunStructuredPromptResult.Succeeded success(String json) { return new RunStructuredPromptResult.Succeeded(json, observation(ModelInvocationOutcome.SUCCEEDED, null, 1, 20L, 10L, 30L)); }
	private static RunStructuredPromptResult.Failed failure(ModelInferenceFailureReason reason, boolean retryable, String code) {
		int calls = Set.of(ModelInferenceFailureReason.DISABLED, ModelInferenceFailureReason.MISCONFIGURED, ModelInferenceFailureReason.CANCELLED).contains(reason) ? 0 : 1;
		String diagnostic = calls == 0 ? null : code == null ? "GEMINI_FAILURE" : code;
		return new RunStructuredPromptResult.Failed(reason, diagnostic, retryable, observation(reason.toOutcome(), diagnostic, calls, null, null, null));
	}
	private static ModelInvocationObservation observation(ModelInvocationOutcome outcome, String code, int calls, Long input, Long output, Long total) {
		return new ModelInvocationObservation("place-map-first", "map-first-completion.v1", "gemini-3.5-flash-lite", "sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64), calls, ModelInvocationLatencyBucket.LT_1_S, outcome, code, input, output, total, null);
	}
}
