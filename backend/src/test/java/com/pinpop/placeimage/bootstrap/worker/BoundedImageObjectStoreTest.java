package com.pinpop.placeimage.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.pinpop.placeimage.application.port.in.PlaceImages;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.application.service.PlaceImageService;
import com.pinpop.placeimage.infrastructure.storage.S3ImageObjectStore;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.http.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

class BoundedImageObjectStoreTest {
    static final String KEY = "place-images/v1/00000000-0000-0000-0000-000000000000.webp";
    static void awaitIgnoringInterrupt(CountDownLatch latch) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (latch.getCount() > 0 && System.nanoTime() < end) {
            try { if (latch.await(50, TimeUnit.MILLISECONDS)) return; }
            catch (InterruptedException ignored) { }
        }
        if (latch.getCount() > 0) throw new AssertionError("synthetic upload did not exit");
    }
    @Test void actualSdkCredentialWaitIsBoundedBeforeAnyHttpCall() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var exited = new CountDownLatch(1);
        var httpCalls = new AtomicInteger();
        SdkHttpClient http = new SdkHttpClient() {
            public void close() { }
            public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
                httpCalls.incrementAndGet(); throw new AssertionError("no cloud request is permitted");
            }
        };
        try (var client = S3Client.builder().region(Region.AP_NORTHEAST_2).httpClient(http)
                .credentialsProvider(() -> {
                    entered.countDown();
                    try { awaitIgnoringInterrupt(release); throw new IllegalStateException("credential-private-sentinel"); }
                    finally { exited.countDown(); }
                }).overrideConfiguration(c -> c.apiCallTimeout(Duration.ofMillis(50)).apiCallAttemptTimeout(Duration.ofMillis(50))).build();
             var store = new BoundedImageObjectStore(new S3ImageObjectStore(client, "synthetic-image-fixture"))) {
            long start = System.nanoTime();
            try {
                assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofSeconds(1)))
                    .isInstanceOf(ImageFailure.class).hasMessage("TIMEOUT").hasNoCause();
                assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isBetween(800L, 2500L);
                assertThat(entered.getCount()).isZero(); assertThat(httpCalls).hasValue(0);
                assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofSeconds(1)))
                    .isInstanceOf(ImageFailure.class).hasMessage("TIMEOUT");
            } finally { release.countDown(); assertThat(exited.await(3, TimeUnit.SECONDS)).isTrue(); }
        }
    }
    @Test void cancelledFutureRetainsCapacityUntilActualUploadExitThenAllowsRecovery() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var exited = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var store = new BoundedImageObjectStore((key, bytes, remaining) -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                try { awaitIgnoringInterrupt(release); } finally { exited.countDown(); }
            }
        })) {
            try {
                assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofMillis(200))).hasMessage("TIMEOUT");
                assertThat(entered.getCount()).isZero();
                for (int i = 0; i < 20; i++)
                    assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofMillis(200))).hasMessage("TIMEOUT");
                assertThat(calls).hasValue(1);
            } finally { release.countDown(); assertThat(exited.await(3, TimeUnit.SECONDS)).isTrue(); }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (calls.get() == 1 && System.nanoTime() < end) {
                try { store.put(KEY, new byte[]{1}, Duration.ofMillis(200)); }
                catch (ImageFailure pending) { assertThat(pending.reason()).isEqualTo(ImageFailure.Reason.TIMEOUT); Thread.sleep(1); }
            }
            assertThat(calls).hasValue(2);
        }
    }
    @Test void interruptedCallerAndRuntimeCloseCancelWithoutReleasingAnActiveTaskEarly() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var exited = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var store = new BoundedImageObjectStore((key, bytes, remaining) -> {
            calls.incrementAndGet(); entered.countDown();
            try { awaitIgnoringInterrupt(release); } finally { exited.countDown(); }
        });
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofSeconds(5))).hasMessage("CANCELLED");
            assertThat(Thread.currentThread().isInterrupted()).isTrue(); assertThat(calls).hasValue(0);
        } finally { Thread.interrupted(); }
        var result = new CompletableFuture<String>();
        Thread caller = Thread.ofVirtual().start(() -> {
            try { store.put(KEY, new byte[]{1}, Duration.ofSeconds(5)); result.complete("unexpected-success"); }
            catch (ImageFailure failure) { result.complete(failure.reason() + ":" + Thread.currentThread().isInterrupted()); }
        });
        try {
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue(); caller.interrupt();
            assertThat(result.get(1, TimeUnit.SECONDS)).isEqualTo("CANCELLED:true");
            assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofSeconds(1))).hasMessage("TIMEOUT");
            store.close();
            assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofSeconds(1))).hasMessage("CANCELLED");
            assertThat(calls).hasValue(1);
        } finally { store.close(); release.countDown(); assertThat(exited.await(3, TimeUnit.SECONDS)).isTrue(); }
    }
    @Test void uploadTimeoutStopsRemainingCandidatesAndLateSuccessCannotPublishTheReservedObject() throws Exception {
        var repository = mock(ImageRepository.class);
        UUID place = UUID.randomUUID(), delivery = UUID.randomUUID(), old = UUID.randomUUID();
        var claim = new ImageRepository.Claim(UUID.randomUUID(), place, 1, Instant.now().plusSeconds(45));
        var reservations = new CopyOnWriteArrayList<ImageRepository.PendingAsset>();
        var current = new AtomicReference<List<UUID>>(List.of(old));
        when(repository.claim(eq(place), eq(delivery), any())).thenReturn(Optional.of(claim));
        when(repository.reserve(eq(claim), any(), any())).thenAnswer(call -> { reservations.add(call.getArgument(1)); return true; });
        when(repository.finish(eq(claim), anyList(), anyString(), any())).thenAnswer(call -> {
            List<UUID> selected = call.getArgument(1); if (!selected.isEmpty()) current.set(List.copyOf(selected)); return true;
        });
        var release = new CountDownLatch(1); var exited = new CountDownLatch(1);
        var uploaded = new CopyOnWriteArrayList<String>(); var downloads = new AtomicInteger();
        var candidates = List.of(
            new PlaceImages.Candidate(URI.create("https://images.example.org/one?signature=private-sentinel"), URI.create("https://source.example.org/private-token"), PlaceImages.Path.BODY, 1),
            new PlaceImages.Candidate(URI.create("https://images.example.org/two?signature=private-sentinel"), URI.create("https://source.example.org/private-token"), PlaceImages.Path.BODY, 2));
        try (var store = new BoundedImageObjectStore((key, bytes, remaining) -> {
            try { awaitIgnoringInterrupt(release); uploaded.add(key); } finally { exited.countDown(); }
        })) {
            var service = new PlaceImageService(repository,
                (url, remaining) -> { downloads.incrementAndGet(); return new ImageCodec.Encoded(new byte[]{1}, 1, 1); },
                (key, bytes, remaining) -> store.put(key, bytes, Duration.ofMillis(200)));
            try {
                assertThat(service.collect(place, delivery, candidates).status()).isEqualTo(PlaceImages.Status.FAILED);
                assertThat(downloads).hasValue(1); assertThat(reservations).hasSize(1); assertThat(current.get()).containsExactly(old);
                assertThat(candidates).allSatisfy(c -> { assertThat(c.image()).isNull(); assertThat(c.sourcePage()).isNull(); });
                assertThat(reservations.toString()).doesNotContain("private-sentinel", "private-token", "images.example.org");
                verify(repository, never()).uploaded(any(), any(), any());
            } finally { release.countDown(); assertThat(exited.await(3, TimeUnit.SECONDS)).isTrue(); }
            assertThat(uploaded).containsExactly(reservations.getFirst().objectKey());
            assertThat(current.get()).containsExactly(old); verify(repository, never()).uploaded(any(), any(), any());
        }
    }
    @Test void normalSequentialUploadsCannotObserveFalseCapacityTimeouts() {
        var calls = new AtomicInteger();
        try (var store = new BoundedImageObjectStore((key, bytes, remaining) -> calls.incrementAndGet())) {
            for (int i = 0; i < 10_000; i++) store.put(KEY, new byte[]{1}, Duration.ofSeconds(5));
            assertThat(calls).hasValue(10_000);
        }
    }
    @Test void unexpectedSdkFailuresExposeOnlyTheClosedStorageReason() {
        try (var store = new BoundedImageObjectStore((key, bytes, remaining) -> { throw new IllegalStateException("private-sentinel"); })) {
            assertThatThrownBy(() -> store.put(KEY, new byte[]{1}, Duration.ofSeconds(1)))
                .isInstanceOf(ImageFailure.class).hasMessage("STORAGE").hasNoCause();
        }
    }
}
