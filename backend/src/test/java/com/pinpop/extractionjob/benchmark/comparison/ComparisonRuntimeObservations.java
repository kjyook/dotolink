package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

import com.sun.management.OperatingSystemMXBean;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.IMetricsTracker;
import javax.sql.DataSource;
import tools.jackson.databind.ObjectMapper;

/** Private, content-free observations from the actual process and application pool. */
final class ComparisonRuntimeObservations implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path path;
    private final String role, campaign;
    private final long generation;
    private final LongAdder connectionNanos = new LongAdder();
    private final AtomicBoolean failed = new AtomicBoolean();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            task -> { Thread thread = new Thread(task, "pilot-resource-observation"); thread.setDaemon(true); return thread; });
    private HikariDataSource dataSource;
    private long nextObservationNanos;


    ComparisonRuntimeObservations(Path directory, String campaign, String role, long generation) throws IOException {
        if (!Set.of("api", "worker").contains(role) || generation < 1) throw invalid();
        this.generation = generation;
        ComparisonProofHandoff.privateDirectory(directory);
        this.path = directory.resolve("observation-" + role + ".json"); this.campaign = campaign; this.role = role;
    }
    synchronized void attach(HikariDataSource pool) {
        if (dataSource != null || pool.getMetricsTrackerFactory() != null || pool.getMetricRegistry() != null)
            throw new IllegalStateException("pilot pool observation binding differs");
        pool.setMetricsTrackerFactory((name, stats) -> new IMetricsTracker() {
            @Override public void recordConnectionAcquiredNanos(long nanos) { if (nanos < 0) failed.set(true); else connectionNanos.add(nanos); }
        });
        dataSource = pool;
    }
    void start() throws Exception {
        if (dataSource == null) throw invalid();
        publish();
        nextObservationNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                if (System.nanoTime() >= nextObservationNanos) {
                    publish(); nextObservationNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                }
            } catch (Exception unavailable) { failed.set(true); }
        }, 50, 50, TimeUnit.MILLISECONDS);
    }
    boolean failed() { return failed.get(); }
    com.pinpop.extractionjob.application.port.out.ExtractionJobObservation withFailureDiagnostics(
            com.pinpop.extractionjob.application.port.out.ExtractionJobObservation delegate) {
        if (!role.equals("worker")) throw new IllegalStateException("worker diagnostics role differs");
        return new ComparisonFailureDiagnostics(path.getParent(), campaign, generation, delegate);
    }
    private void publish() throws Exception {
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (!(os instanceof OperatingSystemMXBean process) || process.getProcessCpuTime() < 0) throw invalid();
        long gcMillis = 0;
        var collectors = ManagementFactory.getGarbageCollectorMXBeans();
        if (collectors.isEmpty()) throw invalid();
        for (var collector : collectors) {
            long millis = collector.getCollectionTime(); if (millis < 0) throw invalid(); gcMillis += millis;
        }
        long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        if (heap < 0) throw invalid();
        var result = new LinkedHashMap<String, Object>();
        result.put("version", 1); result.put("campaign", campaign); result.put("role", role);
        result.put("pid", ProcessHandle.current().pid());
        result.put("startedAt", ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli());
        result.put("metrics", Map.of("cpuMillis", process.getProcessCpuTime() / 1_000_000.0,
                "heapUsedBytes", heap, "gcPauseMillis", gcMillis, "dbPoolWaitMillis", connectionNanos.sum() / 1_000_000.0));
        var pool=dataSource.getHikariPoolMXBean();
        result.put("pool",pool==null?null:Map.of("active",pool.getActiveConnections(),"idle",pool.getIdleConnections(),"total",pool.getTotalConnections(),"pending",pool.getThreadsAwaitingConnection()));
        result.put("generation",generation);
        result.put("observedAt", Instant.now().toEpochMilli());
        write(path, result, true);
    }
    static void write(Path destination, Object result, boolean replace) throws Exception {
        ComparisonProofHandoff.privateDirectory(destination.getParent());
        byte[] bytes = JSON.writeValueAsBytes(result);
        Path temporary = Files.createTempFile(destination.getParent(), ".observation-", ".json",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(temporary, bytes, StandardOpenOption.TRUNCATE_EXISTING);
            try (var file = FileChannel.open(temporary, StandardOpenOption.WRITE)) { file.force(true); }
            if (replace) Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else Files.createLink(destination, temporary);
            try (var parent = FileChannel.open(destination.getParent(), StandardOpenOption.READ)) { parent.force(true); }
        } finally { Files.deleteIfExists(temporary); }
    }
    @Override public void close() throws IOException {
        scheduler.shutdownNow();
        try { if (!scheduler.awaitTermination(3, TimeUnit.SECONDS)) throw invalid(); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw invalid(); }
        Files.deleteIfExists(path);
    }
    private static IOException invalid() { return new IOException("pilot resource observation unavailable"); }
}
