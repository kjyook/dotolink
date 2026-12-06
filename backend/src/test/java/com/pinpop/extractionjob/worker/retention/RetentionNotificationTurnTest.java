package com.pinpop.extractionjob.worker.retention;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase;
import com.pinpop.extractionjob.worker.push.ApnsTransport;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RetentionNotificationTurnTest {
    @Test
    void fillsFourthSlotAndImmediatelyReplacesOneCompletionThenClaimsNextDozen() throws Exception {
        var requests = new CopyOnWriteArrayList<CompletableFuture<ApnsTransport.Response>>();
        var claims = new AtomicInteger();
        var fourth = new CountDownLatch(4);
        var fifth = new CountDownLatch(5);
        var thirteenth = new CountDownLatch(13);
        var finished = new AtomicInteger();
        var work = new RunRetentionNotificationUseCase() {
            @Override public boolean prepare(long deadline) { return true; }
            @Override public List<Claim> claim(long deadline) {
                if (claims.incrementAndGet() > 2) return List.of();
                return IntStream.range(0, 12).mapToObj(index -> new Claim(UUID.randomUUID(), UUID.randomUUID())).toList();
            }
            @Override public Optional<Submission> begin(Claim claim, long deadline) {
                return Optional.of(new Submission(claim, UUID.randomUUID(), "aabb", "SANDBOX", "fixture.bundle",
                    "title", "body", "A".repeat(43), false, 0L, deadline));
            }
            @Override public void finish(Submission submission, Outcome outcome, Instant retryAfter, long providerNanos, long deadline) {
                if (outcome == Outcome.ACCEPTED) finished.incrementAndGet();
            }
        };
        var gateway = new ApnsTransport() {
            @Override public Response send(Request unused) { throw new AssertionError("unexpected extraction push"); }
            @Override public CompletableFuture<Response> sendRetention(RetentionRequest request, Duration timeout) {
                assertThat(timeout).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(2));
                var future = new CompletableFuture<Response>();
                requests.add(future);
                fourth.countDown();
                fifth.countDown();
                thirteenth.countDown();
                if (requests.size() >= 5) future.complete(new Response(200, null));
                return future;
            }
        };
        try (var scheduler = Executors.newSingleThreadScheduledExecutor()) {
            var turn = new RetentionNotificationTurn(scheduler, work, gateway);
            scheduler.submit(() -> turn.open(System.nanoTime() + TimeUnit.SECONDS.toNanos(5), false)).get();
            assertThat(claims.get()).isZero();
            scheduler.execute(() -> turn.open(System.nanoTime() + TimeUnit.SECONDS.toNanos(5), true));
            assertThat(fourth.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(requests).hasSize(4);
            requests.getFirst().complete(new ApnsTransport.Response(200, null));
            assertThat(fifth.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(List.copyOf(requests).subList(1, 4)).allMatch(future -> !future.isDone());
            assertThat(thirteenth.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(claims.get()).isGreaterThanOrEqualTo(2);
            assertThat(finished.get()).isPositive();
            turn.stop();
            scheduler.shutdownNow();
        }
    }

    @Test
    void skipsWindowExpiredAtSubmitAndCancelsSlowNextRequestWithoutBlockingScheduler() throws Exception {
        var claimed = new AtomicInteger();
        var began = new AtomicInteger();
        var marked = new AtomicReference<RunRetentionNotificationUseCase.Outcome>();
        var finished = new CountDownLatch(1);
        var request = new CompletableFuture<ApnsTransport.Response>();
        var calls = new AtomicInteger();
        var work = new RunRetentionNotificationUseCase() {
            @Override public boolean prepare(long deadline) { return true; }
            @Override public List<Claim> claim(long deadline) {
                return claimed.getAndIncrement() == 0
                    ? List.of(new Claim(UUID.randomUUID(), UUID.randomUUID()), new Claim(UUID.randomUUID(), UUID.randomUUID()))
                    : List.of();
            }
            @Override public Optional<Submission> begin(Claim claim, long deadline) {
                // One transaction completed after its DB-derived cutoff. The next still has provider time.
                long limit = System.nanoTime() + (began.getAndIncrement() == 0 ? 0 : TimeUnit.MILLISECONDS.toNanos(300));
                return Optional.of(new Submission(claim, UUID.randomUUID(), "aabb", "SANDBOX", "fixture.bundle",
                    "title", "body", "A".repeat(43), false, 0L, limit));
            }
            @Override public void finish(Submission submission, Outcome outcome, Instant retryAfter, long providerNanos, long deadline) {
                marked.set(outcome);
                finished.countDown();
            }
        };
        var gateway = new ApnsTransport() {
            @Override public Response send(Request unused) { throw new AssertionError("unexpected extraction push"); }
            @Override public CompletableFuture<Response> sendRetention(RetentionRequest value, Duration timeout) {
                assertThat(timeout).isPositive().isLessThanOrEqualTo(Duration.ofMillis(300));
                calls.incrementAndGet();
                return request;
            }
        };
        try (var scheduler = Executors.newSingleThreadScheduledExecutor()) {
            var turn = new RetentionNotificationTurn(scheduler, work, gateway);
            scheduler.submit(() -> turn.open(System.nanoTime() + TimeUnit.SECONDS.toNanos(5), true)).get(1, TimeUnit.SECONDS);
            assertThat(calls).hasValue(1);
            assertThat(finished.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(request).isCancelled();
            assertThat(marked).hasValue(RunRetentionNotificationUseCase.Outcome.UNKNOWN);
            turn.stop();
            scheduler.shutdownNow();
        }
    }
}
