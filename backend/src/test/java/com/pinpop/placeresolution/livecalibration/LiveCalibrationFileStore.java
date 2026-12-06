package com.pinpop.placeresolution.livecalibration;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** POSIX durable report/lock boundary. Paths and payloads never appear in its failures. */
final class LiveCalibrationFileStore {

	private static final Set<PosixFilePermission> DIRECTORY_0700 = EnumSet.of(
			PosixFilePermission.OWNER_READ,
			PosixFilePermission.OWNER_WRITE,
			PosixFilePermission.OWNER_EXECUTE);
	private static final Set<PosixFilePermission> FILE_0600 = EnumSet.of(
			PosixFilePermission.OWNER_READ,
			PosixFilePermission.OWNER_WRITE);

	private final Path root;
	private final Path report;
	private final Path lock;
	private final Path killSwitch;
	private final UserPrincipal owner;
	private final Object rootFileKey;
	private Object reportFileKey;
	private byte[] reportBytes;

	LiveCalibrationFileStore(Path root) {
		this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
		this.report = this.root.resolve("report.json");
		this.lock = this.root.resolve("RUN.lock");
		this.killSwitch = this.root.resolve("STOP");
		try {
			PosixFileAttributes attributes = Files.readAttributes(
					this.root, PosixFileAttributes.class, NOFOLLOW_LINKS);
			if (!attributes.isDirectory() || Files.isSymbolicLink(this.root)
					|| !attributes.permissions().equals(DIRECTORY_0700)
					|| attributes.fileKey() == null) {
				throw new StoreFailure("unsafe runtime directory");
			}
			this.owner = attributes.owner();
			this.rootFileKey = attributes.fileKey();
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("unsupported runtime filesystem");
		}
	}

	Path reportPath() {
		return this.report;
	}

	Path lockPath() {
		return this.lock;
	}

	void requireInitialTargetsAbsent() {
		requireRootIdentity();
		if (existsNoFollow(this.report) || existsNoFollow(this.lock) || existsNoFollow(this.killSwitch)
				|| hasProbeArtifact()) {
			throw new StoreFailure("runtime target already exists");
		}
	}

	void durabilityProbe() {
		requireRootIdentity();
		Path target = this.root.resolve(".durability-probe");
		Path first = this.root.resolve(".durability-probe-v1-" + UUID.randomUUID());
		Path second = this.root.resolve(".durability-probe-v2-" + UUID.randomUUID());
		byte[] v1 = "pinpop-live-calibration-probe-v1\n".getBytes(StandardCharsets.UTF_8);
		byte[] v2 = "pinpop-live-calibration-probe-v2\n".getBytes(StandardCharsets.UTF_8);
		try {
			if (existsNoFollow(target)) {
				throw new StoreFailure("probe target already exists");
			}
			writeForced(first, v1);
			Files.move(first, target, ATOMIC_MOVE);
			forceDirectory();
			Object firstKey = verifyRegular(target, v1, null);
			writeForced(second, v2);
			Files.move(second, target, ATOMIC_MOVE, REPLACE_EXISTING);
			forceDirectory();
			Object secondKey = verifyRegular(target, v2, null);
			if (firstKey.equals(secondKey)) {
				throw new StoreFailure("atomic replacement did not replace identity");
			}
			Files.delete(target);
			forceDirectory();
			if (existsNoFollow(target)) {
				throw new StoreFailure("probe cleanup failed");
			}
		}
		catch (AtomicMoveNotSupportedException exception) {
			throw new StoreFailure("atomic move unsupported");
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("durability probe failed");
		}
	}

	void createPermanentLock(
			String executionId,
			String sourceRef,
			String bindingSha256) {
		LiveCalibrationProtocol.requireExecutionId(executionId);
		if (!sourceRef.matches("[0-9a-f]{40}")
				|| !bindingSha256.matches("sha256:[0-9a-f]{64}")) {
			throw new StoreFailure("lock binding mismatch");
		}
		requireRootIdentity();
		String value = "schemaVersion=" + LiveCalibrationProtocol.LOCK_VERSION + "\n"
				+ "executionId=" + executionId + "\n"
				+ "sourceRef=" + sourceRef + "\n"
				+ "bindingSha256=" + bindingSha256 + "\n";
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		if (existsNoFollow(this.lock)) {
			throw new StoreFailure("execution lock already exists");
		}
		writeForced(this.lock, bytes);
		forceDirectory();
		verifyRegular(this.lock, bytes, null);
	}

	void commit(byte[] bytes) {
		Objects.requireNonNull(bytes, "bytes");
		requireRootIdentity();
		if (this.reportFileKey == null) {
			if (existsNoFollow(this.report)) {
				throw new StoreFailure("unexpected report target");
			}
		}
		else {
			verifyRegular(this.report, this.reportBytes, this.reportFileKey);
		}
		Path temp = this.root.resolve(".report-" + UUID.randomUUID() + ".tmp");
		try {
			writeForced(temp, bytes);
			Object tempKey = verifyRegular(temp, bytes, null);
			if (this.reportFileKey == null) {
				Files.move(temp, this.report, ATOMIC_MOVE);
			}
			else {
				Files.move(temp, this.report, ATOMIC_MOVE, REPLACE_EXISTING);
			}
			forceDirectory();
			Object newKey = verifyRegular(this.report, bytes, null);
			if (!newKey.equals(tempKey)) {
				throw new StoreFailure("report identity changed during commit");
			}
			this.reportFileKey = newKey;
			this.reportBytes = bytes.clone();
		}
		catch (AtomicMoveNotSupportedException exception) {
			throw new StoreFailure("atomic report replace unsupported");
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("report commit failed");
		}
	}

	void verifyCurrentReport() {
		if (this.reportFileKey == null || this.reportBytes == null) {
			throw new StoreFailure("report unavailable");
		}
		verifyRegular(this.report, this.reportBytes, this.reportFileKey);
	}

	boolean killSwitchTriggered() {
		requireRootIdentity();
		if (!existsNoFollow(this.killSwitch)) {
			return false;
		}
		try {
			PosixFileAttributes attributes = Files.readAttributes(
					this.killSwitch, PosixFileAttributes.class, NOFOLLOW_LINKS);
			if (!attributes.isRegularFile() || Files.isSymbolicLink(this.killSwitch)
					|| attributes.size() != 0 || !attributes.owner().equals(this.owner)
					|| !attributes.permissions().equals(FILE_0600) || attributes.fileKey() == null
					|| linkCount(this.killSwitch) != 1) {
				throw new StoreFailure("unsafe kill switch");
			}
			return true;
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("kill switch validation failed");
		}
	}

	private void writeForced(Path target, byte[] bytes) {
		requireRootIdentity();
		try (FileChannel channel = FileChannel.open(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
			Files.setPosixFilePermissions(target, FILE_0600);
			verifyRegular(target, null, null);
			ByteBuffer buffer = ByteBuffer.wrap(bytes);
			while (buffer.hasRemaining()) {
				channel.write(buffer);
			}
			channel.force(true);
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("durable file creation failed");
		}
	}

	private Object verifyRegular(Path path, byte[] expected, Object expectedFileKey) {
		requireRootIdentity();
		try {
			PosixFileAttributes attributes = Files.readAttributes(
					path, PosixFileAttributes.class, NOFOLLOW_LINKS);
			if (!attributes.isRegularFile() || Files.isSymbolicLink(path)
					|| !attributes.owner().equals(this.owner)
					|| !attributes.permissions().equals(FILE_0600)
					|| attributes.fileKey() == null || linkCount(path) != 1
					|| expectedFileKey != null && !expectedFileKey.equals(attributes.fileKey())
					|| expected != null && !java.util.Arrays.equals(expected, Files.readAllBytes(path))) {
				throw new StoreFailure("durable file verification failed");
			}
			return attributes.fileKey();
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("durable file verification failed");
		}
	}

	private void requireRootIdentity() {
		try {
			PosixFileAttributes attributes = Files.readAttributes(
					this.root, PosixFileAttributes.class, NOFOLLOW_LINKS);
			if (!attributes.isDirectory() || Files.isSymbolicLink(this.root)
					|| !attributes.owner().equals(this.owner)
					|| !attributes.permissions().equals(DIRECTORY_0700)
					|| !this.rootFileKey.equals(attributes.fileKey())) {
				throw new StoreFailure("runtime directory identity drift");
			}
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("runtime directory identity drift");
		}
	}

	private void forceDirectory() {
		requireRootIdentity();
		try (FileChannel channel = FileChannel.open(this.root, READ)) {
			channel.force(true);
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new StoreFailure("directory force failed");
		}
	}

	private int linkCount(Path path) throws IOException {
		Object count = Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS);
		if (!(count instanceof Number number)) {
			throw new IOException("link count unavailable");
		}
		return number.intValue();
	}

	private boolean hasProbeArtifact() {
		try (var entries = Files.list(this.root)) {
			return entries.map(path -> path.getFileName().toString())
					.anyMatch(name -> name.startsWith(".durability-probe")
							|| name.startsWith(".report-"));
		}
		catch (IOException exception) {
			throw new StoreFailure("runtime directory listing failed");
		}
	}

	private static boolean existsNoFollow(Path path) {
		return Files.exists(path, NOFOLLOW_LINKS);
	}

	static final class StoreFailure extends RuntimeException {

		StoreFailure(String message) {
			super(message);
		}

		@Override
		public synchronized Throwable fillInStackTrace() {
			return this;
		}
	}
}
