package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.infrastructure.persistence.JdbcNeutralImageRepository;
import com.pinpop.placeimage.bootstrap.database.NeutralImageTransactions;
import java.nio.file.*;
import java.util.Objects;
import java.util.function.BiConsumer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Test classpath only: the shared production factory, codec and transactional image collector. */
public final class LocalLiveImageRuntime implements AutoCloseable {
    private final PlaceImageWorkerRuntime runtime;
    public final NeutralImageCollectionAdapter collector;
    public final java.util.concurrent.atomic.AtomicInteger downloadEncodeAttempts=new java.util.concurrent.atomic.AtomicInteger();
    public final java.util.concurrent.atomic.AtomicInteger uploadAttempts=new java.util.concurrent.atomic.AtomicInteger();
    private final ProcessImageCodec codec;
    private final Path root;
    private volatile boolean closed, closing;
    private boolean shutdownAttempted;
    private Throwable shutdownFailure;
    private final CodecShutdownBarrier codecShutdown;
    final StoreShutdownBarrier storeShutdown;
    private static final byte[] CLEANUP_PROBE = cleanupProbe();
    public LocalLiveImageRuntime(JdbcClient jdbc, JdbcTransactionManager manager, Path root,
            BiConsumer<String, Path> serving, java.util.function.Function<ProcessImageCodec, ImageAssetProcessor> offlineProcessor) throws Exception {
        this.root = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (Files.isSymbolicLink(root) || !Files.isDirectory(this.root)) throw new IllegalArgumentException("private object directory required");
        Objects.requireNonNull(serving); codec = new ProcessImageCodec();
        storeShutdown = new StoreShutdownBarrier((key, bytes, budget) -> {
            if (closed || closing || !key.matches("place-images/v1/[0-9a-f-]{36}\\.webp")) throw new IllegalStateException("invalid object key");
            Path target = this.root.resolve(key);
            try { Files.createDirectories(target.getParent());
            if (!target.normalize().startsWith(this.root) || Files.isSymbolicLink(target.getParent())) throw new IllegalStateException("invalid object path");
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE); serving.accept(key, target);
            } catch (java.io.IOException failure) { throw new ImageFailure(ImageFailure.Reason.PERSISTENCE); }
        });
        try {
            codecShutdown = new CodecShutdownBarrier(offlineProcessor == null ? codec::fetchAndEncodeNaverDirect : offlineProcessor.apply(codec));
            runtime = PlaceImageWorkerFactory.create(jdbc, manager, codec, storeShutdown, () -> {}, ImageCollectionObserver.noop(), codecShutdown);
            collector = new NeutralImageCollectionAdapter(new JdbcNeutralImageRepository(jdbc, TransactionSynchronizationManager::isActualTransactionActive),
                new NeutralImageTransactions(manager), runtime::neutralResources, new NeutralImageObserver() {
                    @Override public void transfer(Transfer transfer,boolean success,java.time.Duration duration,Long bytes) {
                        (transfer==Transfer.DOWNLOAD_ENCODE?downloadEncodeAttempts:uploadAttempts).incrementAndGet();
                    }
                });
        } catch (RuntimeException | Error failure) { codec.close(); throw failure; }
    }
    public boolean closed() { return closed; }
    @Override public synchronized void close() throws Exception {
        if (shutdownAttempted) {
            if (shutdownFailure instanceof Exception failure) throw failure;
            if (shutdownFailure instanceof Error failure) throw failure;
            return;
        }
        shutdownAttempted = true;
        closing = true;
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        codecShutdown.beginClose();
        storeShutdown.beginClose();
        Throwable failure = null;
        // A successful public encode waits for prior codec children and its own actual exit.
        // Independently drain real filesystem writes/serving registration, not Future cancellation.
        try { codecShutdown.confirmStopped(remaining -> codec.encode(CLEANUP_PROBE, remaining), deadline); }
        catch (Exception | Error rejected) { failure = rejected; }
        try { runtime.close(); }
        catch (Exception | Error rejected) { if (failure == null) failure = rejected; else if (failure != rejected) failure.addSuppressed(rejected); }
        try { storeShutdown.confirmStopped(deadline); }
        catch (Exception | Error rejected) { if (failure == null) failure = rejected; else if (failure != rejected) failure.addSuppressed(rejected); }
        shutdownFailure = failure;
        if (failure instanceof Exception rejected) throw rejected;
        if (failure instanceof Error rejected) throw rejected;
        closed = true;
    }
    static byte[] cleanupProbe() {
        try {
            var bytes = new java.io.ByteArrayOutputStream();
            try (var output = new javax.imageio.stream.MemoryCacheImageOutputStream(bytes)) {
                if (!javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", output)) throw new IllegalStateException();
            }
            return bytes.toByteArray();
        } catch (java.io.IOException unavailable) { throw new IllegalStateException("codec cleanup probe unavailable"); }
    }
    /** Serialize owned neutral calls and close admission before the public codec termination barrier. */
    static final class CodecShutdownBarrier implements ImageAssetProcessor {
        private final ImageAssetProcessor processor;
        private final java.util.concurrent.locks.ReentrantLock operation = new java.util.concurrent.locks.ReentrantLock();
        private volatile boolean closing;
        CodecShutdownBarrier(ImageAssetProcessor processor) { this.processor = Objects.requireNonNull(processor); }
        boolean closing() { return closing; }
        void beginClose() { closing = true; }
        @Override public ImageCodec.Encoded fetchAndEncode(java.net.URI uri, java.time.Duration remaining) {
            boolean locked = false;
            try {
                if (closing) throw new ImageFailure(ImageFailure.Reason.CANCELLED);
                if (remaining == null || remaining.isNegative() || remaining.isZero()) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                long deadline = System.nanoTime() + Math.min(remaining.toNanos(), java.util.concurrent.TimeUnit.SECONDS.toNanos(5));
                if (!(locked = operation.tryLock(left(deadline).toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS))) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                if (closing) throw new ImageFailure(ImageFailure.Reason.CANCELLED);
                return processor.fetchAndEncode(uri, left(deadline));
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new ImageFailure(ImageFailure.Reason.CANCELLED); }
            finally { if (locked) operation.unlock(); }
        }
        void confirmStopped(java.util.function.Consumer<java.time.Duration> probe, java.time.Duration wait) throws Exception {
            confirmStopped(probe, System.nanoTime() + wait.toNanos());
        }
        void confirmStopped(java.util.function.Consumer<java.time.Duration> probe, long deadline) throws Exception {
            beginClose();
            boolean locked = false;
            try {
                if (!(locked = operation.tryLock(left(deadline).toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS))) throw new IllegalStateException("codec cleanup UNCONFIRMED");
                probe.accept(left(deadline));
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("codec cleanup UNCONFIRMED"); }
            finally { if (locked) operation.unlock(); }
        }
        private static java.time.Duration left(long deadline) {
            long left = deadline - System.nanoTime();
            if (left <= 0) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
            return java.time.Duration.ofNanos(left);
        }
    }
    /** Tracks the actual delegate until file creation and serving registration have both returned. */
    static final class StoreShutdownBarrier implements ImageObjectStore {
        private final ImageObjectStore delegate;
        private final java.util.concurrent.locks.ReentrantLock operation = new java.util.concurrent.locks.ReentrantLock();
        private volatile boolean closing;
        StoreShutdownBarrier(ImageObjectStore delegate) { this.delegate = Objects.requireNonNull(delegate); }
        void beginClose() { closing = true; }
        boolean closing() { return closing; }
        @Override public void put(String key, byte[] bytes, java.time.Duration remaining) {
            boolean locked = false;
            try {
                if (closing) throw new ImageFailure(ImageFailure.Reason.CANCELLED);
                if (remaining == null || remaining.isNegative() || remaining.isZero()) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                long deadline = System.nanoTime() + Math.min(remaining.toNanos(), java.util.concurrent.TimeUnit.SECONDS.toNanos(5));
                long left = deadline - System.nanoTime();
                if (left <= 0 || !(locked = operation.tryLock(left, java.util.concurrent.TimeUnit.NANOSECONDS))) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                if (closing) throw new ImageFailure(ImageFailure.Reason.CANCELLED);
                left = deadline - System.nanoTime();
                if (left <= 0) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                delegate.put(key, bytes, java.time.Duration.ofNanos(left));
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new ImageFailure(ImageFailure.Reason.CANCELLED); }
            finally { if (locked) operation.unlock(); }
        }
        void confirmStopped(long deadline) throws Exception {
            beginClose();
            boolean locked = false;
            try {
                long left = deadline - System.nanoTime();
                if (left <= 0 || !(locked = operation.tryLock(left, java.util.concurrent.TimeUnit.NANOSECONDS))) throw new IllegalStateException("store cleanup UNCONFIRMED");
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("store cleanup UNCONFIRMED"); }
            finally { if (locked) operation.unlock(); }
        }
    }
}
