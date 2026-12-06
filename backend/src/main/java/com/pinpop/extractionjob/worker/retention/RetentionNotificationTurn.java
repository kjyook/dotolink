package com.pinpop.extractionjob.worker.retention;

import static com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.Outcome.*;
import static com.pinpop.extractionjob.domain.RetentionNotificationPolicy.IN_FLIGHT_LIMIT;

import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase;
import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.Claim;
import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.Outcome;
import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.Submission;
import com.pinpop.extractionjob.worker.push.ApnsTransport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Mutable dispatch state belongs to the existing single scheduler; HTTP only publishes completions. */
public final class RetentionNotificationTurn {
    private static final long TURN_NANOS = Duration.ofSeconds(3).toNanos();
    private static final long SEND_NANOS = Duration.ofSeconds(2).toNanos();

    private final ScheduledExecutorService scheduler;
    private final RunRetentionNotificationUseCase work;
    private final ApnsTransport apns;
    private final ArrayDeque<Claim> waiting = new ArrayDeque<>();
    private final Map<Claim, CompletableFuture<ApnsTransport.Response>> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Completed> completed = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean continuation = new AtomicBoolean();
    private long deadline;
    private boolean exhausted;
    private boolean accepting;
    private volatile boolean stopped;

    public RetentionNotificationTurn(ScheduledExecutorService scheduler, RunRetentionNotificationUseCase work,
            ApnsTransport apns) {
        this.scheduler = scheduler;
        this.work = work;
        this.apns = apns;
    }

    public void open(long tickScheduledAt, boolean extractionIdle) {
        long now = System.nanoTime();
        if (!extractionIdle || this.stopped) return;
        this.deadline = Math.min(tickScheduledAt, now + TURN_NANOS);
        try {
            drain();
            this.accepting = now < this.deadline && this.work.prepare(this.deadline);
            if (!this.accepting) return;
            this.exhausted = false;
            this.scheduler.schedule(this::closeWindow, Math.max(0, this.deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            pump();
        }
        catch (RuntimeException ignored) {
            closeWindow();
        }
    }

    private void pump() {
        if (this.stopped || !this.accepting || System.nanoTime() >= this.deadline) return;
        try {
            drain();
            while (this.inFlight.size() < IN_FLIGHT_LIMIT && System.nanoTime() < this.deadline) {
                if (this.waiting.isEmpty()) {
                    if (this.exhausted) return;
                    this.waiting.addAll(this.work.claim(this.deadline));
                    if (this.waiting.isEmpty()) {
                        this.exhausted = true;
                        return;
                    }
                }
                this.work.begin(this.waiting.removeFirst(), this.deadline).ifPresent(this::submit);
            }
        }
        catch (RuntimeException ignored) {
            closeWindow();
        }
    }

    private void drain() {
        Completed done;
        while (System.nanoTime() < this.deadline && (done = this.completed.peek()) != null) {
            this.work.finish(done.submission(), done.outcome(), done.retryAfter(), done.providerNanos(), this.deadline);
            this.completed.poll();
            this.inFlight.remove(done.submission().claim());
        }
    }

    public void stop() {
        this.stopped = true;
        this.inFlight.values().forEach(future -> future.cancel(true));
    }

    private void submit(Submission submission) {
        long remaining = Math.min(SEND_NANOS, Math.min(this.deadline, submission.sendDeadlineNanos()) - System.nanoTime());
        if (this.stopped || remaining <= 0) return; // A committed STARTED row closes as UNKNOWN if the process cannot send.
        long started = System.nanoTime();
        CompletableFuture<ApnsTransport.Response> request;
        try {
            request = this.apns.sendRetention(new ApnsTransport.RetentionRequest(
                submission.deviceToken(), submission.environment(), submission.bundleId(), submission.apnsId(),
                submission.title(), submission.body(), submission.locator()), Duration.ofNanos(remaining));
        }
        catch (RuntimeException failure) {
            request = CompletableFuture.failedFuture(failure);
        }
        this.inFlight.put(submission.claim(), request);
        if (this.stopped) request.cancel(true);
        var pending = request;
        this.scheduler.schedule(() -> pending.cancel(true), remaining, TimeUnit.NANOSECONDS);
        request.whenComplete((response, error) -> {
            if (this.stopped) return;
            this.completed.add(new Completed(submission, classify(response, error),
                response == null ? null : response.retryAfter(), System.nanoTime() - started));
            requestContinuation();
        });
    }

    private void requestContinuation() {
        if (!this.continuation.compareAndSet(false, true)) return;
        try {
            this.scheduler.execute(() -> {
                this.continuation.set(false);
                pump();
            });
        }
        catch (RejectedExecutionException failure) {
            this.continuation.set(false);
        }
    }

    private void closeWindow() {
        this.accepting = false;
        this.waiting.clear();
        this.inFlight.values().forEach(future -> future.cancel(true));
    }

    private static Outcome classify(ApnsTransport.Response response, Throwable error) {
        if (error != null || response == null || response.status() >= 500) return UNKNOWN;
        if (response.status() == 200) return ACCEPTED;
        if (response.status() == 429) return RETRY;
        if (response.status() == 410 || response.status() == 400
            && ("BadDeviceToken".equals(response.reason()) || "DeviceTokenNotForTopic".equals(response.reason()))) return INVALID_DEVICE;
        return FAILED;
    }

    private record Completed(Submission submission, Outcome outcome, Instant retryAfter, long providerNanos) {}
}
