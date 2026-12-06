package com.pinpop.placeresolution.livecalibration;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict accidental-drift recheck of the immutable execution bundle. */
final class LiveCalibrationBundleVerifier {

	private static final long MANIFEST_CAP = 256L * 1_024;
	private static final long RUNNER_CAP = 32L * 1_024 * 1_024;
	private static final long LIB_CAP = 16L * 1_024 * 1_024;
	private static final long TOTAL_CAP = 256L * 1_024 * 1_024;
	private static final Pattern LIB_NAME = Pattern.compile("[A-Za-z0-9._-]+[.]jar");
	private static final Pattern SHA = Pattern.compile("sha256:[0-9a-f]{64}");
	private static final Set<PosixFilePermission> DIRECTORY_0500 = EnumSet.of(
			PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE);
	private static final Set<PosixFilePermission> FILE_0400 = EnumSet.of(
			PosixFilePermission.OWNER_READ);

	private LiveCalibrationBundleVerifier() {
	}

	static VerifiedBundle verify(
			Path bundle,
			LiveCalibrationProtocol.ExecutionBinding binding) {
		try {
			Path normalized = bundle.toAbsolutePath().normalize();
			PosixFileAttributes root = attributes(normalized);
			requireDirectory(root, normalized, DIRECTORY_0500, root.owner());
			Path lib = normalized.resolve("lib");
			requireDirectory(attributes(lib), lib, DIRECTORY_0500, root.owner());
			Path manifest = normalized.resolve("bundle-manifest-v1.txt");
			byte[] manifestBytes = readRegular(
					manifest, root.owner(), FILE_0400, MANIFEST_CAP);
			if (!LiveCalibrationProtocol.sha256(manifestBytes)
					.equals(binding.bundleTreeSha256())) {
				throw new BundleFailure();
			}
			List<String> lines = exactLines(manifestBytes);
			if (lines.size() < 9
					|| !lines.get(0).equals("format=" + LiveCalibrationProtocol.BUNDLE_VERSION)
					|| !lines.get(1).equals("specRef=" + binding.specRef())
					|| !lines.get(2).equals("implementationRef=" + binding.implementationRef())
					|| !lines.get(3).equals(
							"protocolVersion=" + LiveCalibrationProtocol.PROTOCOL_VERSION)
					|| !lines.get(4).equals(
							"runnerMembership=sourceSets.main.output+closed-live-test-output")
					|| !lines.get(5).equals(
							"libraryConfiguration=runtimeClasspath-external-jars")) {
				throw new BundleFailure();
			}
			int fileCount = parseCount(lines.get(6));
			if (fileCount < 2 || fileCount > 129 || lines.size() != 7 + fileCount) {
				throw new BundleFailure();
			}
			List<Row> rows = new ArrayList<>(fileCount);
			for (int index = 7; index < lines.size(); index++) {
				rows.add(parseRow(lines.get(index)));
			}
			List<String> paths = rows.stream().map(Row::path).toList();
			if (!paths.equals(paths.stream().sorted(utf8Order()).toList())
					|| paths.stream().distinct().count() != paths.size()
					|| !paths.contains("runner.jar")) {
				throw new BundleFailure();
			}
			Set<String> caseFold = new HashSet<>();
			long total = manifestBytes.length;
			List<Path> libraries = new ArrayList<>();
			for (Row row : rows) {
				if (row.path.getBytes(StandardCharsets.UTF_8).length > 160
						|| !caseFold.add(row.path.toLowerCase(Locale.ROOT))) {
					throw new BundleFailure();
				}
				long cap;
				if (row.path.equals("runner.jar")) {
					cap = RUNNER_CAP;
				}
				else if (row.path.startsWith("lib/")
						&& row.path.indexOf('/', 4) < 0
						&& LIB_NAME.matcher(row.path.substring(4)).matches()) {
					cap = LIB_CAP;
					libraries.add(normalized.resolve(row.path));
				}
				else {
					throw new BundleFailure();
				}
				Path file = normalized.resolve(row.path).normalize();
				if (!file.startsWith(normalized)) {
					throw new BundleFailure();
				}
				byte[] bytes = readRegular(file, root.owner(), FILE_0400, cap);
				if (bytes.length != row.length
						|| !LiveCalibrationProtocol.sha256(bytes).equals(row.sha256)) {
					throw new BundleFailure();
				}
				total += bytes.length;
			}
			if (libraries.isEmpty() || libraries.size() > 128 || total > TOTAL_CAP) {
				throw new BundleFailure();
			}
			Set<String> expectedRoot = Set.of("runner.jar", "lib", "bundle-manifest-v1.txt");
			try (var entries = Files.list(normalized)) {
				if (!entries.map(path -> path.getFileName().toString())
						.collect(java.util.stream.Collectors.toSet()).equals(expectedRoot)) {
					throw new BundleFailure();
				}
			}
			try (var entries = Files.list(lib)) {
				Set<String> actual = entries.map(path -> "lib/" + path.getFileName())
						.collect(java.util.stream.Collectors.toSet());
				Set<String> expected = rows.stream().map(Row::path)
						.filter(path -> path.startsWith("lib/"))
						.collect(java.util.stream.Collectors.toSet());
				if (!actual.equals(expected)) {
					throw new BundleFailure();
				}
			}
			return new VerifiedBundle(normalized.resolve("runner.jar"), List.copyOf(libraries));
		}
		catch (IOException | UnsupportedOperationException | NumberFormatException exception) {
			throw new BundleFailure();
		}
	}

	private static int parseCount(String line) {
		if (!line.startsWith("fileCount=")) {
			throw new BundleFailure();
		}
		return Integer.parseInt(line.substring("fileCount=".length()));
	}

	private static Row parseRow(String line) {
		String[] fields = line.split("\t", -1);
		if (fields.length != 4 || !"0400".equals(fields[1])
				|| !fields[2].matches("0|[1-9][0-9]*") || !SHA.matcher(fields[3]).matches()) {
			throw new BundleFailure();
		}
		return new Row(fields[0], Long.parseLong(fields[2]), fields[3]);
	}

	private static List<String> exactLines(byte[] bytes) {
		String value = new String(bytes, StandardCharsets.UTF_8);
		if (value.indexOf('\r') >= 0 || !value.endsWith("\n")) {
			throw new BundleFailure();
		}
		return List.of(value.substring(0, value.length() - 1).split("\n", -1));
	}

	private static byte[] readRegular(
			Path path,
			UserPrincipal owner,
			Set<PosixFilePermission> mode,
			long cap) throws IOException {
		PosixFileAttributes attributes = attributes(path);
		if (!attributes.isRegularFile() || Files.isSymbolicLink(path)
				|| !attributes.owner().equals(owner) || !attributes.permissions().equals(mode)
				|| attributes.fileKey() == null || linkCount(path) != 1
				|| attributes.size() < 1 || attributes.size() > cap) {
			throw new BundleFailure();
		}
		byte[] bytes = Files.readAllBytes(path);
		if (bytes.length != attributes.size()) {
			throw new BundleFailure();
		}
		return bytes;
	}

	private static void requireDirectory(
			PosixFileAttributes attributes,
			Path path,
			Set<PosixFilePermission> mode,
			UserPrincipal owner) {
		if (!attributes.isDirectory() || Files.isSymbolicLink(path)
				|| !attributes.owner().equals(owner) || !attributes.permissions().equals(mode)
				|| attributes.fileKey() == null) {
			throw new BundleFailure();
		}
	}

	private static PosixFileAttributes attributes(Path path) throws IOException {
		return Files.readAttributes(path, PosixFileAttributes.class, NOFOLLOW_LINKS);
	}

	private static int linkCount(Path path) throws IOException {
		return ((Number) Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS)).intValue();
	}

	private static Comparator<String> utf8Order() {
		return (left, right) -> java.util.Arrays.compareUnsigned(
				left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
	}

	record VerifiedBundle(Path runnerJar, List<Path> libraries) {
	}

	private record Row(String path, long length, String sha256) {
	}

	static final class BundleFailure extends RuntimeException {

		@Override
		public synchronized Throwable fillInStackTrace() {
			return this;
		}
	}
}
