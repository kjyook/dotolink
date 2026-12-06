package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;
import static org.assertj.core.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.time.Clock;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MapFirstDiagnosticContextTest {
	@ParameterizedTest @ValueSource(longs = {-1, 0, 86_399_999, 86_400_000, 86_400_001, 864_000_000})
	void diagnosticDurationSaturatesWithoutLosingDecisionEndOrLateCallbackGap(long elapsedMillis) {
		var nanos = new AtomicLong();
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		MapFirstDiagnosticContext.Captured captured;
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; },
				Clock.systemUTC(), nanos::get)) {
			captured = MapFirstDiagnosticContext.capture();
			nanos.set(TimeUnit.MILLISECONDS.toNanos(elapsedMillis));
			MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.ACTIVE_CLAIM);
		}
		long duration = Math.min(86_400_000L, Math.max(0, elapsedMillis));
		assertThat(events).hasSize(3);
		assertThat(events.get(1).durationMillis()).isEqualTo(duration);
		assertThat(events.getLast().kind()).isEqualTo(Kind.INVOCATION_END);
		assertThat(events.getLast().durationMillis()).isEqualTo(duration);
		assertThat(events.getLast().expected()).isEqualTo(2);
		assertThat(events.getLast().dropped()).isZero();
		try (var child = captured.attach()) {
			MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.ACTIVE_CLAIM);
		}
		assertThat(events.getLast().kind()).isEqualTo(Kind.GAP);
		assertThat(events.getLast().reason()).isEqualTo(Reason.AFTER_INVOCATION_END);
		assertThat(events.getLast().durationMillis()).isEqualTo(duration);
		assertThat(events.getLast().sequence()).isEqualTo(4);
	}

	@Test void knownLegacyAdmissionIsLocalAndCannotBindOrEmitBusinessResultsOrEraseOuterScope() {
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		UUID job = UUID.randomUUID();
		try (var outer = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
			MapFirstDiagnosticContext.bindJob(job, 1, -1);
			String outerTrace = events.getFirst().invocationTrace();
			try (var inner = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
				MapFirstDiagnosticContext.observeJobProfile(1);
				MapFirstDiagnosticContext.bindJob(UUID.randomUUID(), 1, -1);
				MapFirstDiagnosticContext.report(Stage.PUBLISH, Branch.RETRY_PUBLISH, Outcome.PASSED, Reason.PUBLISH_CONFIRMED);
				MapFirstDiagnosticContext.report(Stage.DELIVERY, Branch.DELIVERY_RETURN, Outcome.ACK, Reason.ACTUAL_ACK_RETURNED);
				assertThat(MapFirstDiagnosticContext.sourceOrdinal("PRIVATE_SOURCE_CANARY")).isEqualTo(-1);
			}
			var inner = events.stream().filter(event -> !event.invocationTrace().equals(outerTrace)).toList();
			assertThat(inner).hasSize(2).allMatch(event -> event.jobTrace().equals("NOT_BOUND"));
			assertThat(inner.getLast().kind()).isEqualTo(Kind.INVOCATION_END);
			assertThat(inner.getLast().expected()).isEqualTo(1);
			assertThat(inner.getLast().outcome()).isEqualTo(Outcome.UNKNOWN);
			MapFirstDiagnosticContext.report(Stage.MODEL, Branch.MODEL_SCHEMA, Outcome.PASSED, Reason.GENERIC_SCHEMA_PASSED);
			assertThat(events.getLast().invocationTrace()).isEqualTo(outerTrace);
			assertThat(events.getLast().jobTrace()).isEqualTo(MapFirstDiagnosticContext.jobTrace(job));
		}
	}
	@Test void jobPseudonymUsesOnlyCanonicalRandomJobAndRedeliveryKeepsIndependentInvocation() throws Exception {
		UUID job = UUID.fromString("01234567-89ab-4def-8123-456789abcdef");
		String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
				("pinpop.place-enrichment.trace.v1\0" + "01234567-89ab-4def-8123-456789abcdef").getBytes(StandardCharsets.UTF_8)));
		assertThat(MapFirstDiagnosticContext.jobTrace(job)).isEqualTo(expected).matches("[0-9a-f]{64}");
		assertThat(MapFirstDiagnosticContext.jobTrace(UUID.fromString("01234567-89ab-1def-8123-456789abcdef"))).isEqualTo("NOT_BOUND");
		assertThat(MapFirstDiagnosticContext.jobTrace(null)).isEqualTo("NOT_BOUND");
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		for (int i = 0; i < 2; i++) {
			try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
				MapFirstDiagnosticContext.bindJob(job, 1, 0);
				MapFirstDiagnosticContext.report(Stage.MODEL, Branch.MODEL_SCHEMA, Outcome.PASSED, Reason.GENERIC_SCHEMA_PASSED);
			}
		}
		List<MapFirstDiagnosticEvent> bound = events.stream().filter(e -> e.reason() == Reason.JOB_BOUND).toList();
		assertThat(bound).hasSize(2).allMatch(e -> e.jobTrace().equals(expected));
		assertThat(bound.get(0).invocationTrace()).isNotEqualTo(bound.get(1).invocationTrace());
		assertThat(bound).allMatch(e -> e.sequence() == 2);
		assertThat(events.stream().filter(e -> e.kind() == Kind.INVOCATION_END)).hasSize(2)
				.allMatch(e -> e.expected() == 3 && e.outcome() == Outcome.UNKNOWN);
	}

	@Test void sinkExceptionCannotChangeDecisionAndFinallyClearsContext() {
		assertThatCode(() -> {
			try (var scope = MapFirstDiagnosticContext.open(event -> { throw new IllegalStateException("PRIVATE_AUTH_CANARY"); })) {
				MapFirstDiagnosticContext.report(Stage.POLICY, Branch.CANDIDATE_VALIDATE, Outcome.PASSED, Reason.CANDIDATE_COMPLETE);
			}
		}).doesNotThrowAnyException();
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
			assertThat(events.getFirst().sequence()).isEqualTo(1);
		}
		int count = events.size();
		MapFirstDiagnosticContext.report(Stage.POLICY, Branch.CANDIDATE_VALIDATE, Outcome.PASSED, Reason.CANDIDATE_COMPLETE);
		assertThat(events).hasSize(count);
	}

	@Test void nestedScopeAndWrongOrderCannotEraseAnotherInvocation() {
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		var outer = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; });
		String outerTrace = events.getFirst().invocationTrace();
		var inner = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; });
		outer.close();
		MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_WORKER, Outcome.HOLD, Reason.ACTIVE_CLAIM);
		assertThat(events.getLast().invocationTrace()).isNotEqualTo(outerTrace);
		inner.close();
		MapFirstDiagnosticContext.report(Stage.POLICY, Branch.CANDIDATE_VALIDATE, Outcome.PASSED, Reason.NONE);
		assertThat(events.getLast().invocationTrace()).isEqualTo(outerTrace);
		outer.close();
		int count = events.size();
		MapFirstDiagnosticContext.report(Stage.POLICY, Branch.CANDIDATE_VALIDATE, Outcome.PASSED, Reason.NONE);
		assertThat(events).hasSize(count);
	}

	@Test void intentOrHttpSchemaSuccessDoesNotBecomeReturnedAcknowledgement() {
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
			MapFirstDiagnosticContext.report(Stage.MODEL, Branch.MODEL_SCHEMA, Outcome.PASSED, Reason.GENERIC_SCHEMA_PASSED);
			MapFirstDiagnosticContext.report(Stage.DELIVERY, Branch.DELIVERY_INTENT, Outcome.ACK, Reason.NONE);
		}
		assertThat(events.getLast().outcome()).isEqualTo(Outcome.UNKNOWN);
		events.clear();
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
			MapFirstDiagnosticContext.report(Stage.DELIVERY, Branch.DELIVERY_RETURN, Outcome.ACK, Reason.ACTUAL_ACK_RETURNED);
		}
		assertThat(events.getLast().outcome()).isEqualTo(Outcome.ACK);
	}

	@Test void privateRejectionTextCannotEnterClosedReason() {
		assertThat(MapFirstDiagnosticContext.mechanicalReason("HOURS_PATTERN_REJECTED")).isEqualTo(Reason.HOURS_PATTERN_REJECTED);
		assertThat(MapFirstDiagnosticContext.mechanicalReason("https://secret.example/?token=PRIVATE_AUTH_CANARY"))
				.isEqualTo(Reason.UNCLASSIFIED_REASON);
	}

	@Test void explicitlyPropagatedLateCallbackProducesGapInsteadOfSilentComplete() {
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		MapFirstDiagnosticContext.Captured captured;
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
			captured = MapFirstDiagnosticContext.capture();
		}
		long endSequence = events.getLast().sequence();
		try (var child = captured.attach()) {
			MapFirstDiagnosticContext.report(Stage.PUBLISH, Branch.RETRY_PUBLISH, Outcome.ACK, Reason.PUBLISH_CONFIRMED);
		}
		assertThat(events.getLast().kind()).isEqualTo(Kind.GAP);
		assertThat(events.getLast().reason()).isEqualTo(Reason.AFTER_INVOCATION_END);
		assertThat(events.getLast().sequence()).isGreaterThan(endSequence);
		assertThat(events.getLast().outcome()).isEqualTo(Outcome.GAP);
	}

	@Test void identicalProviderFactIdsInDifferentSourcesDoNotAliasTheirLocalOrdinals() {
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
			int mapFact = MapFirstDiagnosticContext.factOrdinal("PRIVATE_FACT_CANARY", "PRIVATE_MAP_CANARY");
			int webFact = MapFirstDiagnosticContext.factOrdinal("PRIVATE_FACT_CANARY", "PRIVATE_WEB_CANARY");
			assertThat(mapFact).isZero();
			assertThat(webFact).isEqualTo(1);
			assertThat(MapFirstDiagnosticContext.factOrdinal("PRIVATE_FACT_CANARY", "PRIVATE_MAP_CANARY")).isEqualTo(mapFact);
		}
		assertThat(events.stream().map(com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder::encode))
				.allMatch(line -> !line.contains("PRIVATE_FACT_CANARY") && !line.contains("PRIVATE_MAP_CANARY") && !line.contains("PRIVATE_WEB_CANARY"));
		try (var scope = MapFirstDiagnosticContext.open(event -> Delivery.EMITTED_LOCAL)) {
			assertThat(MapFirstDiagnosticContext.factOrdinal("PRIVATE_FACT_CANARY", "PRIVATE_WEB_CANARY")).isZero();
		}
	}
}
