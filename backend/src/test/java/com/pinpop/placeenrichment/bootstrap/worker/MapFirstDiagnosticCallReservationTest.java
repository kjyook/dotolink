package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.*;

/** The existing reservation result explains no dispatch; diagnostics do not add DB work. */
class MapFirstDiagnosticCallReservationTest {
	private enum ReservationCase { RESERVED, CALL_LIMIT, FENCE_LOST }

	@ParameterizedTest @EnumSource(ReservationCase.class)
	void reservationReasonAndUnknownOrdinalDoNotChangeNativeCallsOrBusinessFailure(ReservationCase variant) {
		BusinessResult withoutDiagnostics = execute(variant, false);
		assertThat(execute(variant, true)).isEqualTo(withoutDiagnostics);
	}

	private BusinessResult execute(ReservationCase variant, boolean enabled) {
		var fixture = new Fixture();
		var status = PlaceEnrichmentJobPersistencePort.CallReservationStatus.valueOf(variant.name());
		when(fixture.jobs.reserveMapFirstCall(any(), anyLong(), any(), any())).thenReturn(
				new PlaceEnrichmentJobPersistencePort.CallReservation(status, variant == ReservationCase.RESERVED ? 7 : -1));
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		MapFirstProviderFailure.Reason failureReason = null;
		try (var scope = enabled ? MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; }) : null;
				var control = fixture.control()) {
			var adapter = new MapFirstModelAdapter(fixture.model, new ModelInferenceSession() {}, control);
			if (variant == ReservationCase.RESERVED) {
				assertThat(adapter.generate(fixture.input()).candidate().outcome()).isEqualTo(MapFirstTypes.CandidateOutcome.NO_FACTS);
				assertThat(control.failure()).isNull();
			}
			else {
				failureReason = variant == ReservationCase.CALL_LIMIT ? MapFirstProviderFailure.Reason.INPUT_LIMIT : MapFirstProviderFailure.Reason.LEASE_LOST;
				var expected = failureReason;
				assertThatThrownBy(() -> adapter.generate(fixture.input())).isInstanceOfSatisfying(MapFirstProviderFailure.class, failure -> {
					assertThat(failure.reason()).isEqualTo(expected);
					assertThat(failure.hardStop()).isTrue();
					assertThat(failure.retryable()).isFalse();
					assertThat(control.failure()).isSameAs(failure);
				});
			}
		}
		int nativeCalls = variant == ReservationCase.RESERVED ? 1 : 0;
		int leaseReads = variant == ReservationCase.RESERVED ? 5 : 3;
		verify(fixture.jobs, times(leaseReads)).hasMapFirstLease(any(), anyLong(), any());
		verify(fixture.jobs).reserveMapFirstCall(any(), anyLong(), any(), eq(MapFirstCallObservation.Stage.MODEL_MAP));
		verify(fixture.jobs, times(nativeCalls)).completeMapFirstCall(any(), anyLong(), any(), anyInt(), any());
		verify(fixture.model, times(nativeCalls)).run(any());
		if (enabled) {
			assertThat(events.stream().filter(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CALL_RESERVATION)).singleElement().satisfies(event -> {
				assertThat(event.stage()).isEqualTo(MapFirstDiagnosticEvent.Stage.MODEL);
				assertThat(event.outcome()).isEqualTo(variant == ReservationCase.RESERVED ? MapFirstDiagnosticEvent.Outcome.PASSED : MapFirstDiagnosticEvent.Outcome.REJECTED);
				assertThat(event.reason()).isEqualTo(switch (variant) {
					case RESERVED -> MapFirstDiagnosticEvent.Reason.CALL_RESERVED;
					case CALL_LIMIT -> MapFirstDiagnosticEvent.Reason.CALL_LIMIT;
					case FENCE_LOST -> MapFirstDiagnosticEvent.Reason.LEASE_LOST;
				});
				assertThat(event.callOrdinal()).isEqualTo(variant == ReservationCase.RESERVED ? 7 : -1);
				assertThat(event.jobTrace()).isEqualTo(MapFirstDiagnosticContext.jobTrace(fixture.job.id()));
			});
			if (nativeCalls == 0) assertThat(events).noneMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.MODEL_NATIVE_RESULT);
			assertSafe(events, fixture.job.id());
		}
		else assertThat(events).isEmpty();
		return new BusinessResult(failureReason, nativeCalls, leaseReads);
	}

	@Test void capAfterAnActualEarlierCallDoesNotReuseTheEarlierOrdinalOrDispatchAgain() {
		var fixture = new Fixture();
		when(fixture.jobs.reserveMapFirstCall(any(), anyLong(), any(), any())).thenReturn(
				new PlaceEnrichmentJobPersistencePort.CallReservation(PlaceEnrichmentJobPersistencePort.CallReservationStatus.RESERVED, 4),
				new PlaceEnrichmentJobPersistencePort.CallReservation(PlaceEnrichmentJobPersistencePort.CallReservationStatus.CALL_LIMIT, -1));
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; });
				var control = fixture.control()) {
			var adapter = new MapFirstModelAdapter(fixture.model, new ModelInferenceSession() {}, control);
			adapter.generate(fixture.input());
			assertThatThrownBy(() -> adapter.generate(fixture.input())).isInstanceOfSatisfying(MapFirstProviderFailure.class,
					failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.INPUT_LIMIT));
		}
		var reservations = events.stream().filter(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CALL_RESERVATION).toList();
		assertThat(reservations).extracting(MapFirstDiagnosticEvent::reason).containsExactly(
				MapFirstDiagnosticEvent.Reason.CALL_RESERVED, MapFirstDiagnosticEvent.Reason.CALL_LIMIT);
		assertThat(reservations).extracting(MapFirstDiagnosticEvent::callOrdinal).containsExactly(4, -1);
		verify(fixture.model).run(any());
		verify(fixture.jobs, times(8)).hasMapFirstLease(any(), anyLong(), any());
		verify(fixture.jobs, times(2)).reserveMapFirstCall(any(), anyLong(), any(), any());
		verify(fixture.jobs).completeMapFirstCall(any(), anyLong(), any(), eq(4), any());
		assertSafe(events, fixture.job.id());
	}

	private record BusinessResult(MapFirstProviderFailure.Reason failureReason, int nativeCalls, int leaseReads) { }

	private static void assertSafe(List<MapFirstDiagnosticEvent> events, UUID jobId) {
		assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line -> {
			assertThat(MapFirstTypes.bytes(line)).isLessThanOrEqualTo(MapFirstDiagnosticEvent.EVENT_BYTE_CAP);
			assertThat(line).doesNotContain("PRIVATE_BODY_CANARY", "PRIVATE_AUTH_CANARY", "https://", jobId.toString(), "\"facts\"");
		});
	}

	private static final class Fixture {
		final PlaceEnrichmentJobPersistencePort jobs = mock(PlaceEnrichmentJobPersistencePort.class);
		final TransactionTemplate transactions = mock(TransactionTemplate.class);
		final RunStructuredPromptUseCase model = mock(RunStructuredPromptUseCase.class);
		final Instant now = Instant.parse("2026-10-05T01:00:00Z");
		final PlaceEnrichmentJobPersistencePort.Job job = new PlaceEnrichmentJobPersistencePort.Job(UUID.randomUUID(), UUID.randomUUID(),
				"123", PlaceEnrichmentPersistenceTypes.JobStatus.PROCESSING, now, now, 1, 1, UUID.randomUUID(),
				now.plusSeconds(240), null, null, 2, 0);
		@SuppressWarnings("unchecked") Fixture() {
			when(transactions.execute(any())).thenAnswer(call -> ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
			when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenReturn(true);
			when(jobs.completeMapFirstCall(any(), anyLong(), any(), anyInt(), any())).thenReturn(true);
			var observation = new ModelInvocationObservation("place-map-first", "map-first-completion.v1", "gemini-3.5-flash-lite",
					"sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64), 1, ModelInvocationLatencyBucket.LT_1_S,
					ModelInvocationOutcome.SUCCEEDED, null, 20L, 10L, 30L, null);
			when(model.run(any())).thenReturn(new RunStructuredPromptResult.Succeeded("{\"facts\":[],\"conflicts\":[]}", observation));
		}
		MapFirstJobControl control() {
			return new MapFirstJobControl(jobs, job, transactions,
					new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}), Duration.ofSeconds(180));
		}
		MapFirstModelPort.Generation input() {
			var target = new MapFirstSourceSelection.TargetProfile(new MapFirstTypes.Target("PRIVATE_BODY_CANARY", "서울 합성로 1", null, null, now), null);
			var capture = KakaoMapEvidence.capture("123", new MapFirstEvidence.BasicBatch(List.of(), List.of()));
			var source = new MapFirstTypes.SourceDocument("kakao-map-basic", URI.create("https://place.map.kakao.com/123"), "", "PRIVATE_BODY_CANARY", null, 0);
			return new MapFirstModelPort.Generation(MapFirstModelPort.Stage.MAP, target, Set.of(), List.of(), capture,
					new MapFirstEvidence.FlashInput(MapFirstEvidence.FlashInputOutcome.READY, List.of(source)), () -> {});
		}
	}
}
