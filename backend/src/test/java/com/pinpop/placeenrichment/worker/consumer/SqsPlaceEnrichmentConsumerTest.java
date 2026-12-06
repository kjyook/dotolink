package com.pinpop.placeenrichment.worker.consumer;

import static com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.*;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;

class SqsPlaceEnrichmentConsumerTest {
    private final ConsumePlaceEnrichmentJobUseCase jobs = mock(ConsumePlaceEnrichmentJobUseCase.class);
    private final PlaceEnrichmentConsumerPrerequisites ready = () -> PlaceEnrichmentConsumerPrerequisites.Check.up();
    private final SqsPlaceEnrichmentConsumer consumer = new SqsPlaceEnrichmentConsumer(
            new PlaceEnrichmentRequestDecoder(), jobs, ready, new PlaceEnrichmentConsumerReadiness());

    @Test void preservesAllProfilesAndMapsSuccessDuplicateRetryAndTerminal() {
        for (String profile : new String[] {LEGACY, NEUTRAL, SHARED}) {
            String body = body(profile);
            when(jobs.consume(any())).thenReturn(Consumption.ack(), Consumption.ack(),
                    Consumption.hold(HoldReason.DATABASE_NOT_READY), Consumption.reject());
            assertThat(consumer.handle(body)).isZero();
            assertThat(consumer.handle(body)).isZero();
            assertThat(consumer.handle(body)).isEqualTo(60);
            assertThat(consumer.handle(body)).isEqualTo(-1);
            verify(jobs, atLeastOnce()).consume(argThat(r -> r.profile().equals(profile)));
        }
    }

    @Test void heldFinalWriteGetsOneReconciliationThenReturnsForRedelivery() {
        var state = new HoldState(UUID.randomUUID(), 1, UUID.randomUUID(), HoldState.Kind.FINAL_WRITE);
        when(jobs.consume(any())).thenReturn(Consumption.hold(HoldReason.DATABASE_NOT_READY, state));
        when(jobs.reconcile(state)).thenReturn(HoldResolution.retry(HoldReason.DATABASE_NOT_READY));
        assertThat(consumer.handle(body(LEGACY))).isEqualTo(60);
        verify(jobs).reconcile(state);
    }

    @Test void poisonAndUnavailableDependenciesDoNotRunTheBusinessOperation() {
        assertThat(consumer.handle("{}")).isEqualTo(-1);
        var blocked = new SqsPlaceEnrichmentConsumer(new PlaceEnrichmentRequestDecoder(), jobs,
                () -> PlaceEnrichmentConsumerPrerequisites.Check.down(HoldReason.DATABASE_NOT_READY),
                new PlaceEnrichmentConsumerReadiness());
        assertThat(blocked.handle(body(LEGACY))).isEqualTo(60);
        verifyNoInteractions(jobs);
    }

    @Test void earlyDeliveryDefersToExistingDueWithoutRunningBusinessLogic() {
        var early = new SqsPlaceEnrichmentConsumer(new PlaceEnrichmentRequestDecoder(), jobs, ready,
                new PlaceEnrichmentConsumerReadiness(), request -> 301);
        assertThat(early.handle(body(NEUTRAL))).isEqualTo(301);
        verifyNoInteractions(jobs);
    }

    private static String body(String profile) {
        String schema = LEGACY.equals(profile) ? "place-enrichment-request.v1"
                : NEUTRAL.equals(profile) ? "place-enrichment-request.v2" : "shared-place-enrichment-job.v1";
        var root = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode();
        root.put("schemaVersion", schema);
        root.put("jobId", UUID.randomUUID().toString());
        root.put("requestedAt", Instant.parse("2026-10-24T00:00:00Z").toString());
        if (LEGACY.equals(profile)) { root.put("provider", "KAKAO"); root.put("providerPlaceId", "123"); }
        else root.put("profile", profile);
        return root.toString();
    }

    @Test void consumerScopeKeepsCarrierOutOfTheBusinessBodyAndPreservesDisposition(){
        var seen=new java.util.ArrayList<String>();var closed=new java.util.concurrent.atomic.AtomicInteger();
        var traces=new com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext(){
            public Scope consumer(String value){seen.add(value);return new Scope(){public String traceparent(){return value;}public void close(){closed.incrementAndGet();}};}
        };
        var observed=new SqsPlaceEnrichmentConsumer(new PlaceEnrichmentRequestDecoder(),jobs,ready,new PlaceEnrichmentConsumerReadiness(),request->0,traces);
        when(jobs.consume(any())).thenReturn(Consumption.ack());
        assertThat(observed.handle(body(SHARED),"00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")).isZero();
        assertThat(observed.handle(body(SHARED),"private malformed carrier")).isZero();
        assertThat(seen).containsExactly("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01",null);assertThat(closed).hasValue(2);
    }
}
