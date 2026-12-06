package com.pinpop.extraction.infrastructure.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorDiagnostic;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorParse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class PrivateApifyAcquisitionDiagnosticsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AcquisitionOutcome OUTCOME = new AcquisitionOutcome(AcquisitionStatus.FAILED,
            "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED", false, List.of());
    private static final ProviderErrorDiagnostic DETAIL = new ProviderErrorDiagnostic(ProviderErrorCode.NOT_FOUND, ProviderErrorParse.CLASSIFIED);
    @TempDir Path temp;
    @org.junit.jupiter.api.BeforeEach void canonicalTempDirectory() throws Exception { temp = temp.toRealPath(); }

    @Test void defaultOffAndNonExactFlagsPerformNoFilesystemOrThreadWork() throws Exception {
        for (String flag : List.of("false", "TRUE", "true ", "1", "")) {
            Path missing = temp.resolve("off-" + java.util.UUID.randomUUID());
            try (var writer = new PrivateApifyAcquisitionDiagnostics(flag, missing.toString(), PrivateApifyAcquisitionDiagnostics.RuntimeRole.API, Clock.systemUTC())) {
                assertThat(writer.enabled()).isFalse(); emit(writer);
                assertThat(Files.exists(missing)).isFalse();
            }
        }
        Path emptyExisting = temp.resolve("empty"); Files.createDirectory(emptyExisting, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        try (var writer = new PrivateApifyAcquisitionDiagnostics("false", emptyExisting.toString(), PrivateApifyAcquisitionDiagnostics.RuntimeRole.API, Clock.systemUTC())) {
            assertThat(writer.enabled()).isFalse();
            assertThat(files(emptyExisting)).isEmpty();
        }
        try (var writer = new PrivateApifyAcquisitionDiagnostics("false", "", PrivateApifyAcquisitionDiagnostics.RuntimeRole.API, Clock.systemUTC())) {
            assertThat(writer.enabled()).isFalse();
        }
    }

    @Test void verifiesPosixModesSingleWriterAndUnsafePathsWithoutLeakingFailureDetails() throws Exception {
        var errors = new CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure>();
        Path directory = temp.resolve("api");
        try (var first = writer("true", directory, Clock.systemUTC(), limits(), JSON::writeValueAsBytes, errors)) {
            assertThat(first.enabled()).isTrue(); emit(first);
            try (var second = writer("true", directory, Clock.systemUTC(), limits(), JSON::writeValueAsBytes, errors)) {
                assertThat(second.enabled()).isFalse();
            }
            first.close();
            assertThat(Files.getPosixFilePermissions(directory)).isEqualTo(PosixFilePermissions.fromString("rwx------"));
            for (Path path : files(directory)) assertThat(Files.getPosixFilePermissions(path)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        }
        Path symlink = temp.resolve("linked"); Files.createSymbolicLink(symlink, directory);
        Path repo = temp.resolve("repository"); Files.createDirectories(repo.resolve(".git"));
        for (Path path : List.of(symlink, symlink.resolve("child"), repo.resolve("child"), temp.resolve("public/child"),
                temp.resolve("static/child"), temp.resolve("absent/child"), Path.of("relative"), directory.resolve("../non-normal"))) {
            try (var writer = writer("true", path, Clock.systemUTC(), limits(), JSON::writeValueAsBytes, errors)) { assertThat(writer.enabled()).isFalse(); }
        }
        Path permissive = temp.resolve("permissive"); Files.createDirectory(permissive);
        Files.setPosixFilePermissions(permissive, PosixFilePermissions.fromString("rwxr-xr-x"));
        try (var writer = writer("true", permissive, Clock.systemUTC(), limits(), JSON::writeValueAsBytes, errors)) { assertThat(writer.enabled()).isFalse(); }
        assertThat(errors).containsOnly(PrivateApifyAcquisitionDiagnostics.Failure.MISCONFIGURED);
    }

    @Test void rotatesBeforeAppendAndDeletesOldestSealedFilesBeforeTotalWouldExceedCap() throws Exception {
        Path directory = temp.resolve("caps");
        var clock = new MutableClock();
        var errors = new CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure>();
        var limits = new PrivateApifyAcquisitionDiagnostics.Limits(16, 65536, 1100, 1700, Duration.ofHours(24), 20);
        try (var writer = writer("true", directory, clock, limits, JSON::writeValueAsBytes, errors)) {
            for (int i = 0; i < 6; i++) {
                clock.advance(Duration.ofSeconds(1)); emit(writer);
                await(() -> jsonl(directory).stream().anyMatch(p -> read(p).contains(clock.instant().toString())));
                assertThat(jsonl(directory)).allSatisfy(p -> assertThat(size(p)).isLessThanOrEqualTo(1100));
                assertThat(jsonl(directory).stream().mapToLong(PrivateApifyAcquisitionDiagnosticsTest::size).sum()).isLessThanOrEqualTo(1700);
            }
            writer.close();
            assertThat(jsonl(directory)).hasSizeGreaterThanOrEqualTo(1).hasSizeLessThanOrEqualTo(2);
            assertThat(String.join("", jsonl(directory).stream().map(PrivateApifyAcquisitionDiagnosticsTest::read).toList()))
                    .doesNotContain("2026-10-11T00:00:01Z").contains("2026-10-11T00:00:06Z");
        }
        assertThat(errors).isEmpty();
    }

    @Test void activeIdleRestartAndFlagOffSweepUseFilenameCreationEpochAndPreserveUnrelatedFiles() throws Exception {
        Path directory = temp.resolve("ttl"); var clock = new MutableClock();
        var errors = new CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure>();
        try (var writer = writer("true", directory, clock, limits(), JSON::writeValueAsBytes, errors)) {
            emit(writer); await(() -> jsonl(directory).size() == 1 && size(jsonl(directory).getFirst()) > 0);
            Files.writeString(directory.resolve("unrelated.jsonl"), "unrelated");
            clock.advance(Duration.ofHours(24)); await(() -> jsonl(directory).isEmpty());
            emit(writer); await(() -> jsonl(directory).size() == 1);
            clock.advance(Duration.ofDays(1)); emit(writer);
            await(() -> {
                var snapshot = jsonl(directory);
                return snapshot.size() == 1 && read(snapshot.getFirst()).contains(clock.instant().toString());
            });
        }
        clock.advance(Duration.ofDays(1));
        try (var off = writer("false", directory, clock, limits(), JSON::writeValueAsBytes, errors)) {
            assertThat(off.enabled()).isFalse(); assertThat(jsonl(directory)).isEmpty();
            assertThat(Files.readString(directory.resolve("unrelated.jsonl"))).isEqualTo("unrelated");
        }
        try (var restarted = writer("true", directory, clock, limits(), JSON::writeValueAsBytes, errors)) {
            emit(restarted); restarted.close(); assertThat(jsonl(directory)).hasSize(1);
        }
        clock.advance(Duration.ofDays(1));
        try (var restarted = writer("true", directory, clock, limits(), JSON::writeValueAsBytes, errors)) { assertThat(jsonl(directory)).isEmpty(); }
        assertThat(errors).isEmpty();
    }

    @Test void utcDayRolloverRotatesEvenWhenSizeAndTtlAllowAppend() throws Exception {
        Path directory = temp.resolve("day"); var clock = new MutableClock();
        clock.advance(Duration.ofHours(23));
        var errors = new CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure>();
        try (var writer = writer("true", directory, clock,
                new PrivateApifyAcquisitionDiagnostics.Limits(16, 65536, 4*1024*1024, 32*1024*1024, Duration.ofHours(24), 20), JSON::writeValueAsBytes, errors)) {
            emit(writer); await(() -> jsonl(directory).size() == 1 && size(jsonl(directory).getFirst()) > 0);
            clock.advance(Duration.ofHours(1)); emit(writer); writer.close();
            assertThat(jsonl(directory)).hasSize(2);
        }
        assertThat(errors).isEmpty();
    }

    @Test void corruptNonregularWrongModeOwnedFilesDisableWriterWhileUnrelatedDataIsUntouched() throws Exception {
        for (String mode : List.of("corrupt", "empty", "directory", "symlink", "permission")) {
            Path directory = temp.resolve(mode); Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Path owned = directory.resolve("apify-acquisition-" + Clock.systemUTC().millis() + "-" + java.util.UUID.randomUUID() + ".jsonl");
            Path unrelated = directory.resolve("unrelated"); Files.writeString(unrelated, "preserve");
            if (mode.equals("directory")) Files.createDirectory(owned);
            else if (mode.equals("symlink")) Files.createSymbolicLink(owned, unrelated);
            else {
                Files.writeString(owned, mode.equals("empty") ? "" : "{}\n");
                Files.setPosixFilePermissions(owned, PosixFilePermissions.fromString(mode.equals("permission") ? "rw-r--r--" : "rw-------"));
            }
            var errors = new CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure>();
            try (var writer = writer("true", directory, Clock.systemUTC(), limits(), JSON::writeValueAsBytes, errors)) { assertThat(writer.enabled()).isFalse(); }
            assertThat(errors).containsExactly(PrivateApifyAcquisitionDiagnostics.Failure.MISCONFIGURED);
            assertThat(Files.readString(unrelated)).isEqualTo("preserve");
        }
    }

    @Test void semanticCorruptionAndFlagOffOrphanLockFailClosedWithoutCreationOrDeletion() throws Exception {
        for (String mode : List.of("state-value", "array-count", "array-state", "ordinal", "missing-lock")) {
            Path directory = temp.resolve(mode); var clock = new MutableClock();
            var errors = new CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure>();
            try (var writer = writer("true", directory, clock, limits(), JSON::writeValueAsBytes, errors)) { emit(writer); writer.close(); }
            var file = jsonl(directory).getFirst();
            if (mode.equals("missing-lock")) {
                Files.delete(directory.resolve("apify-acquisition.lock")); clock.advance(Duration.ofHours(25));
            } else {
                var root = (tools.jackson.databind.node.ObjectNode) JSON.readTree(Files.readString(file));
                if (mode.equals("state-value")) ((tools.jackson.databind.node.ObjectNode)root.get("error")).put("state", "ABSENT");
                else {
                    var messages = (tools.jackson.databind.node.ObjectNode) root.get("requestErrorMessages");
                    if (mode.equals("array-count")) messages.put("state", "PRESERVED").put("originalCount", 0).put("omittedCount", 999);
                    else {
                        messages.put("state", mode.equals("array-state") ? "PARTIAL" : "PRESERVED").put("originalCount", 1);
                        messages.putArray("items").addObject().put("ordinal", mode.equals("ordinal") ? 9 : 0).put("state", "PRESERVED").put("value", "valid");
                    }
                }
                Files.writeString(file, JSON.writeValueAsString(root) + "\n");
            }
            var before = files(directory); String contents = Files.readString(file);
            try (var writer = writer(mode.equals("missing-lock") ? "false" : "true", directory, clock, limits(), JSON::writeValueAsBytes, errors)) {
                assertThat(writer.enabled()).isFalse();
            }
            assertThat(errors).containsExactly(PrivateApifyAcquisitionDiagnostics.Failure.MISCONFIGURED);
            assertThat(files(directory)).containsExactlyInAnyOrderElementsOf(before);
            assertThat(Files.readString(file)).isEqualTo(contents);
        }
    }

    @Test void queueSerializationRecordAndIoFaultsAreClosedAndLoggerFailureIsContained() throws Exception {
        var errors = new CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure>();
        try (var writer = writer("true", temp.resolve("serialize"), Clock.systemUTC(), limits(),
                n -> { throw new IllegalStateException("Q_FORBIDDEN_CREDENTIAL"); }, errors)) {
            emit(writer); assertThat(writer.enabled()).isTrue();
            assertThat(errors).containsExactly(PrivateApifyAcquisitionDiagnostics.Failure.SERIALIZATION_FAILED);
        }
        errors.clear();
        try (var writer = writer("true", temp.resolve("record"), Clock.systemUTC(), limits(), n -> new byte[65536], errors)) {
            emit(writer); assertThat(errors).containsExactly(PrivateApifyAcquisitionDiagnostics.Failure.RECORD_TOO_LARGE);
        }
        Path io = temp.resolve("io"); errors.clear();
        try (var writer = writer("true", io, Clock.systemUTC(), limits(), JSON::writeValueAsBytes, errors)) {
            Files.setPosixFilePermissions(io.resolve("apify-acquisition.lock"), PosixFilePermissions.fromString("rw-r--r--"));
            emit(writer); await(() -> !writer.enabled());
            assertThat(errors).allMatch(e -> e == PrivateApifyAcquisitionDiagnostics.Failure.WRITE_FAILED || e == PrivateApifyAcquisitionDiagnostics.Failure.CLEANUP_FAILED);
        }
        try (var writer = new PrivateApifyAcquisitionDiagnostics("true", "relative", PrivateApifyAcquisitionDiagnostics.RuntimeRole.API,
                Clock.systemUTC(), limits(), JSON::writeValueAsBytes, e -> { throw new IllegalStateException("Q_FORBIDDEN_PATH"); })) {
            assertThat(writer.enabled()).isFalse();
        }
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); errors.clear();
        try (var writer = new PrivateApifyAcquisitionDiagnostics("true", temp.resolve("queue").toString(), PrivateApifyAcquisitionDiagnostics.RuntimeRole.API,
                Clock.systemUTC(), new PrivateApifyAcquisitionDiagnostics.Limits(1,65536,4*1024*1024,32*1024*1024,Duration.ofHours(24),60_000),
                JSON::writeValueAsBytes, errors::add, () -> {
                    entered.countDown();
                    boolean done = false;
                    while (!done) { try { done = release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { } }
                })) {
            emit(writer); assertThat(entered.await(1,TimeUnit.SECONDS)).isTrue(); emit(writer); emit(writer);
            assertThat(errors).containsExactly(PrivateApifyAcquisitionDiagnostics.Failure.QUEUE_FULL);
            long start = System.nanoTime(); writer.close();
            assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofMillis(2300));
            assertThat(writer.enabled()).isFalse(); release.countDown();
        } finally { release.countDown(); }
    }

    private static PrivateApifyAcquisitionDiagnostics writer(String flag, Path path, Clock clock,
            PrivateApifyAcquisitionDiagnostics.Limits limits, PrivateApifyAcquisitionDiagnostics.Encoder encoder,
            CopyOnWriteArrayList<PrivateApifyAcquisitionDiagnostics.Failure> errors) {
        return new PrivateApifyAcquisitionDiagnostics(flag, path.toString(), PrivateApifyAcquisitionDiagnostics.RuntimeRole.API, clock, limits, encoder, errors::add);
    }
    private static PrivateApifyAcquisitionDiagnostics.Limits limits() {
        return new PrivateApifyAcquisitionDiagnostics.Limits(16,65536,4*1024*1024,32*1024*1024,Duration.ofHours(24),20);
    }
    private static void emit(PrivateApifyAcquisitionDiagnostics writer) {
        writer.capture(ApifyDiagnosticProjection.project(JSON.readTree("{\"error\":\"not_found\",\"errorDescription\":\"lookup failed\"}"), List.of()), OUTCOME, DETAIL);
    }
    private static List<Path> files(Path directory) { try (var files=Files.list(directory)) { return files.toList(); } catch (Exception e) { throw new AssertionError(e); } }
    private static List<Path> jsonl(Path directory) { return files(directory).stream().filter(p -> p.getFileName().toString().startsWith("apify-acquisition-") && p.toString().endsWith(".jsonl")).toList(); }
    private static long size(Path file) { try { return Files.size(file); } catch (Exception e) { return 0; } }
    private static String read(Path file) { try { return Files.readString(file); } catch (Exception e) { return ""; } }
    private static void await(BooleanSupplier condition) throws Exception { long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3); while (!condition.getAsBoolean() && System.nanoTime()<end) Thread.sleep(10); assertThat(condition.getAsBoolean()).isTrue(); }
    private static final class MutableClock extends Clock {
        private volatile Instant now=Instant.parse("2026-10-11T00:00:00Z");
        void advance(Duration by) { now=now.plus(by); }
        @Override public ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
