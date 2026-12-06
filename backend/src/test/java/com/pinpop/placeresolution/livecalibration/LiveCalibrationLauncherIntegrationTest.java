package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Executes the real shell preflight against a synthetic, source-free trusted repository. */
class LiveCalibrationLauncherIntegrationTest {

	@Test
	void validGitNodeValidatorBundleAndConfigReachTheFinalRuntimeDigestRefusal(
			@TempDir Path temp) throws Exception {
		try (Fixture fixture = Fixture.create(temp, Mode.LATE_RUNTIME_REFUSAL)) {
			Process process = fixture.start();

			assertSilent20(process);
			assertThat(fixture.nodeMarker).exists();
			assertThat(fixture.validatorMarker).exists();
			assertThat(fixture.runtimeRoot.resolve("report.json")).doesNotExist();
			assertThat(fixture.runtimeRoot.resolve("RUN.lock")).doesNotExist();
		}
	}

	@Test
	void tamperedBundleHeaderIsRejectedAfterTrustedValidatorAndBeforeJava(
			@TempDir Path temp) throws Exception {
		try (Fixture fixture = Fixture.create(temp, Mode.BAD_BUNDLE_HEADER)) {
			Process process = fixture.start();

			assertSilent20(process);
			assertThat(fixture.nodeMarker).exists();
			assertThat(fixture.validatorMarker).exists();
			assertThat(fixture.runtimeRoot.resolve("report.json")).doesNotExist();
		}
	}

	@Test
	void oversizedValidatorOutputIsBoundedAndRejectedBeforeBundleOrJava(
			@TempDir Path temp) throws Exception {
		try (Fixture fixture = Fixture.create(temp, Mode.VALIDATOR_OVERFLOW)) {
			Process process = fixture.start();

			assertSilent20(process);
			assertThat(fixture.nodeMarker).exists();
			assertThat(fixture.validatorMarker).exists();
			assertThat(fixture.runtimeRoot.resolve("report.json")).doesNotExist();
		}
	}

	private static void assertSilent20(Process process) throws Exception {
		assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(20);
		assertThat(process.getInputStream().readAllBytes()).isEmpty();
		assertThat(process.getErrorStream().readAllBytes()).isEmpty();
	}

	private enum Mode {
		LATE_RUNTIME_REFUSAL,
		BAD_BUNDLE_HEADER,
		VALIDATOR_OVERFLOW
	}

	private static final class Fixture implements AutoCloseable {

		private static final String SHORT_LAUNCHER =
				"scripts/run-place-resolution-live-calibration.sh";
		private static final String SPEC_REF = "a".repeat(40);
		private static final String IMPLEMENTATION_REF = "b".repeat(40);
		private static final String PROTOCOL_VERSION =
				"pinpop.place-resolution-live-calibration-runner/v1";
		private static final String NODE_VERSION = "v22.13.0";
		private static final String PROVIDER_TUPLE =
				"{\"EXTRACTION_PROVIDERS_ENABLED\":true,\"APIFY_ENABLED\":true,"
						+ "\"APIFY_ACTOR_BUILD\":\"1.2.3\","
						+ "\"APIFY_MAX_TOTAL_CHARGE_USD\":\"0.05\","
						+ "\"MODEL_INFERENCE_ENABLED\":true,"
						+ "\"PLACE_RESOLUTION_ENABLED\":true,"
						+ "\"KAKAO_LOCAL_ENABLED\":true}";

		private final Path repository;
		private final Path runtimeRoot;
		private final Path nodeDirectory;
		private final Path nodeMarker;
		private final Path validatorMarker;
		private final String executionId;
		private final String executionRecord;

		private Fixture(
				Path repository,
				Path runtimeRoot,
				Path nodeDirectory,
				Path nodeMarker,
				Path validatorMarker,
				String executionId,
				String executionRecord) {
			this.repository = repository;
			this.runtimeRoot = runtimeRoot;
			this.nodeDirectory = nodeDirectory;
			this.nodeMarker = nodeMarker;
			this.validatorMarker = validatorMarker;
			this.executionId = executionId;
			this.executionRecord = executionRecord;
		}

		private static Fixture create(Path temp, Mode mode) throws Exception {
			String digits = Integer.toUnsignedString(temp.toString().hashCode());
			String executionId = "calibration-15-v9" + digits;
			String executionRecord =
					"docs/executions/place-resolution-live-provider-timing-calibration/"
							+ executionId + ".md";
			Path repository = temp.resolve("repository");
			Path nodeDirectory = temp.resolve("approved-node");
			Path nodeMarker = temp.resolve("node-ran");
			Path validatorMarker = temp.resolve("validator-ran");
			Path runtimeRoot = LiveCalibrationProtocol.runtimeRoot(executionId);
			if (Files.exists(runtimeRoot)) {
				throw new IllegalStateException("synthetic runtime root already exists");
			}
			Files.createDirectories(repository.resolve("scripts/harness"));
			Files.createDirectories(repository.resolve(executionRecord).getParent());
			Files.createDirectories(nodeDirectory);
			Files.createDirectories(runtimeRoot.resolve("bundle/lib"));
			setPermissions(runtimeRoot, 0700);

			Path sourceLauncher = Path.of("").toAbsolutePath().normalize().getParent()
					.resolve(SHORT_LAUNCHER);
			Path launcher = repository.resolve(SHORT_LAUNCHER);
			Files.createDirectories(launcher.getParent());
			Files.copy(sourceLauncher, launcher);
			setPermissions(launcher, 0700);

			Path node = nodeDirectory.resolve("node");
			Files.writeString(node,
					"#!/bin/sh\n/usr/bin/touch '" + nodeMarker + "'\nprintf '"
							+ NODE_VERSION + "\\n'\n", StandardCharsets.UTF_8);
			setPermissions(node, 0700);

			String outerCommand = outerCommand(executionId, executionRecord);
			Path validator = repository.resolve("scripts/harness/validate-executions.sh");
			String overflow = mode == Mode.VALIDATOR_OVERFLOW
					? "i=0; while [ \"$i\" -lt 40000 ]; do printf x; i=$((i + 1)); done\n"
					: "";
			Files.writeString(validator,
					"#!/bin/bash\n/usr/bin/touch '" + validatorMarker + "'\n"
							+ "printf '%s\\n' 'merged approval gate passed'\n"
							+ "printf '%s\\n' 'approved execution command: "
							+ outerCommand + "'\n"
							+ "printf '%s\\n' 'execution validation passed'\n"
							+ overflow,
					StandardCharsets.UTF_8);
			setPermissions(validator, 0700);

			Path runner = runtimeRoot.resolve("bundle/runner.jar");
			Path library = runtimeRoot.resolve("bundle/lib/fixture.jar");
			Files.write(runner, "synthetic-runner".getBytes(StandardCharsets.UTF_8));
			Files.write(library, "synthetic-library".getBytes(StandardCharsets.UTF_8));
			setPermissions(runner, 0400);
			setPermissions(library, 0400);
			String firstHeader = mode == Mode.BAD_BUNDLE_HEADER
					? "format=pinpop.tampered/v1"
					: "format=pinpop.place-resolution-live-calibration-bundle/v1";
			String bundleManifest = String.join("\n",
					firstHeader,
					"specRef=" + SPEC_REF,
					"implementationRef=" + IMPLEMENTATION_REF,
					"protocolVersion=" + PROTOCOL_VERSION,
					"runnerMembership=sourceSets.main.output+closed-live-test-output",
					"libraryConfiguration=runtimeClasspath-external-jars",
					"fileCount=2",
					row("lib/fixture.jar", library),
					row("runner.jar", runner)) + "\n";
			Path bundleManifestPath = runtimeRoot.resolve("bundle/bundle-manifest-v1.txt");
			Files.writeString(bundleManifestPath, bundleManifest, StandardCharsets.UTF_8);
			setPermissions(bundleManifestPath, 0400);
			setPermissions(runtimeRoot.resolve("bundle/lib"), 0500);
			setPermissions(runtimeRoot.resolve("bundle"), 0500);

			Path urlManifest = runtimeRoot.resolve("manifest.json");
			Files.writeString(urlManifest, "{\"fixture\":true}\n", StandardCharsets.UTF_8);
			setPermissions(urlManifest, 0600);

			Path javaBinary = Path.of(System.getProperty("java.home"), "bin", "java");
			String record = String.join("\n",
					"Execution command: " + outerCommand,
					"bindingVersion: pinpop.place-resolution-live-calibration-execution-binding/v1",
					"executionId: " + executionId,
					"specRef: " + SPEC_REF,
					"implementationRef: " + IMPLEMENTATION_REF,
					"protocolVersion: " + PROTOCOL_VERSION,
					"bundleTreeSha256: " + sha256(bundleManifestPath),
					"manifestSha256: sha256:" + "0".repeat(64),
					"launcherSha256: " + sha256(launcher),
					"validatorNodeVersion: " + NODE_VERSION,
					"validatorNodeBinarySha256: " + sha256(node),
					"javaRuntimeId: synthetic-java-21",
					"javaBinarySha256: " + sha256(javaBinary),
					"providerConfigCanonicalTuple: " + PROVIDER_TUPLE,
					"providerConfigSha256: " + sha256(
							(PROVIDER_TUPLE + "\n").getBytes(StandardCharsets.UTF_8))) + "\n";
			Files.writeString(repository.resolve(executionRecord), record, StandardCharsets.UTF_8);

			git(repository, "init", "-q");
			git(repository, "config", "user.name", "PinPop Fixture");
			git(repository, "config", "user.email", "fixture@invalid.local");
			git(repository, "add", ".");
			git(repository, "commit", "-q", "-m", "fixture");
			String head = gitOutput(repository, "rev-parse", "HEAD").trim();
			git(repository, "update-ref", "refs/remotes/origin/develop", head);

			return new Fixture(
					repository, runtimeRoot, nodeDirectory, nodeMarker, validatorMarker,
					executionId, executionRecord);
		}

		private Process start() throws IOException {
			List<String> command = new ArrayList<>(sanitizedEnvPrefix());
			command.addAll(List.of(
					"/bin/bash", "--noprofile", "--norc", "-p", SHORT_LAUNCHER,
					"--arm=LIVE_PROVIDER_CALLS_APPROVED",
					"--execution-id=" + this.executionId,
					"--execution-record=" + this.executionRecord));
			ProcessBuilder builder = new ProcessBuilder(command).directory(this.repository.toFile());
			Map<String, String> environment = builder.environment();
			environment.keySet().removeIf(name -> name.startsWith("PINPOP_"));
			environment.put("PATH", this.nodeDirectory + ":/usr/bin:/bin");
			environment.put("JAVA_HOME", System.getProperty("java.home"));
			environment.put("EXTRACTION_PROVIDERS_ENABLED", "true");
			environment.put("APIFY_ENABLED", "true");
			environment.put("APIFY_ACTOR_BUILD", "1.2.3");
			environment.put("APIFY_MAX_TOTAL_CHARGE_USD", "0.05");
			environment.put("MODEL_INFERENCE_ENABLED", "true");
			environment.put("PLACE_RESOLUTION_ENABLED", "true");
			environment.put("KAKAO_LOCAL_ENABLED", "true");
			return builder.start();
		}

		@Override
		public void close() throws Exception {
			if (!Files.exists(this.runtimeRoot)) {
				return;
			}
			try (var paths = Files.walk(this.runtimeRoot)) {
				List<Path> ownedPaths = paths.toList();
				for (Path path : ownedPaths) {
					if (Files.isDirectory(path)) {
						setPermissions(path, 0700);
					}
					else {
						setPermissions(path, 0600);
					}
				}
				for (Path path : ownedPaths.stream().sorted(Comparator.reverseOrder()).toList()) {
					Files.delete(path);
				}
			}
		}

		private static String row(String relative, Path file) throws Exception {
			return relative + "\t0400\t" + Files.size(file) + "\t" + sha256(file);
		}

		private static void git(Path repository, String... arguments) throws Exception {
			gitOutput(repository, arguments);
		}

		private static String gitOutput(Path repository, String... arguments) throws Exception {
			List<String> command = new ArrayList<>();
			command.add("/usr/bin/git");
			command.addAll(List.of(arguments));
			Process process = new ProcessBuilder(command).directory(repository.toFile()).start();
			assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
			byte[] stdout = process.getInputStream().readAllBytes();
			byte[] stderr = process.getErrorStream().readAllBytes();
			assertThat(process.exitValue())
					.withFailMessage(new String(stderr, StandardCharsets.UTF_8))
					.isZero();
			return new String(stdout, StandardCharsets.UTF_8);
		}

		private static String outerCommand(String executionId, String record) {
			List<String> command = new ArrayList<>(sanitizedEnvPrefix());
			command.addAll(List.of(
					"/bin/bash", "--noprofile", "--norc", "-p", SHORT_LAUNCHER,
					"--arm=LIVE_PROVIDER_CALLS_APPROVED",
					"--execution-id=" + executionId,
					"--execution-record=" + record));
			return String.join(" ", command);
		}

		private static List<String> sanitizedEnvPrefix() {
			return new ArrayList<>(List.of(
					"/usr/bin/env",
					"-u", "BASH_ENV", "-u", "ENV", "-u", "SHELLOPTS", "-u", "BASHOPTS",
					"-u", "CDPATH", "-u", "GLOBIGNORE", "-u", "POSIXLY_CORRECT",
					"-u", "NODE_OPTIONS", "-u", "NODE_PATH",
					"-u", "JDK_JAVA_OPTIONS", "-u", "JAVA_TOOL_OPTIONS", "-u", "_JAVA_OPTIONS",
					"-u", "CLASSPATH", "-u", "LD_PRELOAD", "-u", "LD_LIBRARY_PATH",
					"-u", "DYLD_INSERT_LIBRARIES", "-u", "DYLD_LIBRARY_PATH",
					"-u", "PINPOP_ROOT_DIR", "-u", "PINPOP_EXECUTION_ROOT", "-u", "PINPOP_BASE_REF",
					"-u", "GIT_DIR", "-u", "GIT_WORK_TREE", "-u", "GIT_INDEX_FILE",
					"-u", "GIT_OBJECT_DIRECTORY", "-u", "GIT_ALTERNATE_OBJECT_DIRECTORIES",
					"-u", "GIT_CEILING_DIRECTORIES", "-u", "GIT_CONFIG_GLOBAL",
					"-u", "GIT_CONFIG_SYSTEM", "-u", "GIT_CONFIG_COUNT",
					"-u", "GIT_CONFIG_PARAMETERS", "-u", "GIT_EXEC_PATH",
					"-u", "HTTP_PROXY", "-u", "HTTPS_PROXY", "-u", "ALL_PROXY", "-u", "NO_PROXY",
					"-u", "http_proxy", "-u", "https_proxy", "-u", "all_proxy", "-u", "no_proxy"));
		}
	}

	private static String sha256(Path file) throws Exception {
		return sha256(Files.readAllBytes(file));
	}

	private static String sha256(byte[] bytes) throws Exception {
		return "sha256:" + HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(bytes));
	}

	private static void setPermissions(Path path, int mode) throws IOException {
		EnumSet<PosixFilePermission> permissions = EnumSet.noneOf(PosixFilePermission.class);
		if ((mode & 0400) != 0) permissions.add(PosixFilePermission.OWNER_READ);
		if ((mode & 0200) != 0) permissions.add(PosixFilePermission.OWNER_WRITE);
		if ((mode & 0100) != 0) permissions.add(PosixFilePermission.OWNER_EXECUTE);
		Files.setPosixFilePermissions(path, permissions);
	}
}
