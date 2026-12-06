package com.pinpop.auth.infrastructure.messaging.account;

import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.domain.account.UnlinkEvent;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;

/** Bounds the complete handoff, including SDK credential acquisition, by the ingress budget. */
public final class SqsUnlinkPublisher implements PublishUnlinkEventPort, AutoCloseable {
    private final SqsUnlinkQueue queue;
    private final RabbitUnlinkEventCodec codec;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("pinpop-unlink-sqs-send-", 0).factory());

    public SqsUnlinkPublisher(SqsUnlinkQueue queue, RabbitUnlinkEventCodec codec) {
        this.queue = queue;
        this.codec = codec;
    }

    @Override public boolean publishConfirmed(UnlinkEvent event, Route route, Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()
                || timeout.compareTo(Duration.ofMillis(750)) > 0) {
            throw new IllegalArgumentException("invalid unlink publish timeout");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        Future<Boolean> task;
        try {
            task = executor.submit(() -> {
                String body = new String(codec.encode(event), StandardCharsets.UTF_8);
                int delay = switch (route) {
                    case PRIMARY -> 0;
                    case RETRY_1M -> 60;
                    case RETRY_5M -> 300;
                    case RETRY_30M -> 900;
                };
                long remaining = deadline - System.nanoTime();
                return remaining > 0 && queue.send(body, delay, Duration.ofNanos(remaining),
                        () -> !Thread.currentThread().isInterrupted() && System.nanoTime() < deadline);
            });
        } catch (RejectedExecutionException stopped) { return false; }
        try { return task.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (InterruptedException interrupted) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException failure) {
            task.cancel(true);
            return false;
        }
    }

    @Override public void close() { executor.shutdownNow(); }
}
