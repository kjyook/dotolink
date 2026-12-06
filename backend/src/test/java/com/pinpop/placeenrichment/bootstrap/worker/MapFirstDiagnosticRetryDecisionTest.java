package com.pinpop.placeenrichment.bootstrap.worker;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishResult;
import com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.*;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentAggregateFactory;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerService;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.*;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import com.pinpop.placeenrichment.worker.consumer.*;
import com.pinpop.placeenrichment.worker.messaging.*;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;

/** Real consumer -> real listener/HOLD -> actual Channel methods, with fake transactions only. */
class MapFirstDiagnosticRetryDecisionTest {
    private static final UUID JOB = UUID.fromString("4ba7c145-8979-41cd-9162-6e5d9d1ca2e8");
    private static final UUID PLACE = UUID.fromString("a5f46548-7903-4038-9687-a6f264c5e8da");
    private static final UUID TOKEN = UUID.fromString("b2a04d8e-3b95-4628-a40a-cde3c7bf3ae6");
    private static final Instant NOW = Instant.parse("2026-09-03T02:30:00Z");
    private static final long TAG = 71L;

    private enum Mark { TRUE, FALSE, DATABASE_FAILURE }
    private enum Read {
        DATABASE_FAILURE, MISSING_JOB, SAME_PENDING, SAME_PUBLISHED,
        READY, PARTIAL, FAILED, OTHER_FENCE, MISSING_ATTEMPT, SAME_PROCESSING,
        REPEATED_DATABASE_FAILURE
    }
    private record Row(RetryCause cause, PublishResult publish, Mark mark, Read read,
                       ManualPlaceEnrichmentDelivery.Outcome action, int holds) { }

    @TestFactory Stream<DynamicTest> importantRetryDecisionsAndActualChannelReturn() {
        var ack = ManualPlaceEnrichmentDelivery.Outcome.ACK;
        var nack = ManualPlaceEnrichmentDelivery.Outcome.NACK_REQUEUE;
        var reject = ManualPlaceEnrichmentDelivery.Outcome.REJECT_NO_REQUEUE;
        List<Row> rows = List.of(
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.TRUE, null, ack, 0),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.SAME_PENDING, nack, 1),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.DATABASE_FAILURE, Read.DATABASE_FAILURE, ack, 1),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.MISSING_JOB, ack, 1),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.SAME_PUBLISHED, ack, 0),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.READY, ack, 0),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.PARTIAL, ack, 0),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.FAILED, reject, 0),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.OTHER_FENCE, ack, 0),
                new Row(RetryCause.RETRY_PENDING, PublishResult.CONFIRMED, Mark.FALSE, Read.REPEATED_DATABASE_FAILURE, ack, 2),
                new Row(RetryCause.RETRY_PENDING, PublishResult.PUBLISH_NACK, Mark.TRUE, null, nack, 1),
                new Row(RetryCause.RETRY_PENDING, PublishResult.PUBLISH_RETURNED, Mark.TRUE, null, nack, 1),
                new Row(RetryCause.RETRY_PENDING, PublishResult.PUBLISH_TIMEOUT, Mark.TRUE, null, nack, 1),
                new Row(RetryCause.RETRY_PENDING, PublishResult.PUBLISH_UNKNOWN, Mark.TRUE, null, nack, 1),
                new Row(RetryCause.RETRY_PENDING, null, Mark.TRUE, null, nack, 1),
                new Row(RetryCause.ACTIVE_CLAIM, PublishResult.CONFIRMED, Mark.TRUE, null, ack, 0),
                new Row(RetryCause.NOT_DUE, PublishResult.CONFIRMED, Mark.TRUE, null, ack, 0),
                new Row(RetryCause.EXPIRED_LEASE, PublishResult.CONFIRMED, Mark.TRUE, null, ack, 0));
        return Stream.concat(rows.stream().map(row -> DynamicTest.dynamicTest(row.toString(), () -> run(row, false))),
                Stream.of(DynamicTest.dynamicTest("confirmed retry ACK IOException is not a returned ACK", () -> run(rows.getFirst(), true))));
    }

    @ParameterizedTest @ValueSource(strings = {"VALID_JOB", "WRONG_PROVIDER", "WRONG_REQUEST_TIME", "MISSING_JOB"})
    void providerReadinessUsesOnlyTheAlreadyReadRequestMatchedJobWithoutAnExtraQuery(String variant) {
        var transactions = mock(PlaceEnrichmentConsumerTransactions.class);
        var job = new Job(JOB, PLACE, variant.equals("WRONG_PROVIDER") ? "987654321" : "123456789",
                JobStatus.PENDING, variant.equals("WRONG_REQUEST_TIME") ? NOW.minusSeconds(1) : NOW,
                null, 0, 0, null, null, null, null, 2, 0);
        when(transactions.reread(JOB)).thenReturn(new Snapshot(
                variant.equals("MISSING_JOB") ? Optional.empty() : Optional.of(job), Optional.empty()));
        when(transactions.decide(any(), any(), any())).thenReturn(new TransportPoison());
        var worker = mock(MapFirstWorkerPort.class);
        when(worker.ready()).thenReturn(false);
        var research = mock(PlaceResearchPort.class);
        var publisher = mock(PlaceEnrichmentMessagePublisherPort.class);
        var aggregates = mock(PlaceEnrichmentAggregateFactory.class);
        var consumer = new PlaceEnrichmentConsumerService(transactions, research, publisher, aggregates,
                ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID, worker);
        var events = new ArrayList<MapFirstDiagnosticEvent>();
        var observer = WorkerDiagnosticObserver.safe(new MapFirstWorkerDiagnosticBridge(event -> {
            events.add(event); return Delivery.EMITTED_LOCAL;
        }));
        try (var scope = observer.open()) {
            var result = consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(JOB, "123456789", NOW));
            if (variant.equals("MISSING_JOB")) assertThat(result.outcome())
                    .isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.REJECT_NO_REQUEUE);
            else {
                assertThat(result.outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
                assertThat(result.holdReason()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldReason.PROVIDER_NOT_READY);
                observer.held(result.holdReason());
            }
        }
        assertThat(events).filteredOn(event -> event.reason() == Reason.JOB_BOUND)
                .hasSize(variant.equals("VALID_JOB") ? 1 : 0);
        if (variant.equals("VALID_JOB")) assertThat(events.getLast().jobTrace()).isEqualTo(MapFirstDiagnosticContext.jobTrace(JOB));
        else assertThat(events).allMatch(event -> event.jobTrace().equals("NOT_BOUND"));
        assertThat(events).anyMatch(event -> event.reason() == (variant.equals("MISSING_JOB") ? Reason.POISON : Reason.PROVIDER_NOT_READY));
        verify(transactions).reread(JOB);
        verify(transactions, times(variant.equals("MISSING_JOB") ? 1 : 0)).decide(any(), any(), any());
        verifyNoMoreInteractions(transactions);
        verify(worker, times(variant.equals("MISSING_JOB") ? 0 : 1)).ready();
        verifyNoMoreInteractions(worker);
        verifyNoInteractions(research, publisher, aggregates);
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line ->
                assertThat(line).doesNotContain(JOB.toString(), "123456789", "987654321"));
    }

    private static void run(Row row, boolean io) throws Exception {
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        List<String> encoded = new ArrayList<>();
        var observer = WorkerDiagnosticObserver.safe(new MapFirstWorkerDiagnosticBridge(event -> {
            events.add(event);
            encoded.add(MapFirstDiagnosticEncoder.encode(event));
            return Delivery.EMITTED_LOCAL;
        }));
        var transactions = mock(PlaceEnrichmentConsumerTransactions.class);
        when(transactions.decide(any(), any(), any()))
                .thenReturn(new PublishRetry(row.cause(), row.cause() == RetryCause.RETRY_PENDING ? 1 : 0),
                        new Terminal(JobStatus.READY));
        if (row.mark() == Mark.DATABASE_FAILURE)
            when(transactions.markRetryPublished(JOB, 1)).thenThrow(new DatabaseAccessFailure());
        else when(transactions.markRetryPublished(JOB, 1)).thenReturn(row.mark() == Mark.TRUE);
        AtomicInteger reads = new AtomicInteger();
        when(transactions.reread(JOB)).thenAnswer(call -> read(row.read(), reads.incrementAndGet()));
        PlaceResearchPort research = mock(PlaceResearchPort.class);
        PlaceEnrichmentAggregateFactory aggregates = mock(PlaceEnrichmentAggregateFactory.class);
        AtomicInteger publishes = new AtomicInteger();
        PlaceEnrichmentMessagePublisherPort publisher = (request, route) -> {
            publishes.incrementAndGet();
            assertThat(request.jobId()).isEqualTo(JOB);
            assertThat(route).isEqualTo(PlaceEnrichmentMessagePublisherPort.Route.RETRY_60_SECONDS);
            if (row.publish() == null) throw new IllegalStateException("PRIVATE_PUBLISH_ERROR_CANARY");
            return row.publish();
        };
        var consumer = new PlaceEnrichmentConsumerService(transactions, research, publisher,
                aggregates, ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID);
        var readiness = new PlaceEnrichmentConsumerReadiness();
        List<Duration> sleeps = new ArrayList<>();
        var recovery = new PlaceEnrichmentConsumerHoldRecovery(
                PlaceEnrichmentConsumerPrerequisites.Check::up, readiness, sleeps::add);
        var listener = new RabbitPlaceEnrichmentListener(new PlaceEnrichmentRequestDecoder(), consumer,
                new ManualPlaceEnrichmentDelivery(observer), PlaceEnrichmentConsumerPrerequisites.Check::up,
                readiness, recovery, ObservePlaceEnrichmentConsumerUseCase.noop(), observer);
        Channel channel = mock(Channel.class);
        IOException original = new IOException("PRIVATE_CHANNEL_ERROR_CANARY");
        org.mockito.stubbing.Answer<Void> response = call -> {
            assertThat(events).noneMatch(event -> event.branch() == Branch.DELIVERY_RETURN);
            assertThat(events).anyMatch(event -> event.branch() == Branch.DELIVERY_INTENT
                    && event.outcome() == outcome(row.action()));
            if (io) throw original;
            return null;
        };
        doAnswer(response).when(channel).basicAck(TAG, false);
        doAnswer(response).when(channel).basicNack(TAG, false, true);
        doAnswer(response).when(channel).basicReject(TAG, false);
        if (io) assertThatThrownBy(() -> listener.receive(message(), channel)).isSameAs(original);
        else listener.receive(message(), channel);
        switch (row.action()) {
            case ACK -> verify(channel).basicAck(TAG, false);
            case NACK_REQUEUE -> verify(channel).basicNack(TAG, false, true);
            case REJECT_NO_REQUEUE -> verify(channel).basicReject(TAG, false);
        }
        verifyNoMoreInteractions(channel);
        verifyNoInteractions(research, aggregates);
        assertThat(publishes).hasValue(1);
        boolean marked = row.cause() == RetryCause.RETRY_PENDING
                && row.publish() == PublishResult.CONFIRMED;
        verify(transactions, times(marked ? 1 : 0)).markRetryPublished(JOB, 1);
        assertThat(sleeps).hasSize(row.holds()).allMatch(duration -> duration.equals(Duration.ofSeconds(5)));
        assertEvent(events, Branch.CONSUMER_DECIDE, Outcome.RETURNED, Reason.valueOf(row.cause().name()));
        assertEvent(events, Branch.RETRY_PUBLISH,
                row.publish() == PublishResult.CONFIRMED ? Outcome.PASSED : Outcome.UNKNOWN,
                Reason.valueOf(row.publish() == null ? "PUBLISH_UNKNOWN" :
                        row.publish() == PublishResult.CONFIRMED ? "PUBLISH_CONFIRMED" : row.publish().name()));
        if (marked) {
            assertEvent(events, Branch.RETRY_MARK, switch (row.mark()) {
                case TRUE -> Outcome.TRUE; case FALSE -> Outcome.FALSE; case DATABASE_FAILURE -> Outcome.THROWN;
            }, switch (row.mark()) {
                case TRUE -> Reason.RETRY_PUBLISHED; case FALSE -> Reason.RETRY_MARK_FALSE;
                case DATABASE_FAILURE -> Reason.RETRY_MARK_DATABASE_FAILURE;
            });
        } else assertThat(events).noneMatch(event -> event.branch() == Branch.RETRY_MARK);
        if (row.read() != null) {
            Reason reason = switch (row.read()) {
                case DATABASE_FAILURE, REPEATED_DATABASE_FAILURE -> Reason.REREAD_FAILED;
                case MISSING_JOB -> Reason.MISSING_JOB; case SAME_PENDING -> Reason.RETRY_PENDING;
                case SAME_PUBLISHED -> Reason.RETRY_PUBLISHED;
                case READY, PARTIAL, FAILED -> Reason.TERMINAL_ADVANCED;
                case OTHER_FENCE, MISSING_ATTEMPT, SAME_PROCESSING -> Reason.RECONSUME;
            };
            assertThat(events).anyMatch(event -> event.branch() == Branch.RETRY_REREAD && event.reason() == reason);
            if (reason == Reason.RECONSUME) verify(transactions, times(2)).decide(any(), any(), any());
        }
        if (marked && row.read() != null && row.holds() > 0) {
            assertEvent(events, Branch.RECONCILE, row.read() == Read.SAME_PENDING ? Outcome.NACK : Outcome.ACK,
                    row.read() == Read.SAME_PENDING ? Reason.RETRY_PENDING : Reason.RETRY_PUBLISHED);
            if (row.read() == Read.REPEATED_DATABASE_FAILURE)
                assertEvent(events, Branch.RECONCILE, Outcome.HOLD, Reason.REREAD_FAILED);
            long reconciled = events.stream().filter(event -> event.branch() == Branch.RECONCILE
                    && event.outcome() != Outcome.STARTED && event.outcome() != Outcome.HOLD)
                    .mapToLong(MapFirstDiagnosticEvent::sequence).max().orElseThrow();
            long intended = events.stream().filter(event -> event.branch() == Branch.DELIVERY_INTENT)
                    .mapToLong(MapFirstDiagnosticEvent::sequence).min().orElseThrow();
            assertThat(reconciled).isLessThan(intended);
        }
        assertEvent(events, Branch.DELIVERY_RETURN, io ? Outcome.THROWN : outcome(row.action()),
                io ? Reason.CHANNEL_IO_FAILURE : returnedReason(row.action()));
        if (io) assertThat(events).noneMatch(event -> List.of(Reason.ACTUAL_ACK_RETURNED,
                Reason.ACTUAL_NACK_RETURNED, Reason.ACTUAL_REJECT_RETURNED).contains(event.reason()));
        assertThat(events).filteredOn(event -> event.kind() == Kind.INVOCATION_END).hasSize(1);
        assertThat(events.stream().map(MapFirstDiagnosticEvent::invocationTrace).distinct()).hasSize(1);
        assertThat(encoded).allSatisfy(line -> {
            assertThat(line.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(1_024);
            assertThat(line).doesNotContain(JOB.toString(), PLACE.toString(), TOKEN.toString(),
                    "PRIVATE_", "https://", "providerPlaceId", "123456789");
        });
        int count = events.size();
        MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, Reason.NONE);
        observer.event(WorkerDiagnosticObserver.Boundary.CONSUMER, WorkerDiagnosticObserver.Result.PASSED);
        assertThat(events).hasSize(count);
        // A returned transport ACK is not a terminal DB write; these rows never persist.
        verify(transactions, never()).persist(any());
        // Only the business-required partial order is asserted, not the whole asynchronous event set.
        long published = events.stream().filter(e -> e.branch() == Branch.RETRY_PUBLISH).findFirst().orElseThrow().sequence();
        long disposition = events.stream().filter(e -> e.branch() == Branch.DELIVERY_INTENT).findFirst().orElseThrow().sequence();
        assertThat(published).isLessThan(disposition);
    }

    private static Snapshot read(Read state, int call) {
        if (state == null) throw new AssertionError("reread not expected");
        if ((state == Read.DATABASE_FAILURE && call == 1)
                || (state == Read.REPEATED_DATABASE_FAILURE && call <= 2))
            throw new DatabaseAccessFailure();
        if ((state == Read.MISSING_JOB && call == 1))
            return new Snapshot(Optional.empty(), Optional.empty());
        if (state == Read.DATABASE_FAILURE || state == Read.MISSING_JOB
                || state == Read.REPEATED_DATABASE_FAILURE) return retrySnapshot(1, AttemptStatus.RETRY_PUBLISHED);
        return switch (state) {
            case SAME_PENDING -> retrySnapshot(1, AttemptStatus.RETRY_PENDING);
            case SAME_PUBLISHED -> retrySnapshot(1, AttemptStatus.RETRY_PUBLISHED);
            case OTHER_FENCE -> retrySnapshot(2, AttemptStatus.RETRY_PENDING);
            case SAME_PROCESSING -> retrySnapshot(1, AttemptStatus.PROCESSING);
            case MISSING_ATTEMPT -> new Snapshot(retrySnapshot(1, AttemptStatus.RETRY_PENDING).job(), Optional.empty());
            case READY, PARTIAL, FAILED -> {
                JobStatus status = JobStatus.valueOf(state.name());
                yield new Snapshot(Optional.of(new Job(JOB, PLACE, "123456789", status,
                        NOW, null, 1, 1, null, null, status == JobStatus.READY ? null
                                : status == JobStatus.PARTIAL ? JobTerminalReason.STAGE_FAILED
                                : JobTerminalReason.PROVIDER_PERMANENT_FAILURE, NOW)), Optional.empty());
            }
            default -> throw new AssertionError("unhandled read fixture");
        };
    }

    private static Snapshot retrySnapshot(int fence, AttemptStatus status) {
        Job job = new Job(JOB, PLACE, "123456789", JobStatus.RETRY_WAIT, NOW,
                NOW.plusSeconds(60), fence, fence, null, null, null, null);
        Attempt attempt = new Attempt(UUID.randomUUID(), JOB, fence, fence, TOKEN, status,
                NOW.minusSeconds(2), status == AttemptStatus.PROCESSING ? null : NOW.minusSeconds(1),
                status == AttemptStatus.PROCESSING ? null : NOW.plusSeconds(60),
                status == AttemptStatus.PROCESSING ? null : AttemptReason.PROVIDER_TIMEOUT);
        return new Snapshot(Optional.of(job), Optional.of(attempt));
    }

    private static Outcome outcome(ManualPlaceEnrichmentDelivery.Outcome action) {
        return switch (action) { case ACK -> Outcome.ACK; case NACK_REQUEUE -> Outcome.NACK;
            case REJECT_NO_REQUEUE -> Outcome.REJECT; };
    }
    private static Reason returnedReason(ManualPlaceEnrichmentDelivery.Outcome action) {
        return switch (action) { case ACK -> Reason.ACTUAL_ACK_RETURNED;
            case NACK_REQUEUE -> Reason.ACTUAL_NACK_RETURNED; case REJECT_NO_REQUEUE -> Reason.ACTUAL_REJECT_RETURNED; };
    }
    private static void assertEvent(List<MapFirstDiagnosticEvent> events, Branch branch, Outcome outcome, Reason reason) {
        assertThat(events).anyMatch(event -> event.branch() == branch && event.outcome() == outcome && event.reason() == reason);
    }
    private static Message message() {
        String body = "{\"schemaVersion\":\"place-enrichment-request.v1\",\"jobId\":\"" + JOB +
                "\",\"provider\":\"KAKAO\",\"providerPlaceId\":\"123456789\",\"requestedAt\":\"" + NOW + "\"}";
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder().contentType("application/json")
                .contentEncoding("UTF-8").deliveryMode(2).messageId(JOB.toString()).timestamp(Date.from(NOW)).build();
        var inbound = new StrictPlaceEnrichmentMessagePropertiesConverter().toMessageProperties(properties,
                new Envelope(TAG, false, RabbitPlaceEnrichmentTopology.EXCHANGE, RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE), "UTF-8");
        return new Message(body.getBytes(StandardCharsets.UTF_8), inbound);
    }
}
