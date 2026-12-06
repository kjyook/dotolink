package com.pinpop.placeimage.infrastructure.codec;

import com.pinpop.placeimage.application.port.out.ImageCodec;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.pinpop.placeimage.application.port.out.ImageProcessCapacity;
import com.pinpop.placeimage.domain.ImageLimits;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.*;
import static com.pinpop.placeimage.application.port.out.ImageFailure.Reason.*;

/** One bounded child per candidate; decoder threads/native allocations cannot outlive the timeout. */
public final class ProcessImageCodec implements ImageCodec, com.pinpop.placeimage.application.port.out.ImageAssetProcessor, AutoCloseable {
    private final Path directory, jar;
    private final ImageProcessCapacity processCapacity;
    private static final Semaphore STANDALONE_CAPACITY = new Semaphore(2, true);
    private final Semaphore capacity = new Semaphore(1, true);
    private final Semaphore sharedCapacity = new Semaphore(2, true);
    private final java.util.Set<Process> children = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private java.util.function.BiConsumer<Duration,Duration> timing=(queue,processing)->{};
    public ProcessImageCodec withTimingObserver(java.util.function.BiConsumer<Duration,Duration> value){timing=value;return this;}
    private void timing(long queued,long acquired,long started){try{timing.accept(Duration.ofNanos((acquired==0?System.nanoTime():acquired)-queued),started==0?null:Duration.ofNanos(System.nanoTime()-started));}catch(RuntimeException ignored){}}

    /** Bounded standalone compatibility. Production must inject its process singleton. */
    public ProcessImageCodec() {
        this(ProcessImageCodec::standaloneLease);
    }
    public ProcessImageCodec(ImageProcessCapacity processCapacity) {
        this.processCapacity = java.util.Objects.requireNonNull(processCapacity);
        Path created = null;
        try {
            created = Files.createTempDirectory("pinpop-place-image-codec-");
            try (InputStream resource = getClass().getResourceAsStream("/placeimage/codec/place-image-codec.jar")) {
                if (resource == null) throw new IOException();
                Files.copy(resource, created.resolve("codec.jar"));
            }
            directory = created; jar = created.resolve("codec.jar");
        } catch (IOException unavailable) { deleteDirectory(created); throw new ImageFailure(CODEC); }
    }
    @Override public Encoded encode(byte[] input, Duration remaining) {
        return process(input, remaining, false, false, false);
    }
    @Override public Encoded fetchAndEncode(java.net.URI image, Duration remaining) {
        try { PublicImageTarget.validate(image); }
        catch (IOException | RuntimeException invalid) { throw new ImageFailure(INVALID_TARGET); }
        return process(image.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), remaining, true, false, false);
    }
    /** Explicit successor policy; both profiles share the same decoder capacity. */
    public Encoded encodeNaverDirect(byte[] input, Duration remaining) {
        return process(input, remaining, false, true, false);
    }
    public Encoded fetchAndEncodeNaverDirect(java.net.URI image, Duration remaining) {
        try { PublicImageTarget.validate(image); }
        catch (IOException | RuntimeException invalid) { throw new ImageFailure(INVALID_TARGET); }
        return process(image.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), remaining, true, true, false);
    }
    public Encoded encodeShared(byte[] input, Duration remaining) {
        return process(input, remaining, false, true, true);
    }
    public Encoded fetchAndEncodeShared(java.net.URI image, Duration remaining) {
        return fetchAndEncodeShared(image, remaining, () -> {});
    }
    public Encoded fetchAndEncodeShared(java.net.URI image, Duration remaining, Runnable beforeStart) {
        try { PublicImageTarget.validate(image); }
        catch (IOException | RuntimeException invalid) { throw new ImageFailure(INVALID_TARGET); }
        return process(image.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), remaining, true, true, true, null, beforeStart);
    }
    public Encoded fetchAndEncodeScoped(java.net.URI image, Duration remaining, java.util.Map<String, Long> hostWaits) {
        return fetchAndEncodeScoped(image, remaining, hostWaits, () -> {});
    }
    public Encoded fetchAndEncodeScoped(java.net.URI image, Duration remaining, java.util.Map<String, Long> hostWaits, Runnable beforeStart) {
        try { PublicImageTarget.validate(image); }
        catch (IOException | RuntimeException invalid) { throw new ImageFailure(INVALID_TARGET); }
        if (image.toASCIIString().length() > ScopedImageProtocol.URI_LIMIT) throw new ImageFailure(INVALID_TARGET);
        return process(null, remaining, true, true, true, new ScopedImageProtocol.Request(image, hostWaits), beforeStart);
    }
    private Encoded process(byte[] input, Duration remaining, boolean fetch, boolean naverDirect, boolean shared) {
        return process(input, remaining, fetch, naverDirect, shared, null, () -> {});
    }
    private Encoded process(byte[] input, Duration remaining, boolean fetch, boolean naverDirect, boolean shared, ScopedImageProtocol.Request scopedRequest, Runnable beforeStart) {
        java.util.Objects.requireNonNull(beforeStart);
        boolean scoped = scopedRequest != null;
        if (closed) throw new ImageFailure(CODEC);
        if (!scoped && (input == null || input.length == 0 || input.length > ImageLimits.INPUT_BYTES)) throw new ImageFailure(INPUT_LIMIT);
        if (remaining == null || remaining.isNegative() || remaining.isZero()) throw new ImageFailure(TIMEOUT);
        long stageDeadline = System.nanoTime() + remaining.toNanos();
        long deadline = shared ? stageDeadline : System.nanoTime() + Math.min(remaining.toNanos(), TimeUnit.SECONDS.toNanos(ImageLimits.CANDIDATE_SECONDS));
        long waitDeadline = shared ? Math.min(stageDeadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(60)) : deadline;
        Semaphore permits = shared ? sharedCapacity : capacity;
        long queued=System.nanoTime(), acquiredAt=0, started=0;
        boolean acquired = false;
        ImageProcessCapacity.Lease global = null;
        Process process = null;
        ExecutorService io = null;
        try {
            acquired = permits.tryAcquire(Math.max(0, waitDeadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (!acquired) throw new ImageFailure(shared ? QUEUE_TIMEOUT : TIMEOUT);
            try { global = processCapacity.acquire(waitDeadline, () -> !closed && !Thread.currentThread().isInterrupted()); }
            catch (ImageFailure failure) {
                if (!shared && failure.reason() == QUEUE_TIMEOUT) throw new ImageFailure(TIMEOUT);
                throw failure;
            }
            acquiredAt=System.nanoTime();
            if (shared) deadline = Math.min(stageDeadline, acquiredAt + TimeUnit.SECONDS.toNanos(30));
            // A fresh authority check after both waits; never under a capacity/child-start mutex.
            beforeStart.run();
            if (closed || Thread.currentThread().isInterrupted()) throw new ImageFailure(CANCELLED);
            left(deadline);
            var command = new java.util.ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Xmx256m", "-XX:MaxDirectMemorySize=32m", "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + directory,
                    "-jar", jar.toString()));
            if (scoped) command.add("fetch-scoped");
            else if (shared) command.add(fetch ? "fetch-shared" : "decode-shared");
            else if (naverDirect) command.add(fetch ? "fetch-neutral" : "decode-neutral");
            else if (fetch) command.add("fetch");
            ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().clear();
            synchronized (this) {
                if (closed || Thread.currentThread().isInterrupted()) throw new ImageFailure(CANCELLED);
                left(deadline);
                process = builder.start();
                children.add(process);
            }
            started = System.nanoTime();
            global.childStarted();
            io = Executors.newVirtualThreadPerTaskExecutor();
            Process child = process;
            Future<?> writing = io.submit(() -> {
                try (OutputStream stdin = child.getOutputStream()) {
                    byte[] payload = scoped ? ScopedImageProtocol.request(scopedRequest.uri(),
                        scopedRequest.hostWaits(), System.nanoTime() - queued) : input;
                    stdin.write(payload);
                } catch (IOException failure) { throw new ImageFailure(CODEC); }
            });
            Future<Encoded> reading = io.submit(() -> {
                try (var stdout = new DataInputStream(child.getInputStream())) {
                    int width = stdout.readInt();
                    if (scoped && width == ScopedImageProtocol.FAILURE) {
                        var failure = ScopedImageProtocol.failure(stdout);
                        if (failure.outcome() != null && failure.outcome().deferred()
                            && !scopedRequest.hostWaits().containsKey(failure.outcome().hostToken())) throw new ImageFailure(CODEC);
                        throw failure;
                    }
                    if (shared && !scoped && width == -460) {
                        int reason = stdout.readInt(), retryAfter = stdout.readInt();
                        var reasons = ImageFailure.Reason.values();
                        if (reason < 0 || reason >= ImageFailure.Reason.HOST_DEFERRED.ordinal() || retryAfter < 0 || retryAfter > 60 || stdout.read() != -1) throw new ImageFailure(CODEC);
                        throw new ImageFailure(reasons[reason], retryAfter);
                    }
                    if (naverDirect && width == -320) throw new com.pinpop.placeimage.domain.ImageQualityRejection();
                    int height = stdout.readInt(), length = stdout.readInt(), inputByteCount = stdout.readInt();
                    int sourceShortSide = shared ? stdout.readInt() : Math.min(width, height);
                    if (width < 1 || height < 1 || Math.max(width, height) > ImageLimits.LONG_SIDE || length < 1 || length > ImageLimits.OUTPUT_BYTES || inputByteCount < 1 || inputByteCount > ImageLimits.INPUT_BYTES)
                        throw new ImageFailure(OUTPUT_LIMIT);
                    if (shared && (sourceShortSide < 160 || (long) sourceShortSide * sourceShortSide > ImageLimits.PIXELS)) throw new ImageFailure(CODEC);
                    byte[] bytes = stdout.readNBytes(length);
                    if (bytes.length != length || stdout.read() != -1) throw new ImageFailure(CODEC);
                    return new Encoded(bytes, width, height, inputByteCount, sourceShortSide);
                }
            });
            Encoded result;
            try {
                result = reading.get(left(deadline), TimeUnit.NANOSECONDS);
            } catch (ExecutionException failure) {
                if (scoped && failure.getCause() instanceof ImageFailure typed && typed.outcome() != null) {
                    if (!process.waitFor(left(deadline), TimeUnit.NANOSECONDS)) throw new ImageFailure(TIMEOUT);
                    if (process.exitValue() != 1) throw new ImageFailure(CODEC);
                }
                throw failure;
            }
            writing.get(left(deadline), TimeUnit.NANOSECONDS);
            if (!process.waitFor(left(deadline), TimeUnit.NANOSECONDS)) throw new ImageFailure(TIMEOUT);
            if (process.exitValue() != 0) throw new ImageFailure(CODEC);
            return result;
        } catch (TimeoutException expired) { throw new ImageFailure(TIMEOUT); }
        catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw new ImageFailure(CANCELLED); }
        catch (ExecutionException failure) {
            if(shared && closed)throw new ImageFailure(CANCELLED);
            if (failure.getCause() instanceof com.pinpop.placeimage.domain.ImageQualityRejection quality) throw quality;
            if (shared && failure.getCause() instanceof ImageFailure typed) throw typed;
            throw new ImageFailure(CODEC);
        }
        catch (IOException failure) { throw new ImageFailure(CODEC); }
        finally {
            if (process != null) {
                if (process.isAlive()) process.destroyForcibly();
                close(process.getOutputStream()); close(process.getInputStream()); close(process.getErrorStream());
                // A killed child still owns its permit until the OS confirms exit.
                if (acquired && process.isAlive()) {
                    acquired = false;
                    Process child = process;
                    var held = global;
                    global = null;
                    process.onExit().thenRun(() -> release(permits, child, held));
                } else children.remove(process);
            }
            if (io != null) io.shutdownNow();
            if (acquired) release(permits, process, global);
            if (shared) timing(queued,acquiredAt,started);
        }
    }
    private void release(Semaphore permits, Process child, ImageProcessCapacity.Lease global) {
        try { if (global != null) global.close(); }
        finally { synchronized (this) {
            if (child != null) children.remove(child);
            permits.release();
            if (closed && children.isEmpty() && capacity.availablePermits() == 1 && sharedCapacity.availablePermits() == 2) deleteDirectory(directory);
        } }
    }
    private static ImageProcessCapacity.Lease standaloneLease(long deadline, java.util.function.BooleanSupplier permitted) {
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted() || !permitted.getAsBoolean()) throw new ImageFailure(CANCELLED);
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new ImageFailure(QUEUE_TIMEOUT);
                if (STANDALONE_CAPACITY.tryAcquire(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)), TimeUnit.NANOSECONDS)) break;
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new ImageFailure(CANCELLED); }
        return new ImageProcessCapacity.Lease() {
            private final java.util.concurrent.atomic.AtomicBoolean returned = new java.util.concurrent.atomic.AtomicBoolean();
            public void childStarted() { }
            public void close() { if (returned.compareAndSet(false, true)) STANDALONE_CAPACITY.release(); }
        };
    }
    private static long left(long deadline) { long remaining = deadline - System.nanoTime(); if (remaining <= 0) throw new ImageFailure(TIMEOUT); return remaining; }
    private static void close(Closeable stream) { try { stream.close(); } catch (IOException ignored) { } }
    @Override public synchronized void close() {
        closed = true;
        children.forEach(Process::destroyForcibly);
        if (children.isEmpty() && capacity.availablePermits() == 1 && sharedCapacity.availablePermits() == 2) deleteDirectory(directory);
    }
    private static void deleteDirectory(Path directory) {
        if (directory == null) return;
        try (var files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        } catch (IOException ignored) { /* Trusted codec binaries only, no input images/URLs are written here. */ }
    }
}
