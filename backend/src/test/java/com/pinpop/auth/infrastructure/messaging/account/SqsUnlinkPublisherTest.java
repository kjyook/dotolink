package com.pinpop.auth.infrastructure.messaging.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort.Route;
import com.pinpop.auth.domain.account.*;
import com.pinpop.auth.domain.model.SubjectLookup;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SqsUnlinkPublisherTest {
    private final SqsUnlinkQueue queue = mock(SqsUnlinkQueue.class);
    private final UnlinkEvent event = new UnlinkEvent(UUID.randomUUID(), 0,
            new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]),
            Instant.parse("2026-10-24T00:00:00.123456Z"), UnlinkReferrer.OTHER);

    @Test void preservesEnvelopeAndUsesNativeDelayWithinTheFifteenMinuteLimit() {
        when(queue.send(anyString(), anyInt(), any(), any())).thenReturn(true);
        var codec = new RabbitUnlinkEventCodec();
        try (var publisher = new SqsUnlinkPublisher(queue, codec)) {
            for (Route route : Route.values())
                assertThat(publisher.publishConfirmed(event, route, Duration.ofMillis(750))).isTrue();
        }
        var body = new String(codec.encode(event), java.nio.charset.StandardCharsets.UTF_8);
        for (int delay : new int[] {0, 60, 300, 900}) verify(queue).send(eq(body), eq(delay), any(), any());
    }

    @Test void completePublishBudgetIncludesBlockedTransportSetup() throws Exception {
        var interrupted = new CountDownLatch(1);
        when(queue.send(anyString(), anyInt(), any(), any())).thenAnswer(call -> {
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException stopped) { interrupted.countDown(); Thread.currentThread().interrupt(); }
            return false;
        });
        try (var publisher = new SqsUnlinkPublisher(queue, new RabbitUnlinkEventCodec())) {
            long start = System.nanoTime();
            assertThat(publisher.publishConfirmed(event, Route.PRIMARY, Duration.ofMillis(100))).isFalse();
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
            assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
        }
    }
}
