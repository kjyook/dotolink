package com.pinpop.auth.bootstrap.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase.Outcome;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.messaging.account.*;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SqsUnlinkDeliveryTest {
    private static final Instant NOW = Instant.parse("2026-10-24T00:30:00Z");
    private final RabbitUnlinkEventCodec codec = new RabbitUnlinkEventCodec();
    private final ProcessUnlinkEventUseCase processor = mock(ProcessUnlinkEventUseCase.class);
    private final PublishUnlinkEventPort publisher = mock(PublishUnlinkEventPort.class);
    private final AuthUnlinkInvariantReadiness invariants = new AuthUnlinkInvariantReadiness(mock(AuthUnlinkPersistencePort.class));
    private final SqsUnlinkDelivery handler = new SqsUnlinkDelivery(codec, processor, publisher, invariants,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test void committedDuplicateAndStaleCanDeleteButInvariantAndPoisonGoToDlq() {
        var event = event(0);
        when(processor.process(event)).thenReturn(Outcome.COMMITTED, Outcome.DUPLICATE, Outcome.STALE_ACK, Outcome.TERMINAL_INVARIANT);
        for (int i = 0; i < 3; i++) assertThat(handler.handle(delivery(event, NOW))).isZero();
        assertThat(handler.handle(delivery(event, NOW))).isEqualTo(-1);
        assertThat(invariants.status()).isEqualTo(AuthUnlinkInvariantReadiness.Status.DOWN);
        assertThat(handler.handle(new SqsUnlinkQueue.Delivery("{}", "receipt", "100"))).isEqualTo(-1);
        verify(processor, times(4)).process(any());
        verifyNoInteractions(publisher);
    }

    @Test void futureRetryConfirmsTheNextEnvelopeBeforeAllowingOriginalDeletion() {
        for (int attempt = 0; attempt < 3; attempt++) {
            var event = event(attempt);
            when(processor.process(event)).thenReturn(Outcome.FUTURE_RETRY);
            var route = switch (attempt) {
                case 0 -> PublishUnlinkEventPort.Route.RETRY_1M;
                case 1 -> PublishUnlinkEventPort.Route.RETRY_5M;
                default -> PublishUnlinkEventPort.Route.RETRY_30M;
            };
            when(publisher.publishConfirmed(event.nextAttempt(), route, Duration.ofMillis(750))).thenReturn(false, true);
            assertThat(handler.handle(delivery(event, NOW))).isEqualTo(60);
            assertThat(handler.handle(delivery(event, NOW))).isZero();
            verify(publisher, times(2)).publishConfirmed(event.nextAttempt(), route, Duration.ofMillis(750));
        }
    }

    @Test void thirtyMinuteRetryUsesOriginalSqsSentTimestampAcrossRedeliveries() {
        var event = event(3);
        Instant sent = NOW.minusSeconds(900).plusMillis(1);
        assertThat(handler.handle(delivery(event, sent))).isEqualTo(901);
        var later = new SqsUnlinkDelivery(codec, processor, publisher, invariants,
                Clock.fixed(NOW.plusSeconds(300), ZoneOffset.UTC));
        assertThat(later.handle(delivery(event, sent))).isEqualTo(601);
        verifyNoInteractions(processor, publisher);
        when(processor.process(event)).thenReturn(Outcome.FUTURE_RETRY);
        assertThat(handler.handle(delivery(event, NOW.minusSeconds(1800)))).isEqualTo(-1);
        verifyNoInteractions(publisher);
    }

    @Test void missingTimestampAndTransportFailureNeverAdvanceTheBusinessAttempt() {
        var event = event(3);
        assertThat(handler.handle(new SqsUnlinkQueue.Delivery(
                new String(codec.encode(event), StandardCharsets.UTF_8), "receipt", null))).isEqualTo(60);
        verifyNoInteractions(processor, publisher);
        var first = event(0);
        when(processor.process(first)).thenThrow(new IllegalStateException());
        assertThat(handler.handle(delivery(first, NOW))).isEqualTo(60);
        verifyNoInteractions(publisher);
    }

    private SqsUnlinkQueue.Delivery delivery(UnlinkEvent event, Instant sent) {
        return new SqsUnlinkQueue.Delivery(new String(codec.encode(event), StandardCharsets.UTF_8),
                "receipt", Long.toString(sent.toEpochMilli()));
    }

    private static UnlinkEvent event(int attempt) {
        return new UnlinkEvent(UUID.randomUUID(), attempt, new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]),
                Instant.parse("2026-10-24T00:00:00.123456Z"), UnlinkReferrer.OTHER);
    }
}
