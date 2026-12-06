package com.pinpop.placeenrichment.infrastructure.messaging;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.*;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

class MapFirstRabbitPublisherDiagnosticTest {
    @Test void nativeReturnCallbackOnAnotherThreadRetainsOriginAndDoesNotLeakContext() throws Exception {
        var channel = mock(Channel.class);
        var connection = mock(Connection.class);
        var connections = mock(ConnectionFactory.class);
        when(connections.createConnection()).thenReturn(connection);
        when(connection.createChannel(false)).thenReturn(channel);
        var callback = new java.util.concurrent.atomic.AtomicReference<com.rabbitmq.client.ReturnListener>();
        doAnswer(call -> { callback.set(call.getArgument(0)); return null; })
                .when(channel).addReturnListener(any(com.rabbitmq.client.ReturnListener.class));
        var events = new CopyOnWriteArrayList<MapFirstDiagnosticEvent>();
        var callbackFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        when(channel.waitForConfirms(anyLong())).thenAnswer(call -> {
            Thread nativeThread = Thread.startVirtualThread(() -> {
                try {
                    callback.get().handleReturn(312, "PRIVATE_AUTH_CANARY", "private.exchange", "private.route",
                            new com.rabbitmq.client.AMQP.BasicProperties(), new byte[]{1});
                    // Outside the attached callback frame, no report may join the old invocation.
                    MapFirstDiagnosticContext.report(Stage.PUBLISH, Branch.DIAGNOSTIC_GAP,
                            Outcome.GAP, Reason.CONTEXT_MISMATCH);
                } catch (Throwable failure) { callbackFailure.set(failure); }
            });
            nativeThread.join(2_000);
            assertThat(nativeThread.isAlive()).isFalse();
            assertThat(callbackFailure.get()).isNull();
            return true;
        });
        UUID job = UUID.randomUUID();
        try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
            MapFirstDiagnosticContext.bindJob(job, 1, -1);
            try (var publisher = new RabbitPlaceEnrichmentPublisher(connections,
                    new RabbitPlaceEnrichmentRequestEncoder(), Duration.ofSeconds(2))) {
                assertThat(publisher.publish(new PublishRequest(job, "123456789",
                        Instant.parse("2026-09-02T01:23:45Z")), Route.PRIMARY))
                        .isEqualTo(PublishResult.PUBLISH_RETURNED);
            }
        }
        String invocation = events.getFirst().invocationTrace();
        assertThat(events).filteredOn(e -> e.branch() == Branch.PUBLISH_CALLBACK)
                .hasSize(1).allMatch(e -> e.invocationTrace().equals(invocation)
                        && e.jobTrace().equals(MapFirstDiagnosticContext.jobTrace(job)));
        assertThat(events).anyMatch(e -> e.reason() == Reason.PUBLISH_RETURNED)
                .noneMatch(e -> e.reason() == Reason.CONTEXT_MISMATCH);
        assertThat(events.stream().map(com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder::encode)
                .reduce("", String::concat)).doesNotContain("PRIVATE_AUTH_CANARY", "private.exchange", "private.route");
        verify(channel).abort(); verify(connection).close();
    }

    @Test void actualConfirmedPublisherDelayedCleanupAfterEndCannotDisappearOrClaimCompleteness() throws Exception {
        var fixture = new Fixture(false, false);
        try {
            List<MapFirstDiagnosticEvent> events = new CopyOnWriteArrayList<>();
            try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
                MapFirstDiagnosticContext.bindJob(fixture.job, 1, -1);
                assertThat(fixture.publisher.publish(fixture.request, Route.PRIMARY)).isEqualTo(PublishResult.CONFIRMED);
                assertThat(fixture.cleanupEntered.await(1, TimeUnit.SECONDS)).isTrue();
            }
            String invocation = events.getFirst().invocationTrace();
            long end = events.stream().filter(e -> e.kind() == Kind.INVOCATION_END).findFirst().orElseThrow().sequence();
            fixture.release.countDown(); fixture.publisher.close();
            assertThat(events.stream().filter(e -> e.sequence() > end)).isNotEmpty()
                    .allMatch(e -> e.kind() == Kind.GAP && e.reason() == Reason.AFTER_INVOCATION_END &&
                            e.invocationTrace().equals(invocation) && e.stage() == Stage.PUBLISH);
            assertThat(events.stream().filter(e -> e.kind() == Kind.INVOCATION_END)).hasSize(1)
                    .allMatch(e -> e.outcome() == Outcome.UNKNOWN);
            verify(fixture.channel).abort(); verify(fixture.connection).close();
        } finally { fixture.release.countDown(); }
    }

    @Test void actualTimeoutCancelAndCleanupExceptionKeepSameBusinessResultsButCarryOriginatingTrace() throws Exception {
        var fixture = new Fixture(true, true);
        List<MapFirstDiagnosticEvent> events = new CopyOnWriteArrayList<>();
        try {
            try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
                MapFirstDiagnosticContext.bindJob(fixture.job, 1, -1);
                assertThat(fixture.publisher.publish(fixture.request, Route.RETRY_60_SECONDS)).isEqualTo(PublishResult.PUBLISH_TIMEOUT);
                assertThat(fixture.cleanupEntered.await(1, TimeUnit.SECONDS)).isTrue();
            }
            fixture.release.countDown();
            assertThatThrownBy(fixture.publisher::close).isInstanceOf(IllegalStateException.class)
                    .hasMessage("publisher cleanup failed");
            String trace = MapFirstDiagnosticContext.jobTrace(fixture.job);
            assertThat(events).anyMatch(e -> e.branch() == Branch.PUBLISH_WAIT && e.reason() == Reason.PUBLISH_WAIT_TIMEOUT)
                    .anyMatch(e -> e.kind() == Kind.GAP && e.reason() == Reason.AFTER_INVOCATION_END &&
                            e.jobTrace().equals(trace) && e.stage() == Stage.PUBLISH);
            verify(fixture.connection).close();
        } finally { fixture.release.countDown(); }
    }

    private static final class Fixture {
        final UUID job = UUID.randomUUID();
        final PublishRequest request = new PublishRequest(job, "123456789", Instant.parse("2026-09-02T01:23:45Z"));
        final CountDownLatch cleanupEntered = new CountDownLatch(1), release = new CountDownLatch(1);
        final Channel channel = mock(Channel.class);
        final Connection connection = mock(Connection.class);
        final RabbitPlaceEnrichmentPublisher publisher;
        Fixture(boolean timeout, boolean cleanupFails) throws Exception {
            var connections = mock(ConnectionFactory.class);
            when(connections.createConnection()).thenReturn(connection);
            when(connection.createChannel(false)).thenReturn(channel);
            if (timeout) when(channel.waitForConfirms(anyLong())).thenAnswer(call -> {
                Thread.sleep(1_000); return true;
            });
            else when(channel.waitForConfirms(anyLong())).thenReturn(true);
            doAnswer(call -> {
                cleanupEntered.countDown();
                if (!release.await(2, TimeUnit.SECONDS)) throw new IOException("fixture cleanup release timed out");
                if (cleanupFails) throw new IOException("PRIVATE_AUTH_CANARY");
                return null;
            }).when(channel).abort();
            publisher = new RabbitPlaceEnrichmentPublisher(connections, new RabbitPlaceEnrichmentRequestEncoder(), Duration.ofMillis(timeout ? 100 : 1_000));
        }
    }
}
