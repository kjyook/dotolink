package com.pinpop.providerconcurrency.application.service;

import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity.Kind.*;
import static com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort.Phase.*;

class WeightedImageResourceCapacityTest {
    @Test void ocrTakesBothUnitsAtomicallyAndCannotBeBypassedByAnotherCodec() throws Exception {
        var events = new CopyOnWriteArrayList<ImageResourceObservationPort.Observation>();
        try (var capacity = new WeightedImageResourceCapacity(events::add); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = capacity.acquire(CODEC, deadline(), () -> true);
            first.childStarted();
            var ocr = threads.submit(() -> capacity.acquire(OCR, deadline(), () -> true));
            await(() -> events.stream().anyMatch(e -> e.kind() == ImageResourceObservationPort.Kind.OCR && e.phase() == WAITING));
            var later = threads.submit(() -> capacity.acquire(CODEC, deadline(), () -> true));
            await(() -> events.stream().anyMatch(e -> e.snapshot().codecWaiters() == 1));
            assertThat(later.isDone()).isFalse();
            first.close();
            var model = ocr.get(2, TimeUnit.SECONDS);
            model.childStarted();
            assertThat(later.isDone()).isFalse();
            model.close();
            var finalCodec = later.get(2, TimeUnit.SECONDS);
            finalCodec.childStarted();
            finalCodec.close();
            assertThat(events).allSatisfy(e -> {
                assertThat(e.snapshot().units()).isBetween(0, 2);
                assertThat(e.snapshot().codecChildren()).isBetween(0, 2);
                assertThat(e.snapshot().ocrChildren()).isBetween(0, 1);
                assertThat(e.snapshot().ocrChildren() * e.snapshot().codecChildren()).isZero();
            });
            assertThat(events.getLast().snapshot().units()).isZero();
        }
    }

    @Test void cancelledHeadIsRemovedAndOnlyOneOcrMayWait() throws Exception {
        var events = new CopyOnWriteArrayList<ImageResourceObservationPort.Observation>();
        var permitted = new AtomicBoolean(true);
        try (var capacity = new WeightedImageResourceCapacity(events::add); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var active = capacity.acquire(CODEC, deadline(), () -> true);
            var ocr = threads.submit(() -> capacity.acquire(OCR, deadline(), permitted::get));
            await(() -> events.stream().anyMatch(e -> e.snapshot().ocrWaiters() == 1));
            assertThatThrownBy(() -> capacity.acquire(OCR, deadline(), () -> true))
                    .isInstanceOfSatisfying(ImageResourceCapacity.Rejected.class,
                            e -> assertThat(e.reason()).isEqualTo(ImageResourceCapacity.Rejection.BUSY));
            var later = threads.submit(() -> capacity.acquire(CODEC, deadline(), () -> true));
            permitted.set(false);
            assertThatThrownBy(() -> ocr.get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(ImageResourceCapacity.Rejected.class);
            later.get(2, TimeUnit.SECONDS).close();
            active.close();
            assertThat(events.getLast().snapshot().units()).isZero();
            assertThat(events.getLast().snapshot().ocrWaiters()).isZero();
        }
    }

    @Test void waitingUsesOriginalDeadlineAndUnknownChildDurationRemainsAbsent() throws Exception {
        var events = new CopyOnWriteArrayList<ImageResourceObservationPort.Observation>();
        try (var capacity = new WeightedImageResourceCapacity(events::add)) {
            var active = capacity.acquire(OCR, deadline(), () -> true);
            long start = System.nanoTime();
            assertThatThrownBy(() -> capacity.acquire(CODEC, start + TimeUnit.MILLISECONDS.toNanos(80), () -> true))
                    .isInstanceOfSatisfying(ImageResourceCapacity.Rejected.class,
                            e -> assertThat(e.reason()).isEqualTo(ImageResourceCapacity.Rejection.TIMED_OUT));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
            active.close();
            active.close();
            assertThat(events.stream().filter(e -> e.phase() == RELEASED).toList()).singleElement().satisfies(e -> {
                assertThat(e.childDuration()).isNull();
                assertThat(e.heldDuration()).isNotNull();
            });
            assertThat(events.stream().filter(e -> e.phase() == REJECTED).toList()).singleElement()
                    .satisfies(e -> assertThat(e.heldDuration()).isNull());
        }
    }

    @Test void shutdownWakesWaitersButDoesNotReturnAnActiveChildLease() throws Exception {
        var events = new CopyOnWriteArrayList<ImageResourceObservationPort.Observation>();
        try (var capacity = new WeightedImageResourceCapacity(events::add); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var active = capacity.acquire(OCR, deadline(), () -> true);
            active.childStarted();
            var waiting = threads.submit(() -> capacity.acquire(CODEC, deadline(), () -> true));
            await(() -> events.stream().anyMatch(e -> e.phase() == WAITING));
            capacity.close();
            assertThatThrownBy(() -> waiting.get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(ImageResourceCapacity.Rejected.class);
            assertThat(events.getLast().snapshot().units()).isEqualTo(2);
            assertThat(events.getLast().snapshot().ocrChildren()).isOne();
            active.close();
            assertThat(events.getLast().snapshot().units()).isZero();
            assertThat(events.getLast().childDuration()).isNotNull();
        }
    }

    @Test void observerAndAuthorityCallbacksNeverHoldTheGovernorMutex() throws Exception {
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var last = new AtomicReference<ImageResourceObservationPort.Observation>();
        try (var capacity = new WeightedImageResourceCapacity(e -> {
            last.set(e);
            if (e.phase() == ACQUIRED && e.snapshot().units() == 2) {
                entered.countDown();
                try { if (!resume.await(3, TimeUnit.SECONDS)) throw new AssertionError("callback blocked"); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            }
        }); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = capacity.acquire(CODEC, deadline(), () -> true);
            var second = threads.submit(() -> capacity.acquire(CODEC, deadline(), () -> true));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            try { threads.submit(first::close).get(1, TimeUnit.SECONDS); }
            finally { resume.countDown(); }
            second.get(2, TimeUnit.SECONDS).close();
            var authorityEntered = new CountDownLatch(1);
            var authorityResume = new CountDownLatch(1);
            var held = capacity.acquire(CODEC, deadline(), () -> true);
            var blocked = threads.submit(() -> capacity.acquire(CODEC, deadline(), () -> {
                authorityEntered.countDown();
                try { return authorityResume.await(3, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { return false; }
            }));
            assertThat(authorityEntered.await(2, TimeUnit.SECONDS)).isTrue();
            try { threads.submit(held::close).get(1, TimeUnit.SECONDS); }
            finally { authorityResume.countDown(); }
            blocked.get(2, TimeUnit.SECONDS).close();
            assertThat(last.get().snapshot().units()).isZero();
        }
    }

    @Test void failingAuthorityAndObservationDoNotLeakWaitersOrUnits() throws Exception {
        var events = new CopyOnWriteArrayList<ImageResourceObservationPort.Observation>();
        var fail = new AtomicBoolean();
        try (var capacity = new WeightedImageResourceCapacity(e -> { events.add(e); throw new IllegalStateException(); });
             var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var active = capacity.acquire(OCR, deadline(), () -> true);
            var waiting = threads.submit(() -> capacity.acquire(CODEC, deadline(), () -> {
                if (fail.get()) throw new IllegalArgumentException("authority unavailable");
                return true;
            }));
            await(() -> events.stream().anyMatch(e -> e.phase() == WAITING));
            fail.set(true);
            assertThatThrownBy(() -> waiting.get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalArgumentException.class);
            active.close();
            assertThat(events.getLast().snapshot().units()).isZero();
            assertThat(events.getLast().snapshot().codecWaiters()).isZero();
        }
    }

    private static long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(5); }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long end = deadline();
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(5);
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
