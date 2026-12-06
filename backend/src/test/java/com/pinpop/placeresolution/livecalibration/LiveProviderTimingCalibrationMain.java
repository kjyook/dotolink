package com.pinpop.placeresolution.livecalibration;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;

/** Actual one-shot Java entrypoint. It emits no output and returns only the closed exit set. */
public final class LiveProviderTimingCalibrationMain {

	private static final String FEATURE = "place-resolution-live-provider-timing-calibration";
	private static final Path REPOSITORY_ROOT = Path.of("").toAbsolutePath().normalize();
	private static final Set<PosixFilePermission> FILE_0600 = EnumSet.of(
			PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

	private LiveProviderTimingCalibrationMain() {
	}

	public static void main(String[] args) {
		int exit;
		try {
			exit = execute(args, System::getenv);
		}
		catch (LiveCalibrationProtocol.ProtocolFailure
				| LiveCalibrationBundleVerifier.BundleFailure
				| LiveCalibrationFileStore.StoreFailure exception) {
			exit = 20;
		}
		catch (LiveCalibrationRunState.StateFailure stateFailure) {
			exit = topLevelExit(stateFailure);
		}
		catch (Throwable defect) {
			exit = 1;
		}
		System.exit(exit);
	}

	static int topLevelExit(LiveCalibrationRunState.StateFailure failure) {
		return failure.reason() == LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED
				? 22
				: 1;
	}

	static int execute(String[] args, java.util.function.Function<String, String> environment) {
		Cli cli = Cli.parse(args);
		Path expectedRecord = REPOSITORY_ROOT.resolve(
				LiveCalibrationProtocol.canonicalRecordPath(cli.executionId)).normalize();
		if (!expectedRecord.startsWith(REPOSITORY_ROOT)
				|| !expectedRecord.equals(REPOSITORY_ROOT.resolve(cli.executionRecord).normalize())) {
			throw new LiveCalibrationProtocol.ProtocolFailure("execution record path mismatch");
		}
		String recordText = readRepositoryRecord(expectedRecord);
		LiveCalibrationProtocol.ExecutionBinding binding =
				LiveCalibrationProtocol.parseBinding(recordText, cli.executionId);
		String sourceRef = gitLine("rev-parse", "HEAD");
		verifySpec(binding);

		Path runtimeRoot = LiveCalibrationProtocol.runtimeRoot(cli.executionId);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(runtimeRoot);
		verifyLauncher(binding);
		verifyJava(binding);
		LiveCalibrationBundleVerifier.verify(runtimeRoot.resolve("bundle"), binding);
		LiveCalibrationProtocol.ProviderConfig runtimeConfig =
				LiveCalibrationProtocol.providerConfigFrom(environment);
		if (!Arrays.equals(runtimeConfig.canonicalBytes(), binding.providerConfig().canonicalBytes())
				|| !LiveCalibrationProtocol.sha256(runtimeConfig.canonicalBytes())
						.equals(binding.providerConfigSha256())) {
			throw new LiveCalibrationProtocol.ProtocolFailure("provider config binding mismatch");
		}

		byte[] manifestBytes = readRuntimeManifest(runtimeRoot.resolve("manifest.json"));
		LiveCalibrationProtocol.Manifest manifest = LiveCalibrationProtocol.parseManifest(
				manifestBytes,
				cli.executionId,
				binding.manifestSha256(),
				new NormalizeInstagramUrlService());
		store.requireInitialTargetsAbsent();
		store.durabilityProbe();
		store.createPermanentLock(cli.executionId, sourceRef, binding.bindingSha256());

		String apifyToken = requireSecret(environment.apply("APIFY_API_TOKEN"));
		String geminiKey = requireSecret(environment.apply("MODEL_INFERENCE_GEMINI_API_KEY"));
		String kakaoKey = requireSecret(environment.apply("KAKAO_REST_API_KEY"));
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				binding, sourceRef, store, System::nanoTime);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator();
		try (LiveCalibrationCoordinator.ProcessWatchdog processWatchdog =
					coordinator.processWatchdog(state)) {
			if (processWatchdog.hardStopped()) {
				throw new IllegalStateException("process hard stop returned");
			}
			LiveCalibrationComposition composition = LiveCalibrationComposition.create(
					binding.providerConfig(), apifyToken, geminiKey, kakaoKey, state);
			try {
				state.commitInitial();
				coordinator.runAttempts(
						manifest, state, composition.resolver(), processWatchdog);
				if (!composition.closeForCalibration()) {
					state.addRootFailure(LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
				}
				composition = null;
			}
			finally {
				if (composition != null) {
					composition.closeForCalibration();
				}
			}
			if (processWatchdog.hardStopped()) {
				throw new IllegalStateException("process hard stop returned");
			}
			processWatchdog.settleCooperative();
			if (processWatchdog.hardStopped()) {
				throw new IllegalStateException("process hard stop returned");
			}
			LiveCalibrationReport.Report report = state.finishRun();
			return LiveCalibrationReport.exitCode(report);
		}
	}

	private static void verifySpec(LiveCalibrationProtocol.ExecutionBinding binding) {
		String spec = gitBytes(
				"show",
				binding.specRef() + ":docs/specs/features/" + FEATURE + "/spec.md");
		if (!spec.contains("Status: Reviewed\n")
				|| !spec.contains("Implementation ref: " + binding.implementationRef() + "\n")) {
			throw new LiveCalibrationProtocol.ProtocolFailure("spec binding mismatch");
		}
	}

	private static void verifyLauncher(LiveCalibrationProtocol.ExecutionBinding binding) {
		Path launcher = REPOSITORY_ROOT.resolve(
				"scripts/run-place-resolution-live-calibration.sh");
		try {
			if (!Files.isRegularFile(launcher, NOFOLLOW_LINKS) || Files.isSymbolicLink(launcher)
					|| !LiveCalibrationProtocol.sha256(Files.readAllBytes(launcher))
							.equals(binding.launcherSha256())) {
				throw new LiveCalibrationProtocol.ProtocolFailure("launcher binding mismatch");
			}
		}
		catch (IOException exception) {
			throw new LiveCalibrationProtocol.ProtocolFailure("launcher binding mismatch");
		}
	}

	private static void verifyJava(LiveCalibrationProtocol.ExecutionBinding binding) {
		LiveCalibrationProtocol.JavaRuntimeId current = LiveCalibrationProtocol.currentRuntimeId();
		if (!Arrays.equals(current.canonicalBytes(), binding.javaRuntimeId().canonicalBytes())) {
			throw new LiveCalibrationProtocol.ProtocolFailure("Java runtime binding mismatch");
		}
		Path java = Path.of(System.getProperty("java.home"), "bin", "java")
				.toAbsolutePath().normalize();
		try {
			if (!Files.isRegularFile(java, NOFOLLOW_LINKS) || Files.isSymbolicLink(java)
					|| !Files.isExecutable(java)
					|| !LiveCalibrationProtocol.sha256(Files.readAllBytes(java))
							.equals(binding.javaBinarySha256())) {
				throw new LiveCalibrationProtocol.ProtocolFailure("Java binary binding mismatch");
			}
		}
		catch (IOException exception) {
			throw new LiveCalibrationProtocol.ProtocolFailure("Java binary binding mismatch");
		}
	}

	private static String requireSecret(String value) {
		if (value == null || value.isEmpty() || value.length() > 512) {
			throw new LiveCalibrationProtocol.ProtocolFailure("credential unavailable");
		}
		for (int index = 0; index < value.length(); index++) {
			char character = value.charAt(index);
			if (character < 0x21 || character > 0x7e) {
				throw new LiveCalibrationProtocol.ProtocolFailure("credential unavailable");
			}
		}
		return value;
	}

	private static String readRepositoryRecord(Path path) {
		try {
			if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.isSymbolicLink(path)
					|| Files.size(path) < 1 || Files.size(path) > 256L * 1_024) {
				throw new LiveCalibrationProtocol.ProtocolFailure("execution record unavailable");
			}
			return Files.readString(path, StandardCharsets.UTF_8);
		}
		catch (IOException exception) {
			throw new LiveCalibrationProtocol.ProtocolFailure("execution record unavailable");
		}
	}

	private static byte[] readRuntimeManifest(Path path) {
		try {
			PosixFileAttributes parent = Files.readAttributes(
					path.getParent(), PosixFileAttributes.class, NOFOLLOW_LINKS);
			PosixFileAttributes attributes = Files.readAttributes(
					path, PosixFileAttributes.class, NOFOLLOW_LINKS);
			if (!attributes.isRegularFile() || Files.isSymbolicLink(path)
					|| !attributes.owner().equals(parent.owner())
					|| !attributes.permissions().equals(FILE_0600)
					|| attributes.fileKey() == null || attributes.size() < 1
					|| attributes.size() > LiveCalibrationProtocol.MANIFEST_BYTE_CAP
					|| ((Number) Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS))
							.intValue() != 1) {
				throw new LiveCalibrationProtocol.ProtocolFailure("manifest filesystem mismatch");
			}
			byte[] bytes = Files.readAllBytes(path);
			if (bytes.length != attributes.size()) {
				throw new LiveCalibrationProtocol.ProtocolFailure("manifest identity drift");
			}
			return bytes;
		}
		catch (IOException | UnsupportedOperationException exception) {
			throw new LiveCalibrationProtocol.ProtocolFailure("manifest filesystem mismatch");
		}
	}

	private static String gitLine(String... arguments) {
		String value = gitBytes(arguments);
		if (!value.matches("[0-9a-f]{40}\n")) {
			throw new LiveCalibrationProtocol.ProtocolFailure("source ref mismatch");
		}
		return value.strip();
	}

	private static String gitBytes(String... arguments) {
		try {
			List<String> command = new java.util.ArrayList<>();
			command.add("/usr/bin/git");
			command.add("--no-optional-locks");
			command.add("-c");
			command.add("core.fsmonitor=false");
			command.add("-c");
			command.add("core.hooksPath=/dev/null");
			command.addAll(List.of(arguments));
			ProcessBuilder builder = new ProcessBuilder(command).directory(REPOSITORY_ROOT.toFile());
			Map<String, String> env = builder.environment();
			env.clear();
			env.put("PATH", "/usr/bin:/bin");
			env.put("HOME", "/var/empty");
			env.put("XDG_CONFIG_HOME", "/var/empty");
			env.put("LC_ALL", "C");
			env.put("GIT_CONFIG_NOSYSTEM", "1");
			Process process = builder.start();
			byte[] output = process.getInputStream().readNBytes(512 * 1_024 + 1);
			byte[] error = process.getErrorStream().readNBytes(4_097);
			if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)
					|| process.exitValue() != 0 || output.length > 512 * 1_024
					|| error.length != 0) {
				process.destroyForcibly();
				throw new LiveCalibrationProtocol.ProtocolFailure("trusted Git check failed");
			}
			return new String(output, StandardCharsets.UTF_8);
		}
		catch (IOException | InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new LiveCalibrationProtocol.ProtocolFailure("trusted Git check failed");
		}
	}

	private record Cli(String executionId, String executionRecord) {

		private static Cli parse(String[] args) {
			if (args == null || args.length != 3
					|| !"--arm=LIVE_PROVIDER_CALLS_APPROVED".equals(args[0])
					|| !args[1].startsWith("--execution-id=")
					|| !args[2].startsWith("--execution-record=")) {
				throw new LiveCalibrationProtocol.ProtocolFailure("launcher argument mismatch");
			}
			String id = args[1].substring("--execution-id=".length());
			String record = args[2].substring("--execution-record=".length());
			LiveCalibrationProtocol.requireExecutionId(id);
			if (!record.equals(LiveCalibrationProtocol.canonicalRecordPath(id))) {
				throw new LiveCalibrationProtocol.ProtocolFailure("execution record mismatch");
			}
			return new Cli(id, record);
		}
	}
}
