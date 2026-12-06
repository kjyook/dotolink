package com.pinpop.extractionjob.benchmark;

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
final class PaidPilotRuntimeObservations implements AutoCloseable {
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
    private String servedQuotaNonce;

    PaidPilotRuntimeObservations(Path directory, String campaign, String role, long generation) throws IOException {
        if (!Set.of("api", "worker").contains(role) || generation < 1) throw invalid();
        this.generation = generation;
        PaidPilotProofHandoff.privateDirectory(directory);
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
                if (role.equals("api")) serveQuota();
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
        return new PaidPilotFailureDiagnostics(path.getParent(), campaign, generation, delegate);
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
        result.put("observedAt", Instant.now().toEpochMilli());
        write(path, result, true);
    }
    private void serveQuota() throws Exception {
        Path request = path.getParent().resolve("quota-request.json");
        if (!Files.exists(request, LinkOption.NOFOLLOW_LINKS)) return;
        var input = JSON.readTree(PaidPilotRuntime.privateBytes(request, 2048));
        PaidPilotRuntimeSettings.exact(input, "version", "campaign", "nonce", "expiresAt");
        String nonce = input.path("nonce").asText();
        if (!nonce.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) throw invalid();
        if (nonce.equals(servedQuotaNonce)) return;
        long now = Instant.now().toEpochMilli(), expiry = input.path("expiresAt").asLong(0);
        if (input.path("version").asInt() != 1 || !input.path("campaign").asText().equals(campaign)
                || expiry <= now || expiry > now + 5000) throw invalid();
        var result = quota(dataSource);
        if (Instant.now().toEpochMilli() >= expiry) throw invalid();
        write(path.getParent().resolve("quota-response-" + nonce + ".json"), Map.of("version", 1,
                "campaign", campaign, "nonce", nonce, "quota", result, "observedAt", Instant.now().toEpochMilli()), false);
        servedQuotaNonce = nonce;
    }
    static void write(Path destination, Object result, boolean replace) throws Exception {
        PaidPilotProofHandoff.privateDirectory(destination.getParent());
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
    // No row creation/reset: a missing current UTC window has the unchanged
    // production defaults. A stored cap mismatch or unreadable DB is not zero.
    static Map<String, Long> quota(DataSource source) throws Exception {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement("""
            with observed as (select clock_timestamp() as instant)
            select floor(extract(epoch from o.instant) / 3600)::bigint as utc_hour,
              coalesce(b.apify_cap, 100), coalesce(b.gemini_cap, 100), coalesce(b.kakao_cap, 1000),
              coalesce(b.apify_used, 0), coalesce(b.gemini_used, 0), coalesce(b.kakao_used, 0)
            from observed o left join pinpop.paid_extraction_budget_windows b
              on b.window_started_at = date_trunc('hour', o.instant, 'UTC')
            """)) {
            statement.setQueryTimeout(2);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw invalid();
                long hour = rows.getLong(1);
                if (rows.getInt(2) != 100 || rows.getInt(3) != 100 || rows.getInt(4) != 1000) throw invalid();
                var result = new LinkedHashMap<String, Long>(); result.put("utcHour", hour);
                for (int i = 0; i < 3; i++) {
                    long cap = rows.getLong(2 + i), used = rows.getLong(5 + i);
                    if (used < 0 || used > cap) throw invalid();
                    result.put(List.of("apify", "gemini", "kakao").get(i), cap - used);
                }
                if (rows.next()) throw invalid(); return result;
            }
        }
    }
    @Override public void close() throws IOException {
        scheduler.shutdownNow();
        try { if (!scheduler.awaitTermination(3, TimeUnit.SECONDS)) throw invalid(); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw invalid(); }
        Files.deleteIfExists(path);
    }
    private static IOException invalid() { return new IOException("pilot resource observation unavailable"); }
}
