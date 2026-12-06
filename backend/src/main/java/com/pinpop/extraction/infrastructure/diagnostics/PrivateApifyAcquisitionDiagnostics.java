package com.pinpop.extraction.infrastructure.diagnostics;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.infrastructure.observability.LoggingProviderObservationSink;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorDiagnostic;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Default-off, extraction-owned private JSONL. All filesystem work after startup is off-request. */
public final class PrivateApifyAcquisitionDiagnostics implements ApifyAcquisitionDiagnostics {
    public enum RuntimeRole { API, WORKER }
    enum Failure { MISCONFIGURED, QUEUE_FULL, RECORD_TOO_LARGE, SERIALIZATION_FAILED, WRITE_FAILED, CLEANUP_FAILED }
    record Limits(int queue, int record, long file, long total, Duration retention, long maintenanceMillis) {
        static Limits production() {
            return new Limits(16, 64 * 1024, 4L * 1024 * 1024, 32L * 1024 * 1024,
                    Duration.ofHours(24), 60_000);
        }
    }
    @FunctionalInterface interface Encoder { byte[] encode(ObjectNode node); }
    private static final String SCHEMA = "apify-acquisition-error-diagnostic.v1";
    private static final Pattern OWNED = Pattern.compile("apify-acquisition-([0-9]{1,19})-([0-9a-f-]{36})\\.jsonl");
    private static final Set<String> ROOT_FIELDS = Set.of("schemaVersion", "event", "diagnosticId", "recordedAt",
            "runtimeRole", "profileId", "acquisitionOutcome", "acquisitionReason", "providerErrorCode",
            "providerErrorParse", "redactionVersion", "error", "errorDescription", "requestErrorMessages");
    private static final ObjectMapper JSON = JsonMapper.builder(tools.jackson.core.json.JsonFactory.builder()
            .enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder()
                    .maxNestingDepth(8).maxStringLength(64 * 1024).maxDocumentLength(64 * 1024).build()).build()).build();

    private final Clock clock;
    private final RuntimeRole role;
    private final Limits limits;
    private final Encoder encoder;
    private final Consumer<Failure> failures;
    private final ArrayBlockingQueue<byte[]> queue;
    private final boolean captureRequested;
    private volatile boolean healthy;
    private volatile boolean closing;
    private volatile long closeDeadline;
    private final Runnable beforeAppend;
    private Path directory;
    private FileChannel lockChannel;
    private FileLock lock;
    private FileChannel activeChannel;
    private Path activePath;
    private long activeCreated;
    private Thread worker;

    public PrivateApifyAcquisitionDiagnostics(String enabled, String directory, RuntimeRole role, Clock clock) {
        this(enabled, directory, role, clock, Limits.production(), JSON::writeValueAsBytes,
                failure -> LoggerFactory.getLogger(PrivateApifyAcquisitionDiagnostics.class)
                        .warn("apify private diagnostics failure={}", failure));
    }

    PrivateApifyAcquisitionDiagnostics(String enabled, String configuredDirectory, RuntimeRole role, Clock clock,
            Limits limits, Encoder encoder, Consumer<Failure> failures) {
        this(enabled, configuredDirectory, role, clock, limits, encoder, failures, () -> { });
    }

    PrivateApifyAcquisitionDiagnostics(String enabled, String configuredDirectory, RuntimeRole role, Clock clock,
            Limits limits, Encoder encoder, Consumer<Failure> failures, Runnable beforeAppend) {
        this.beforeAppend = beforeAppend;
        this.clock = clock; this.role = role; this.limits = limits; this.encoder = encoder; this.failures = failures;
        this.captureRequested = "true".equals(enabled);
        this.queue = new ArrayBlockingQueue<>(limits.queue());
        if (!captureRequested && (configuredDirectory == null || configuredDirectory.isBlank())) return;
        try {
            directory = safeDirectory(configuredDirectory, captureRequested);
            if (directory == null) return; // off and missing: no creation, no thread
            Path lockPath = directory.resolve("apify-acquisition.lock");
            if (!captureRequested && !Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS)) {
                try (var entries = Files.newDirectoryStream(directory)) {
                    for (Path entry : entries) {
                        if (OWNED.matcher(entry.getFileName().toString()).matches())
                            throw new IOException("private writer lock required");
                    }
                }
                return; // empty existing directory: no creation or maintenance needed
            }
            if (Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS)) requireFile(lockPath);
            lockChannel = FileChannel.open(lockPath, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            requireFile(lockPath);
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("private writer unavailable");
            sweep(true, 0);
            healthy = true;
            worker = Thread.ofPlatform().daemon().name("pinpop-apify-private-diagnostics").unstarted(this::run);
            worker.start();
        } catch (IOException | RuntimeException ignored) {
            fault(Failure.MISCONFIGURED);
            release();
        }
    }

    @Override public boolean enabled() { return captureRequested && healthy && !closing; }

    @Override public void capture(ApifyDiagnosticProjection.Projection projection, AcquisitionOutcome outcome,
            ProviderErrorDiagnostic diagnostic) {
        if (!enabled() || projection == null) return;
        try {
            byte[] record = encoder.encode(record(projection, outcome, diagnostic));
            if (record == null) { report(Failure.SERIALIZATION_FAILED); return; }
            if (record.length + 1 > limits.record()) { report(Failure.RECORD_TOO_LARGE); return; }
            // Only the immutable encoded sanitized event enters the bounded queue.
            byte[] line = java.util.Arrays.copyOf(record, record.length + 1);
            line[line.length - 1] = '\n';
            if (!queue.offer(line)) report(Failure.QUEUE_FULL);
        } catch (RuntimeException ignored) { report(Failure.SERIALIZATION_FAILED); }
    }

    private ObjectNode record(ApifyDiagnosticProjection.Projection projection, AcquisitionOutcome outcome,
            ProviderErrorDiagnostic diagnostic) {
        ObjectNode root = JSON.createObjectNode();
        root.put("schemaVersion", SCHEMA).put("event", "DATASET_ERROR")
                .put("diagnosticId", UUID.randomUUID().toString()).put("recordedAt", clock.instant().toString())
                .put("runtimeRole", role.name()).put("profileId", "apify-instagram-caption-public-derived-cache-v1")
                .put("acquisitionOutcome", switch (outcome.status()) {
                    case SUCCEEDED -> "SUCCEEDED"; case TIMED_OUT -> "TIMED_OUT";
                    case RATE_LIMITED -> "RATE_LIMITED"; case BUSY -> "REJECTED"; default -> "FAILED";
                }).put("acquisitionReason", LoggingProviderObservationSink.safeReasonCode(outcome.reasonCode()))
                .put("providerErrorCode", diagnostic.code().toString()).put("providerErrorParse", diagnostic.parse().name())
                .put("redactionVersion", "apify-error-redaction.v1");
        root.set("error", field(projection.error)); root.set("errorDescription", field(projection.description));
        var source = projection.messages;
        ObjectNode messages = JSON.createObjectNode().put("state", source.state().name());
        if (source.originalCount() == null) messages.putNull("originalCount");
        else messages.put("originalCount", source.originalCount());
        messages.put("omittedCount", source.omittedCount());
        var items = messages.putArray("items");
        for (var item : source.items()) {
            ObjectNode projected = field(item.field());
            ObjectNode entry = JSON.createObjectNode().put("ordinal", item.ordinal());
            entry.put("state", projected.get("state").stringValue());
            entry.set("value", projected.get("value")); items.add(entry);
        }
        root.set("requestErrorMessages", messages);
        return root;
    }

    private static ObjectNode field(ApifyDiagnosticProjection.Field field) {
        ObjectNode node = JSON.createObjectNode().put("state", field.state().name());
        if (field.value() == null) node.putNull("value"); else node.put("value", field.value());
        return node;
    }

    private void run() {
        long nextMaintenance = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.maintenanceMillis());
        try {
            while (healthy && (!closing || (System.nanoTime() < closeDeadline && !queue.isEmpty()))) {
                byte[] line;
                try { line = queue.poll(closing ? 0 : Math.max(1, limits.maintenanceMillis()), TimeUnit.MILLISECONDS); }
                catch (InterruptedException ignored) { continue; }
                if (line != null && line.length > 0) {
                    try { beforeAppend.run(); append(line); }
                    catch (IOException | RuntimeException ignored) { fault(Failure.WRITE_FAILED); }
                }
                if (System.nanoTime() >= nextMaintenance) {
                    try { sweep(true, 0); }
                    catch (IOException | RuntimeException ignored) { fault(Failure.CLEANUP_FAILED); }
                    nextMaintenance = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.maintenanceMillis());
                }
            }
        } finally { queue.clear(); release(); }
    }

    private void append(byte[] line) throws IOException {
        sweep(false, 0);
        long now = clock.millis();
        if (activeChannel != null && (activeChannel.size() + line.length > limits.file()
                || !date(activeCreated).equals(date(now)))) seal();
        if (line.length > limits.file() || sweep(false, line.length) + line.length > limits.total()) {
            report(Failure.RECORD_TOO_LARGE); return;
        }
        if (activeChannel == null) {
            activeCreated = now;
            activePath = directory.resolve("apify-acquisition-" + now + "-" + UUID.randomUUID() + ".jsonl");
            activeChannel = FileChannel.open(activePath, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        requireFile(activePath);
        ByteBuffer bytes = ByteBuffer.wrap(line);
        while (bytes.hasRemaining()) activeChannel.write(bytes);
    }

    private record Owned(Path path, long created, long size) { }

    /** Validates only exact owned files; unrelated entries are never read, modified or removed. */
    private long sweep(boolean validateContents, long prospective) throws IOException {
        requireDirectory(directory);
        requireFile(directory.resolve("apify-acquisition.lock"));
        List<Owned> owned = new ArrayList<>();
        long total = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path path : entries) {
                Matcher match = OWNED.matcher(path.getFileName().toString());
                if (!match.matches()) continue;
                long created;
                try {
                    created = Long.parseLong(match.group(1));
                    if (!UUID.fromString(match.group(2)).toString().equals(match.group(2)) || created > clock.millis())
                        throw new IllegalArgumentException();
                } catch (IllegalArgumentException ignored) { throw new IOException("invalid private file"); }
                requireFile(path);
                long size = Files.size(path);
                if (size > limits.file()) throw new IOException("invalid private file");
                if (validateContents) validateContents(path);
                if (clock.millis() - created >= limits.retention().toMillis()) {
                    if (path.equals(activePath)) seal();
                    Files.delete(path);
                } else { owned.add(new Owned(path, created, size)); total += size; }
            }
        }
        owned.sort(Comparator.comparingLong(Owned::created).thenComparing(o -> o.path().getFileName().toString()));
        for (Owned file : owned) {
            if (total + prospective <= limits.total()) break;
            if (file.path().equals(activePath)) continue;
            Files.delete(file.path()); total -= file.size();
        }
        return total;
    }

    private void validateContents(Path path) throws IOException {
        try (var channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                var input = java.nio.channels.Channels.newInputStream(channel)) {
            if (channel.size() == 0) throw new IOException("invalid private record");
            var line = new java.io.ByteArrayOutputStream();
            byte[] block = new byte[8192]; int count;
            while ((count = input.read(block)) != -1) {
                for (int i = 0; i < count; i++) {
                    if (block[i] == '\n') {
                        validateRecord(line.toByteArray()); line.reset();
                    } else {
                        if (line.size() >= limits.record() - 1) throw new IOException("invalid private record");
                        line.write(block[i]);
                    }
                }
            }
            if (line.size() != 0) throw new IOException("invalid private record");
        }
    }

    private static void validateRecord(byte[] line) throws IOException {
        try (var parser = JSON.createParser(line)) {
            JsonNode node = JSON.readTree(parser);
            if (parser.nextToken() != null || !names(node, ROOT_FIELDS)
                    || !SCHEMA.equals(node.path("schemaVersion").asString())
                    || !"DATASET_ERROR".equals(node.path("event").asString())
                    || !"apify-error-redaction.v1".equals(node.path("redactionVersion").asString())
                    || !"apify-instagram-caption-public-derived-cache-v1".equals(node.path("profileId").asString()))
                throw new IOException("invalid private record");
            UUID.fromString(node.path("diagnosticId").stringValue());
            Instant.parse(node.path("recordedAt").stringValue());
            RuntimeRole.valueOf(node.path("runtimeRole").stringValue());
            if (!Set.of("SUCCEEDED", "TIMED_OUT", "RATE_LIMITED", "REJECTED", "FAILED").contains(node.path("acquisitionOutcome").stringValue())
                    || !LoggingProviderObservationSink.safeReasonCode(node.path("acquisitionReason").stringValue()).equals(node.path("acquisitionReason").stringValue()))
                throw new IOException("invalid private record");
            var code = node.path("providerErrorCode").stringValue();
            var classified = switch (code) {
                case "NONE" -> com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode.NONE;
                case "UNKNOWN" -> com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode.UNKNOWN;
                case "restricted_page" -> com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode.RESTRICTED_PAGE;
                case "not_found" -> com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorCode.NOT_FOUND;
                default -> throw new IOException("invalid private record");
            };
            new ProviderErrorDiagnostic(classified, com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorParse.valueOf(node.path("providerErrorParse").stringValue()));
            validateField(node.get("error"), 64); validateField(node.get("errorDescription"), 4096);
            var messages = node.get("requestErrorMessages");
            if (!names(messages, Set.of("state", "originalCount", "omittedCount", "items"))
                    || !messages.path("items").isArray() || messages.path("items").size() > 8
                    || !messages.path("omittedCount").isInt() || messages.path("omittedCount").intValue() < 0
                    || !(messages.path("originalCount").isNull() || (messages.path("originalCount").isInt() && messages.path("originalCount").intValue() >= 0)))
                throw new IOException("invalid private record");
            var state = ApifyDiagnosticProjection.State.valueOf(messages.path("state").stringValue());
            var items = messages.path("items");
            var count = messages.path("originalCount");
            int omitted = messages.path("omittedCount").intValue();
            if (Set.of(ApifyDiagnosticProjection.State.ABSENT, ApifyDiagnosticProjection.State.NULL,
                    ApifyDiagnosticProjection.State.INVALID_TYPE).contains(state)) {
                if (!count.isNull() || omitted != 0 || !items.isEmpty()) throw new IOException("invalid private record");
            } else if (state == ApifyDiagnosticProjection.State.EMPTY) {
                if (!count.isInt() || count.intValue() != 0 || omitted != 0 || !items.isEmpty()) throw new IOException("invalid private record");
            } else {
                if (!count.isInt() || count.intValue() < 1 || items.size() != Math.min(8, count.intValue()))
                    throw new IOException("invalid private record");
                int expectedOmitted = Math.max(0, count.intValue() - 8);
                boolean redacted = false;
                for (int i = 0; i < items.size(); i++) {
                    var item = items.get(i);
                    if (!names(item, Set.of("ordinal", "state", "value")) || !item.path("ordinal").isInt() || item.path("ordinal").intValue() != i)
                        throw new IOException("invalid private record");
                    var itemState = validateValue(item, 2048);
                    if (Set.of(ApifyDiagnosticProjection.State.ABSENT, ApifyDiagnosticProjection.State.NULL,
                            ApifyDiagnosticProjection.State.UNSAFE_CODE).contains(itemState)) throw new IOException("invalid private record");
                    if (item.path("value").isNull()) expectedOmitted++;
                    redacted |= itemState == ApifyDiagnosticProjection.State.REDACTED;
                }
                var expected = expectedOmitted > 0 ? ApifyDiagnosticProjection.State.PARTIAL
                        : redacted ? ApifyDiagnosticProjection.State.REDACTED : ApifyDiagnosticProjection.State.PRESERVED;
                if (omitted != expectedOmitted || state != expected) throw new IOException("invalid private record");
            }
        } catch (RuntimeException ignored) { throw new IOException("invalid private record"); }
    }

    private static void validateField(JsonNode node, int limit) throws IOException {
        if (!names(node, Set.of("state", "value"))) throw new IOException("invalid private record");
        var state = validateValue(node, limit);
        if ((limit != 64 && state == ApifyDiagnosticProjection.State.UNSAFE_CODE)
                || (limit == 64 && state == ApifyDiagnosticProjection.State.REDACTED)) throw new IOException("invalid private record");
        if (limit == 64 && state == ApifyDiagnosticProjection.State.PRESERVED
                && !node.path("value").stringValue().matches("[A-Za-z][A-Za-z0-9_-]{0,63}"))
            throw new IOException("invalid private record");
    }
    private static ApifyDiagnosticProjection.State validateValue(JsonNode node, int limit) throws IOException {
        var state = ApifyDiagnosticProjection.State.valueOf(node.path("state").stringValue());
        JsonNode value = node.get("value");
        if (value == null || !(value.isNull() || (value.isString()
                && ApifyDiagnosticProjection.scalarBytes(value.stringValue()) >= 0
                && ApifyDiagnosticProjection.scalarBytes(value.stringValue()) <= limit))) throw new IOException("invalid private record");
        boolean valid = switch (state) {
            case EMPTY -> value.isString() && value.stringValue().isEmpty();
            case PRESERVED, REDACTED -> value.isString() && !value.stringValue().isEmpty();
            case PARTIAL -> false;
            default -> value.isNull();
        };
        if (!valid) throw new IOException("invalid private record");
        return state;
    }
    private static boolean names(JsonNode node, Set<String> names) {
        return node != null && node.isObject() && node.size() == names.size()
                && names.containsAll(node.propertyNames());
    }

    private static Path safeDirectory(String value, boolean create) throws IOException {
        if (value == null || value.isBlank()) throw new IOException("private directory required");
        Path path = Path.of(value);
        if (!path.isAbsolute() || !path.equals(path.normalize()) || !value.equals(path.toString()))
            throw new IOException("unsafe private directory");
        for (Path current = path; current != null; current = current.getParent()) {
            if (Files.isSymbolicLink(current) || Files.exists(current.resolve(".git"), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("unsafe private directory");
            String part = current.getFileName() == null ? "" : current.getFileName().toString();
            if (Set.of("public", "static", "www", "html").contains(part.toLowerCase(java.util.Locale.ROOT)))
                throw new IOException("unsafe private directory");
        }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!create) return null;
            if (!Files.isDirectory(path.getParent(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("parent required");
            Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        requireDirectory(path);
        return path;
    }
    private static void requireDirectory(Path path) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException("unsafe private directory");
        for (Path current = path.getParent(); current != null; current = current.getParent())
            if (Files.isSymbolicLink(current)) throw new IOException("unsafe private directory");
    }
    private static void requireFile(Path path) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rw-------")))
            throw new IOException("unsafe private file");
    }
    private static LocalDate date(long millis) { return Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC).toLocalDate(); }

    private void seal() throws IOException {
        if (activeChannel != null) activeChannel.close();
        activeChannel = null; activePath = null;
    }
    private void report(Failure failure) { try { failures.accept(failure); } catch (RuntimeException ignored) { } }
    private void fault(Failure failure) { healthy = false; queue.clear(); report(failure); }
    private void release() {
        try { seal(); } catch (IOException | RuntimeException ignored) { report(Failure.WRITE_FAILED); }
        try { if (lock != null) lock.release(); } catch (IOException | RuntimeException ignored) { report(Failure.WRITE_FAILED); }
        try { if (lockChannel != null) lockChannel.close(); } catch (IOException | RuntimeException ignored) { report(Failure.WRITE_FAILED); }
    }
    /** Never holds a filesystem monitor on the caller; a stalled writer cannot delay shutdown over 2s. */
    @Override public void close() {
        if (!closing) closeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        closing = true;
        if (worker == null) return;
        queue.offer(new byte[0]); // Wake a parked poll without interrupting an in-flight file write.
        try { worker.join(2_000); }
        catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
}
