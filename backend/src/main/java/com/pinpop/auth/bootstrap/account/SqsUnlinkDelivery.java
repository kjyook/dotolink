package com.pinpop.auth.bootstrap.account;

import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkQueue;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

/** Wires the existing auth envelope/use case to the selected delivery mechanism. */
final class SqsUnlinkDelivery {
    private final RabbitUnlinkEventCodec codec;
    private final ProcessUnlinkEventUseCase processor;
    private final PublishUnlinkEventPort publisher;
    private final AuthUnlinkInvariantReadiness invariants;
    private final Clock clock;

    SqsUnlinkDelivery(RabbitUnlinkEventCodec codec, ProcessUnlinkEventUseCase processor,
            PublishUnlinkEventPort publisher, AuthUnlinkInvariantReadiness invariants, Clock clock) {
        this.codec = codec; this.processor = processor; this.publisher = publisher;
        this.invariants = invariants; this.clock = clock;
    }

    int handle(SqsUnlinkQueue.Delivery delivery) {
        UnlinkEvent event;
        try { event = codec.decode(delivery.body().getBytes(StandardCharsets.UTF_8)); }
        catch (IllegalArgumentException | NullPointerException poison) { return -1; }
        if (event.deliveryAttempt() == 3) {
            try {
                long sent = Long.parseLong(delivery.sentTimestamp());
                long now = clock.millis();
                if (sent <= 0 || sent > now) return 60;
                long remaining = Math.addExact(sent, 1_800_000L) - now;
                if (remaining > 0) return (int) Math.min(1_800, (remaining + 999) / 1_000);
            } catch (RuntimeException invalidTimestamp) { return 60; }
        }
        try {
            return switch (processor.process(event)) {
                case COMMITTED, DUPLICATE, STALE_ACK -> 0;
                case TERMINAL_INVARIANT -> { invariants.markTerminalInvariant(); yield -1; }
                case FUTURE_RETRY -> retry(event);
            };
        } catch (RuntimeException unavailable) { return 60; }
    }

    private int retry(UnlinkEvent event) {
        if (event.deliveryAttempt() == 3) return -1;
        UnlinkEvent next = event.nextAttempt();
        var route = switch (next.deliveryAttempt()) {
            case 1 -> PublishUnlinkEventPort.Route.RETRY_1M;
            case 2 -> PublishUnlinkEventPort.Route.RETRY_5M;
            case 3 -> PublishUnlinkEventPort.Route.RETRY_30M;
            default -> throw new IllegalArgumentException("invalid unlink attempt");
        };
        return publisher.publishConfirmed(next, route, Duration.ofMillis(750)) ? 0 : 60;
    }
}
