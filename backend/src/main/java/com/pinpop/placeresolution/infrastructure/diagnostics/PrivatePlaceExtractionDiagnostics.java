package com.pinpop.placeresolution.infrastructure.diagnostics;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Instance-private bounded JSONL writer. Failure and overload only drop diagnostics. */
public final class PrivatePlaceExtractionDiagnostics implements PlaceExtractionDiagnostics {
	static final int RECORD_CAP = 256 * 1024;
	static final long FILE_CAP = 16L * 1024 * 1024;
	static final long DISK_CAP = 256L * 1024 * 1024;
	static final Duration RETENTION = Duration.ofDays(7);
	record Limits(int recordCap, long fileCap, long diskCap, Duration retention, int queueCapacity) {
		Limits {
			if (recordCap < 1 || fileCap < 1 || diskCap < 1 || retention.isNegative()
					|| retention.isZero() || queueCapacity < 1) throw new IllegalArgumentException("invalid diagnostic limits");
		}
		static Limits production() { return new Limits(RECORD_CAP, FILE_CAP, DISK_CAP, RETENTION, 32); }
	}
	private final boolean enabled;
    private final boolean contentLogsEnabled;
	private final Path directory;
	private final String role;
	private final Clock clock;
	private final Limits limits;
	private final ArrayBlockingQueue<byte[]> queue;
	private final ScheduledExecutorService executor;
	private final AtomicBoolean healthy = new AtomicBoolean();
	private FileChannel lockChannel;
	private FileLock lock;
	private FileChannel active;
	private Path activePath;
	private Instant activeSince;
	private long activeBytes;
	private boolean closed;

	public PrivatePlaceExtractionDiagnostics(boolean enabled, String directory, String role, Clock clock) {
		this(enabled, directory, role, clock, false);
	}
    public PrivatePlaceExtractionDiagnostics(boolean enabled, String directory, String role, Clock clock, boolean contentLogsEnabled) {
        this(enabled, directory, role, clock, Limits.production(), true, contentLogsEnabled);
    }

	PrivatePlaceExtractionDiagnostics(boolean enabled, String directory, String role, Clock clock,
			Limits limits, boolean schedule) {
        this(enabled, directory, role, clock, limits, schedule, false);
    }
    PrivatePlaceExtractionDiagnostics(boolean enabled, String directory, String role, Clock clock,
            Limits limits, boolean schedule, boolean contentLogsEnabled) {
        this.contentLogsEnabled = contentLogsEnabled;
		this.enabled = enabled;
		this.role = "WORKER".equals(role) ? "WORKER" : "API";
		this.clock = clock;
		this.limits = limits;
		this.queue = new ArrayBlockingQueue<>(limits.queueCapacity());
		this.directory = directory == null || directory.isBlank() ? null : Path.of(directory);
		this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
			Thread thread = new Thread(runnable, "place-extraction-diagnostics");
			thread.setDaemon(true);
			return thread;
		});
		try {
			if (this.directory == null) {
				if (enabled) fault(Failure.MISCONFIGURED);
				return;
			}
			validatePath();
			if (!Files.exists(this.directory, LinkOption.NOFOLLOW_LINKS)) {
				if (!enabled) return;
				Files.createDirectory(this.directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
			}
			if (!Files.isDirectory(this.directory, LinkOption.NOFOLLOW_LINKS)
					|| !Files.getPosixFilePermissions(this.directory, LinkOption.NOFOLLOW_LINKS)
							.equals(PosixFilePermissions.fromString("rwx------"))) throw new IOException();
			Path lockPath = this.directory.resolve(".writer.lock");
			this.lockChannel = FileChannel.open(lockPath, java.util.Set.of(StandardOpenOption.CREATE,
					StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
					PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
			this.lock = this.lockChannel.tryLock();
			if (this.lock == null) throw new IOException();
			sweep();
			this.healthy.set(true);
			if (schedule) {
				this.executor.scheduleWithFixedDelay(this::maintenance, 60, 60, TimeUnit.SECONDS);
				if (enabled) this.executor.scheduleWithFixedDelay(this::drain, 0, 50, TimeUnit.MILLISECONDS);
			}
		}
		catch (IOException | RuntimeException ignored) {
			fault(Failure.MISCONFIGURED);
		}
	}

	private void validatePath() throws IOException {
		if (!this.directory.isAbsolute() || !this.directory.normalize().equals(this.directory)) throw new IOException();
		for (Path path = this.directory; path != null; path = path.getParent()) {
			if (Files.isSymbolicLink(path) || Files.exists(path.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
					|| path.equals(Path.of("/var/www")) || path.equals(Path.of("/usr/share/nginx/html"))) throw new IOException();
		}
	}

	@Override
	public Capture open(SourceContextSnapshot.Extraction extraction, byte[] contractDigest) {
        if (extraction == null || !List.of("gemini-place-collection-context-v2", "gemini-place-collection-context-v3")
                .contains(extraction.profileVersion())) return Capture.NONE;
        boolean content = this.contentLogsEnabled && "gemini-place-collection-context-v3".equals(extraction.profileVersion());
        if (!content && (!this.enabled || !this.healthy.get())) return Capture.NONE;
		return new RunCapture(extraction, HexFormat.of().formatHex(contractDigest));
	}

    @Override
    public void namedSearchAttempts(int attempts, int observed) {
        if (attempts < 0 || attempts > 2 || observed < 0 || observed > 10) return;
        try {
            LoggerFactory.getLogger(PrivatePlaceExtractionDiagnostics.class).info(
                    "naver_source_named_lookup searchAttempts={} totalObserved={}", attempts, observed);
        } catch (RuntimeException ignored) { /* Diagnostics must not alter lookup outcomes. */ }
    }

	private final class RunCapture implements Capture {
		private final String id = UUID.randomUUID().toString();
        private final SanitizedSourceContentLog contentLog;
		private final SourceContextSnapshot.Extraction extraction;
		private final String digest;
		private DiagnosticProjection.Projection model;
		private int observedResponseCount;
		private SchemaVerdict verdict = SchemaVerdict.NOT_EVALUATED;
		private boolean modelCompleted;
		private boolean mappingCompleted;
		private boolean cacheCompleted;
		RunCapture(SourceContextSnapshot.Extraction extraction, String digest) {
			this.extraction = extraction;
			this.digest = digest;
            this.contentLog = contentLogsEnabled && "gemini-place-collection-context-v3".equals(extraction.profileVersion())
                    ? new SanitizedSourceContentLog(this.id) : null;
		}
		@Override public boolean enabled() { return true; }
		@Override public String diagnosticId() { return this.id; }
        @Override public synchronized void namedLookupPass(NamedLookupPass pass) {
            try {
                ObjectNode payload = DiagnosticProjection.JSON.createObjectNode();
                payload.put("entryOrdinal", pass.entryOrdinal());
                payload.put("passOrdinal", pass.passOrdinal());
                payload.put("queryBasis", pass.queryBasis().name());
                payload.put("policyVersion", NamedLookupPass.POLICY_VERSION);
                payload.put("branchPolicy", pass.branchPolicy());
                payload.put("observed", pass.observed());
                payload.put("retained", pass.retained());
                ObjectNode counts = payload.putObject("rejectionCounts");
                for (NamedRejectionReason reason : NamedRejectionReason.values())
                    counts.put(reason.name(), pass.rejectionCounts().getOrDefault(reason, 0));
                emit("NAMED_LOOKUP_PASS", "DELIVERED", "NOT_APPLICABLE", payload,
                        new DiagnosticProjection.Projection(payload, 0, 0, null));
            } catch (RuntimeException ignored) { /* Observations cannot change source outcomes. */ }
        }
		@Override public synchronized void sourceCaption(String caption) {
            if (this.contentLog != null) this.contentLog.caption(caption);
        }
        @Override public synchronized void observe(String json, SchemaVerdict verdict) {
            if (this.modelCompleted) return;
            if (this.contentLog != null) this.contentLog.model(json);
            if (!PrivatePlaceExtractionDiagnostics.this.enabled || !healthy.get()) return;
			this.observedResponseCount++;
			this.model = DiagnosticProjection.parse(json, this.extraction.profileVersion());
			this.verdict = verdict;
		}
		@Override public synchronized void modelCompleted(String outcome) {
			if (this.modelCompleted) return;
			this.modelCompleted = true;
			var projection = this.model == null ? DiagnosticProjection.parse(null) : this.model;
			ObjectNode payload = DiagnosticProjection.JSON.createObjectNode();
			payload.put("schemaVerdict", this.verdict.name());
			// HTTP errors/timeouts may not provide model text. Callback order is not attempt order.
			payload.put("modelResponseSelection", "LAST_OBSERVED");
			payload.put("observedResponseCount", this.observedResponseCount);
			payload.set("modelJson", projection.value());
			payload.put("omissionReason", projection.omission() == null ? null : projection.omission().name());
			emit("MODEL_OUTPUT", outcome, "MISS", payload, projection);
			this.model = null;
		}
		@Override public synchronized void mapping(String outcome, SourceContextSnapshot snapshot,
				List<Decision> decisions, Omission omission) {
			if (this.mappingCompleted) return;
			this.mappingCompleted = true;
			var projection = snapshot == null ? new DiagnosticProjection.Projection(null, 0, 0, omission)
					: DiagnosticProjection.project(DiagnosticProjection.JSON.valueToTree(snapshot));
			ObjectNode payload = DiagnosticProjection.JSON.createObjectNode();
			payload.set("acceptedJson", projection.value());
			payload.set("decisions", DiagnosticProjection.JSON.valueToTree(decisions.size() <= 512 ? decisions : List.of()));
			payload.put("omissionReason", omission != null ? omission.name()
					: decisions.size() > 512 ? Omission.SIZE_LIMIT.name()
					: projection.omission() == null ? null : projection.omission().name());
			emit("MAPPING_RESULT", outcome, "MISS", payload, projection);
		}
		@Override public synchronized void cache(SourceContextCacheResult result) {
			if (result instanceof SourceContextCacheResult.NotFound || this.cacheCompleted) return;
			this.cacheCompleted = true;
            if (this.contentLog != null && result instanceof SourceContextCacheResult.Found found
                    && found.origin() == SourceContextCacheResult.Origin.HIT) this.contentLog.cacheHit();
			SourceContextSnapshot snapshot = result instanceof SourceContextCacheResult.Found found ? found.record().snapshot() : null;
			var projection = snapshot == null ? new DiagnosticProjection.Projection(null, 0, 0, null)
					: DiagnosticProjection.project(DiagnosticProjection.JSON.valueToTree(snapshot));
			ObjectNode payload = DiagnosticProjection.JSON.createObjectNode();
			payload.set("acceptedJson", projection.value());
			payload.put("reason", result instanceof SourceContextCacheResult.Failed failed ? failed.reason().name() : null);
			emit("CACHE_RESULT", snapshot == null ? "FAILED" : "AVAILABLE",
					result instanceof SourceContextCacheResult.Found found ? found.origin().name() : "FAILED", payload, projection);
		}
		private void emit(String event, String status, String cacheStatus, JsonNode payload, DiagnosticProjection.Projection projection) {
			try {
				if (!PrivatePlaceExtractionDiagnostics.this.enabled || !healthy.get() || !status.matches("[A-Z_]{1,64}")) return;
				ObjectNode record = DiagnosticProjection.JSON.createObjectNode();
				record.put("schemaVersion", "place-extraction-diagnostic.v1");
				record.put("event", event);
				record.put("diagnosticId", this.id);
				record.put("recordedAt", clock.instant().toString());
				record.put("runtimeRole", role);
				record.put("profileId", this.extraction.profileVersion());
				record.put("modelId", this.extraction.modelId());
				record.put("contractDigest", this.digest);
				record.put("cacheStatus", cacheStatus);
				record.put("status", status);
				record.set("payload", payload);
				record.put("payloadState", projection.state());
				record.put("redactionVersion", "place-extraction-redaction.v1");
				record.put("redactedFieldCount", projection.redacted());
				record.put("omittedFieldCount", projection.omitted());
				byte[] bytes = DiagnosticProjection.JSON.writeValueAsBytes(record);
				if (bytes.length > limits.recordCap()) { observeFailure(Failure.RECORD_TOO_LARGE); return; }
				if (!queue.offer(bytes)) observeFailure(Failure.QUEUE_FULL);
			}
			catch (RuntimeException ignored) { observeFailure(Failure.SERIALIZATION_FAILED); }
		}
	}

	private synchronized void drain() {
		if (!this.healthy.get() || this.closed) { this.queue.clear(); return; }
		try {
			byte[] record;
			while ((record = this.queue.poll()) != null) write(record);
		}
		catch (IOException | RuntimeException ignored) { fault(Failure.WRITE_FAILED); }
	}

	private void write(byte[] bytes) throws IOException {
		Instant now = this.clock.instant();
		if (this.active != null && (this.activeBytes + bytes.length + 1 > this.limits.fileCap()
				|| !this.activeSince.atOffset(ZoneOffset.UTC).toLocalDate().equals(now.atOffset(ZoneOffset.UTC).toLocalDate()))) closeActive();
		sweep();
		List<Path> files = files();
		long size = 0;
		for (Path path : files) size += Files.size(path);
		for (Path path : files) {
			if (size + bytes.length + 1 <= this.limits.diskCap()) break;
			long length = Files.size(path);
			if (path.equals(this.activePath)) closeActive();
			Files.delete(path);
			size -= length;
		}
		if (size + bytes.length + 1 > this.limits.diskCap()) throw new IOException();
		if (this.active == null) {
			this.activeSince = now;
			this.activePath = this.directory.resolve("place-extraction-" + now.toEpochMilli() + "-" + UUID.randomUUID() + ".jsonl");
			this.active = FileChannel.open(this.activePath,
					java.util.Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
					PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
			this.activeBytes = 0;
		}
		if (!Files.isRegularFile(this.activePath, LinkOption.NOFOLLOW_LINKS)
				|| !Files.getPosixFilePermissions(this.activePath, LinkOption.NOFOLLOW_LINKS)
						.equals(PosixFilePermissions.fromString("rw-------"))) throw new IOException();
		ByteBuffer buffer = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte) '\n');
		buffer.flip();
		while (buffer.hasRemaining()) this.active.write(buffer);
		this.activeBytes += bytes.length + 1;
	}

	private List<Path> files() throws IOException {
		List<Path> paths = new ArrayList<>();
		try (var stream = Files.newDirectoryStream(this.directory, "place-extraction-*.jsonl")) {
			for (Path path : stream) {
				if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
						|| !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
								.equals(PosixFilePermissions.fromString("rw-------"))) throw new IOException();
				firstEvent(path);
				paths.add(path);
			}
		}
		paths.sort(Comparator.comparing(PrivatePlaceExtractionDiagnostics::firstEvent));
		return paths;
	}

	private static Instant firstEvent(Path path) {
		String name = path.getFileName().toString();
		if (!name.matches("place-extraction-[0-9]{1,17}-[0-9a-f-]{36}\\.jsonl")) throw new IllegalArgumentException();
		return Instant.ofEpochMilli(Long.parseLong(name.substring(17, name.indexOf('-', 17))));
	}

	private void sweep() throws IOException {
		long total = 0;
		List<Path> files = files();
		for (Path file : files) total += Files.size(file);
		Instant cutoff = this.clock.instant().minus(this.limits.retention());
		for (Path path : files) {
			if (firstEvent(path).isAfter(cutoff) && total <= this.limits.diskCap()) continue;
			long bytes = Files.size(path);
			if (path.equals(this.activePath)) closeActive();
			Files.delete(path);
			total -= bytes;
		}
	}

	private synchronized void maintenance() {
		if (this.closed) return;
		try {
			if (this.activeSince != null && !this.activeSince.atOffset(ZoneOffset.UTC).toLocalDate()
					.equals(this.clock.instant().atOffset(ZoneOffset.UTC).toLocalDate())) closeActive();
			sweep();
		}
		catch (IOException | RuntimeException ignored) { fault(Failure.CLEANUP_FAILED); }
	}

	void drainForTest() { drain(); }
	void maintainForTest() { maintenance(); }
	boolean healthyForTest() { return this.healthy.get(); }
	boolean activeForTest() { return this.active != null; }

	private void closeActive() throws IOException {
		if (this.active != null) this.active.close();
		this.active = null;
		this.activePath = null;
		this.activeBytes = 0;
	}

	private void fault(Failure reason) {
		this.healthy.set(false);
		this.queue.clear();
		observeFailure(reason);
	}
	private static void observeFailure(Failure reason) {
		LoggerFactory.getLogger(PrivatePlaceExtractionDiagnostics.class)
				.warn("place_extraction_diagnostic failure={} count=1", reason);
	}
	private enum Failure { MISCONFIGURED, RECORD_TOO_LARGE, QUEUE_FULL, SERIALIZATION_FAILED, WRITE_FAILED, CLEANUP_FAILED }

	@Override public synchronized void close() {
		this.closed = true;
		this.healthy.set(false);
		this.queue.clear();
		this.executor.shutdownNow();
		try { closeActive(); if (this.lock != null) this.lock.close(); if (this.lockChannel != null) this.lockChannel.close(); }
		catch (IOException ignored) { observeFailure(Failure.WRITE_FAILED); }
	}
}
