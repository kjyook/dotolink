package com.pinpop.buildlogic.livecalibration;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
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
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveCalibrationLauncherOutputCaptureRecoveryTest {

	private static final String LAUNCHER =
			"scripts/run-place-resolution-live-calibration.sh";
	private static final String FEATURE =
			"place-resolution-live-provider-timing-calibration";

	@Test
	void launcherBoundsOnlyCapturedOutputAndOwnsTheExactReaderChildLifecycle()
			throws Exception {
		String launcher = Files.readString(repository().resolve(LAUNCHER));

		assertThat(occurrences(launcher, "ulimit -f")).isOne();
		assertThat(launcher).contains(
				"[ \"$(ulimit -f)\" = unlimited ] || refuse",
				"/usr/bin/mkfifo \"$capture_fifo\"",
				"/usr/bin/head -c \"$((byte_cap + 1))\"",
				"wait \"$capture_reader_pid\"",
				"kill -TERM \"$capture_pid\"",
				"/bin/sleep 0.1",
				"kill -KILL \"$capture_pid\"",
				"wait \"$capture_pid\"");
		assertThat(launcher).doesNotContain("block_cap", "ulimit -f \"$block_cap\"");
		assertThat(launcher.indexOf("wait \"$capture_reader_pid\""))
				.isLessThan(launcher.indexOf("captured_size=$(stat_value size"));
	}

	@Test
	void hostBinaryRootAndStatFailuresRefuseSilently(@TempDir Path temp) throws Exception {
		String adapter = rootToolAdapter();
		Path missing = temp.resolve("missing");
		Path wrongType = temp.resolve("wrong-type");
		Files.writeString(wrongType, "not a directory", StandardCharsets.UTF_8);
		Path symlinkRoot = temp.resolve("root-link");
		Files.createSymbolicLink(symlinkRoot, selectedTemporaryRoot());

		assertAdapterRefusal(temp.resolve("missing-root.sh"), adapter.replace(
				"for candidate_root in /private/tmp /tmp; do",
				"for candidate_root in " + missing + " " + temp.resolve("also-missing")
						+ "; do"));
		assertAdapterRefusal(temp.resolve("unsafe-root.sh"), adapter.replace(
				"for candidate_root in /private/tmp /tmp; do",
				"for candidate_root in " + symlinkRoot + " " + wrongType + "; do"));

		Path missingStat = temp.resolve("missing-stat");
		assertAdapterRefusal(temp.resolve("missing-stat.sh"),
				adapter.replace("/usr/bin/stat", missingStat.toString()));
		Path statDirectory = temp.resolve("stat-directory");
		Files.createDirectory(statDirectory);
		assertAdapterRefusal(temp.resolve("wrong-stat.sh"),
				adapter.replace("/usr/bin/stat", statDirectory.toString()));
		Path statLink = temp.resolve("stat-link");
		Files.createSymbolicLink(statLink, Path.of("/usr/bin/stat"));
		assertAdapterRefusal(temp.resolve("symlink-stat.sh"),
				adapter.replace("/usr/bin/stat", statLink.toString()));

		Path unsupportedUname = executableScript(temp.resolve("unsupported-uname"),
				"#!/bin/sh\nprintf 'Plan9\\n'\n");
		assertAdapterRefusal(temp.resolve("unsupported-host.sh"),
				adapter.replace("/usr/bin/uname", unsupportedUname.toString()));
		Path invalidStat = executableScript(temp.resolve("invalid-stat"),
				"#!/bin/sh\nprintf 'not-numeric\\n'\n");
		assertAdapterRefusal(temp.resolve("invalid-stat-output.sh"),
				adapter.replace("/usr/bin/stat", invalidStat.toString()));
	}

	@Test
	void mktempBinaryPrefixAndModeFailuresRefuseSilentlyAndCleanExactPaths(
			@TempDir Path temp) throws Exception {
		String launcher = Files.readString(repository().resolve(LAUNCHER));
		String adapter = rootToolAdapter() + "\n" + preflightValidation();
		assertThat(launcher.indexOf("trap cleanup_invalid_preflight_buffer EXIT"))
				.isLessThan(launcher.indexOf("preflight_buffer_dir=$(\"$mktemp_candidate\""));
		Path linkBin = temp.resolve("link-bin");
		Files.createDirectory(linkBin);
		Path mktempLink = linkBin.resolve("mktemp");
		Files.createSymbolicLink(mktempLink, Path.of("/usr/bin/mktemp"));
		assertAdapterRefusal(temp.resolve("symlink-mktemp.sh"),
				withFixtureMktemp(adapter, mktempLink));

		Path selectedRoot = selectedTemporaryRoot();
		String fixtureSuffix = Integer.toUnsignedString(temp.toString().hashCode());
		Path wrongPrefix = selectedRoot.resolve("pinpop-invalid-preflight." + fixtureSuffix);
		Path wrongMode = selectedRoot.resolve(
				"pinpop-live-calibration-preflight.badmode" + fixtureSuffix);
		Path idFailure = selectedRoot.resolve(
				"pinpop-live-calibration-preflight.badid" + fixtureSuffix);
		Path signalFailure = selectedRoot.resolve(
				"pinpop-live-calibration-preflight.badsignal" + fixtureSuffix);
		assertThat(wrongPrefix).doesNotExist();
		assertThat(wrongMode).doesNotExist();
		assertThat(idFailure).doesNotExist();
		assertThat(signalFailure).doesNotExist();
		try {
			Path wrongPrefixBin = temp.resolve("wrong-prefix-bin");
			Files.createDirectory(wrongPrefixBin);
			Path wrongPrefixMktemp = executableScript(wrongPrefixBin.resolve("mktemp"),
					fakeMktemp(wrongPrefix, 0700));
			assertAdapterRefusal(temp.resolve("wrong-prefix.sh"),
					withFixtureMktemp(adapter, wrongPrefixMktemp));
			assertThat(wrongPrefix).doesNotExist();

			Path wrongModeBin = temp.resolve("wrong-mode-bin");
			Files.createDirectory(wrongModeBin);
			Path wrongModeMktemp = executableScript(wrongModeBin.resolve("mktemp"),
					fakeMktemp(wrongMode, 0755));
			assertAdapterRefusal(temp.resolve("wrong-mode.sh"),
					withFixtureMktemp(adapter, wrongModeMktemp));
			assertThat(wrongMode).doesNotExist();

			Path idFailureBin = temp.resolve("id-failure-bin");
			Files.createDirectory(idFailureBin);
			Path idFailureMktemp = executableScript(idFailureBin.resolve("mktemp"),
					fakeMktemp(idFailure, 0700));
			Path failingId = executableScript(temp.resolve("failing-id"),
					"#!/bin/sh\nexit 1\n");
			assertAdapterRefusal(temp.resolve("id-failure.sh"),
					withFixtureMktemp(adapter, idFailureMktemp)
							.replace("/usr/bin/id", failingId.toString()));
			assertThat(idFailure).doesNotExist();

			Path signalFailureBin = temp.resolve("signal-failure-bin");
			Files.createDirectory(signalFailureBin);
			Path signalFailureMktemp = executableScript(signalFailureBin.resolve("mktemp"),
					fakeMktemp(signalFailure, 0700));
			Path signalReady = temp.resolve("prevalidation-signal.ready");
			String signalledAdapter = withFixtureMktemp(adapter, signalFailureMktemp).replace(
					"\t*) cleanup_invalid_preflight_buffer; refuse ;;\nesac\npreflight_uid=",
					"\t*) cleanup_invalid_preflight_buffer; refuse ;;\nesac\n"
							+ "/usr/bin/touch '" + signalReady + "'\n"
							+ "while :; do /bin/sleep 1; done\npreflight_uid=");
			Process signalled = startAdapterHarness(
					temp.resolve("prevalidation-signal.sh"), signalledAdapter);
			awaitFiles(List.of(signalReady), 5);
			Process signal = new ProcessBuilder(
					"/bin/kill", "-TERM", Long.toString(signalled.pid())).start();
			assertThat(signal.waitFor(5, TimeUnit.SECONDS)).isTrue();
			assertThat(signal.exitValue()).isZero();
			assertSilentExit(signalled, 20, 10);
			assertThat(signalFailure).doesNotExist();
		}
		finally {
			Files.deleteIfExists(wrongPrefix);
			Files.deleteIfExists(wrongMode);
			Files.deleteIfExists(idFailure);
			Files.deleteIfExists(signalFailure);
		}
	}

	@Test
	void realCaptureAcceptsExactCapsAndLargeChildFilesButRejectsOverflowAndFiniteLimit(
			@TempDir Path temp) throws Exception {
		Path harness = temp.resolve("capture-harness.sh");
		Path childPid = temp.resolve("child.pid");
		Files.writeString(harness, captureHarness(), StandardCharsets.UTF_8);
		setPermissions(harness, 0700);
		Set<String> before = preflightDirectories();

		Process boundaries = new ProcessBuilder(
				"/bin/bash", "--noprofile", "--norc", harness.toString(),
				"boundaries", childPid.toString()).start();
		assertSilentExit(boundaries, 0, 30);
		assertThat(childPid).isRegularFile();
		long pid = Long.parseLong(Files.readString(childPid).trim());
		Process pidProbe = new ProcessBuilder("/bin/kill", "-0", Long.toString(pid)).start();
		assertThat(pidProbe.waitFor(5, TimeUnit.SECONDS)).isTrue();
		assertThat(pidProbe.exitValue()).isNotZero();

		Path forbiddenMarker = temp.resolve("finite-limit-child-ran");
		Process finite = new ProcessBuilder(
				"/bin/bash", "--noprofile", "--norc", "-c",
				"ulimit -f 64; exec /bin/bash --noprofile --norc \"$1\" finite \"$2\"",
				"finite-wrapper", harness.toString(), forbiddenMarker.toString()).start();
		assertSilentExit(finite, 20, 10);
		assertThat(forbiddenMarker).doesNotExist();
		assertThat(preflightDirectories()).isEqualTo(before);
	}

	@Test
	void realCaptureReapsNonzeroCancelledReaderAndSignalledChildrenWithoutResidue(
			@TempDir Path temp) throws Exception {
		Path harness = temp.resolve("capture-harness.sh");
		Files.writeString(harness, captureHarness(), StandardCharsets.UTF_8);
		setPermissions(harness, 0700);
		Set<String> before = preflightDirectories();

		Path nonzeroChildPid = temp.resolve("nonzero-child.pid");
		Process nonzero = new ProcessBuilder(
				"/bin/bash", "--noprofile", "--norc", harness.toString(),
				"nonzero", nonzeroChildPid.toString()).start();
		assertSilentExit(nonzero, 0, 10);
		assertRecordedProcessesGone(List.of(nonzeroChildPid));
		assertThat(preflightDirectories()).isEqualTo(before);

		Path cancelledChildPid = temp.resolve("cancelled-child.pid");
		Path cancelledReady = temp.resolve("cancelled-reader.ready");
		Process cancelledReader = new ProcessBuilder(
				"/bin/bash", "--noprofile", "--norc", harness.toString(),
				"cancel-reader", cancelledChildPid.toString(), cancelledReady.toString()).start();
		List<ProcessHandle> cancelledChildren = awaitCaptureChildren(
				cancelledReader, cancelledChildPid, cancelledReady, 5);
		long cancelledChild = Long.parseLong(Files.readString(cancelledChildPid).trim());
		ProcessHandle cancelledHandle = cancelledChildren.stream()
				.filter(handle -> handle.pid() != cancelledChild)
				.findFirst()
				.orElseThrow();
		assertThat(cancelledHandle.destroy()).isTrue();
		assertSilentExit(cancelledReader, 0, 10);
		assertThat(cancelledChildren).allMatch(handle -> !handle.isAlive());
		assertRecordedProcessesGone(List.of(cancelledChildPid));
		assertThat(preflightDirectories()).isEqualTo(before);

		for (String signal : List.of("HUP", "INT", "TERM")) {
			Path childPid = temp.resolve("signal-" + signal + "-child.pid");
			Path ready = temp.resolve("signal-" + signal + ".ready");
			Process signalled = new ProcessBuilder(
					"/bin/bash", "--noprofile", "--norc", harness.toString(),
					"signal", childPid.toString(), ready.toString())
					.start();
			List<ProcessHandle> activeChildren = awaitCaptureChildren(
					signalled, childPid, ready, 5);
			Process signalProcess = new ProcessBuilder(
					"/bin/kill", "-" + signal, Long.toString(signalled.pid())).start();
			assertThat(signalProcess.waitFor(5, TimeUnit.SECONDS)).isTrue();
			assertThat(signalProcess.exitValue()).isZero();
			assertSilentExit(signalled, 20, 10);
			assertThat(activeChildren).allMatch(handle -> !handle.isAlive());
			assertRecordedProcessesGone(List.of(childPid));
			assertThat(preflightDirectories()).isEqualTo(before);
		}
	}

	@Test
	void actualMergedApprovalValidatorHandlesA128KiBReviewedSpecInsideTheLauncher(
			@TempDir Path temp) throws Exception {
		try (MergedApprovalFixture fixture = MergedApprovalFixture.create(temp)) {
			assertThat(Files.size(fixture.reviewedSpec)).isGreaterThanOrEqualTo(131_072L);

			Process directValidator = fixture.startValidator();
			assertThat(directValidator.waitFor(30, TimeUnit.SECONDS)).isTrue();
			String validatorOutput = new String(
					directValidator.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			String validatorError = new String(
					directValidator.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
			assertThat(directValidator.exitValue()).withFailMessage(validatorError).isZero();
			assertThat(validatorOutput).contains(
					"merged approval gate passed",
					"execution validation passed");

			Process launcher = fixture.startLauncher();
			assertSilentExit(launcher, 22, 30);
			assertThat(fixture.javaMarker).exists();
			assertThat(fixture.runtimeRoot.resolve("RUN.lock")).doesNotExist();
			assertThat(fixture.runtimeRoot.resolve("report.json")).doesNotExist();
			assertThat(fixture.runtimeRoot.resolve("STOP")).doesNotExist();
			assertThat(preflightDirectories()).isEqualTo(fixture.preflightBefore);
		}
	}

	private static String captureHarness() throws IOException {
		String launcher = Files.readString(repository().resolve(LAUNCHER));
		int adapterStart = launcher.indexOf("system_executable() {");
		int adapterEnd = launcher.indexOf("\nrepository_root=", adapterStart);
		int captureStart = launcher.indexOf("[ \"$(ulimit -f)\" = unlimited ] || refuse");
		int captureEnd = launcher.indexOf("\ngit_safe() {", captureStart);
		assertThat(adapterStart).isGreaterThan(0);
		assertThat(adapterEnd).isGreaterThan(adapterStart);
		assertThat(captureStart).isGreaterThan(adapterEnd);
		assertThat(captureEnd).isGreaterThan(captureStart);
		return "#!/bin/bash\n"
				+ "set -euo pipefail\n"
				+ "umask 077\n"
				+ "refuse() { exit 20; }\n"
				+ launcher.substring(adapterStart, adapterEnd)
				+ "\n"
				+ launcher.substring(captureStart, captureEnd)
				+ "\nemit() { /usr/bin/awk -v n=\"$1\" 'BEGIN { for (i=0; i<n; i++) printf \"x\" }'; }\n"
				+ "case \"$1\" in\n"
				+ "  finite) /usr/bin/touch \"$2\"; exit 90 ;;\n"
				+ "  nonzero) if capture_bounded 4096 /bin/bash -c 'printf \"%s\\n\" \"$$\" > \"$1\"; printf ok; exit 7' child \"$2\"; then exit 100; fi; exit 0 ;;\n"
				+ "  cancel-reader) if capture_bounded 4096 /bin/bash -c 'printf \"%s\\n\" \"$$\" > \"$1\"; : > \"$2\"; trap \"\" TERM; while :; do :; done' child \"$2\" \"$3\"; then exit 101; fi; exit 0 ;;\n"
				+ "  signal) capture_bounded 4096 /bin/bash -c 'printf \"%s\\n\" \"$$\" > \"$1\"; : > \"$2\"; trap \"\" TERM; while :; do :; done' child \"$2\" \"$3\"; exit 102 ;;\n"
				+ "  boundaries)\n"
				+ "    capture_bounded 4096 emit 4096 || exit 91\n"
				+ "    [ \"${#captured_output}\" -eq 4096 ] || exit 92\n"
				+ "    if capture_bounded 4096 emit 4097; then exit 93; fi\n"
				+ "    capture_bounded 32768 emit 32768 || exit 94\n"
				+ "    [ \"${#captured_output}\" -eq 32768 ] || exit 95\n"
				+ "    if capture_bounded 32768 emit 32769; then exit 96; fi\n"
				+ "    if capture_bounded 32768 emit 262144; then exit 97; fi\n"
				+ "    if capture_bounded 32768 /bin/bash -c 'printf \"%s\\n\" \"$$\" > \"$1\"; trap \"\" TERM; while :; do printf xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx; done' child \"$2\"; then exit 98; fi\n"
				+ "    exit 0 ;;\n"
				+ "  *) exit 99 ;;\n"
				+ "esac\n";
	}

	private static String rootToolAdapter() throws IOException {
		String launcher = Files.readString(repository().resolve(LAUNCHER));
		int start = launcher.indexOf("system_executable() {");
		int end = launcher.indexOf("\nrepository_root=", start);
		assertThat(start).isGreaterThan(0);
		assertThat(end).isGreaterThan(start);
		return launcher.substring(start, end);
	}

	private static String preflightValidation() throws IOException {
		String launcher = Files.readString(repository().resolve(LAUNCHER));
		int start = launcher.indexOf("preflight_buffer_dir=\n");
		int end = launcher.indexOf("\ncapture_sequence=0", start);
		assertThat(start).isGreaterThan(0);
		assertThat(end).isGreaterThan(start);
		return launcher.substring(start, end);
	}

	private static String withFixtureMktemp(String adapter, Path executable) {
		String fixturePath = executable.toString();
		return adapter
				.replace("PATH=/usr/bin:/bin", "PATH=" + executable.getParent() + ":/usr/bin:/bin")
				.replace("/usr/bin/mktemp|/bin/mktemp", fixturePath);
	}

	private static String fakeMktemp(Path result, int mode) {
		return "#!/bin/sh\n/bin/mkdir '" + result + "'\n/bin/chmod "
				+ Integer.toOctalString(mode) + " '" + result + "'\nprintf '%s\\n' '"
				+ result + "'\n";
	}

	private static Path executableScript(Path path, String source) throws IOException {
		Files.writeString(path, source, StandardCharsets.UTF_8);
		setPermissions(path, 0700);
		return path;
	}

	private static void assertAdapterRefusal(Path harness, String adapter) throws Exception {
		assertSilentExit(startAdapterHarness(harness, adapter), 20, 10);
	}

	private static Process startAdapterHarness(Path harness, String adapter) throws Exception {
		Files.writeString(harness,
				"#!/bin/bash\nset -euo pipefail\numask 077\nrefuse() { exit 20; }\n"
						+ adapter + "\nexit 0\n",
				StandardCharsets.UTF_8);
		setPermissions(harness, 0700);
		return new ProcessBuilder(
				"/bin/bash", "--noprofile", "--norc", harness.toString()).start();
	}

	private static Set<String> preflightDirectories() throws IOException {
		try (var entries = Files.list(selectedTemporaryRoot())) {
			return entries
					.map(path -> path.getFileName().toString())
					.filter(name -> name.startsWith("pinpop-live-calibration-preflight."))
					.collect(java.util.stream.Collectors.toUnmodifiableSet());
		}
	}

	private static Path selectedTemporaryRoot() throws IOException {
		for (Path candidate : List.of(Path.of("/private/tmp"), Path.of("/tmp"))) {
			if (Files.isDirectory(candidate, NOFOLLOW_LINKS)
					&& !Files.isSymbolicLink(candidate)) {
				return candidate;
			}
		}
		throw new IOException("supported temporary root unavailable");
	}

	private static void awaitFiles(List<Path> paths, int timeoutSeconds) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
		while (System.nanoTime() < deadline) {
			if (paths.stream().allMatch(LiveCalibrationLauncherOutputCaptureRecoveryTest::readyFile)) {
				return;
			}
			Thread.sleep(10);
		}
		assertThat(paths).allMatch(LiveCalibrationLauncherOutputCaptureRecoveryTest::readyFile);
	}

	private static boolean readyFile(Path path) {
		try {
			return Files.isRegularFile(path)
					&& (path.getFileName().toString().endsWith(".ready") || Files.size(path) > 0);
		} catch (IOException ignored) {
			return false;
		}
	}

	private static List<ProcessHandle> awaitCaptureChildren(
			Process harness, Path childPid, Path ready, int timeoutSeconds) throws Exception {
		awaitFiles(List.of(childPid, ready), timeoutSeconds);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
		while (System.nanoTime() < deadline) {
			List<ProcessHandle> children = harness.children().toList();
			if (children.size() == 2) return children;
			Thread.sleep(10);
		}
		List<ProcessHandle> children = harness.children().toList();
		assertThat(children).hasSize(2);
		return children;
	}

	private static void assertRecordedProcessesGone(List<Path> pidFiles) throws Exception {
		for (Path pidFile : pidFiles) {
			assertThat(pidFile).isRegularFile();
			long pid = Long.parseLong(Files.readString(pidFile).trim());
			Process pidProbe = new ProcessBuilder("/bin/kill", "-0", Long.toString(pid)).start();
			assertThat(pidProbe.waitFor(5, TimeUnit.SECONDS)).isTrue();
			assertThat(pidProbe.exitValue()).isNotZero();
		}
	}

	private static int occurrences(String text, String needle) {
		int count = 0;
		int offset = 0;
		while ((offset = text.indexOf(needle, offset)) >= 0) {
			count++;
			offset += needle.length();
		}
		return count;
	}

	private static Path repository() {
		return Path.of("").toAbsolutePath().normalize().getParent();
	}

	private static void assertSilentExit(Process process, int expected, int timeoutSeconds)
			throws Exception {
		assertThat(process.waitFor(timeoutSeconds, TimeUnit.SECONDS)).isTrue();
		byte[] stdout = process.getInputStream().readAllBytes();
		byte[] stderr = process.getErrorStream().readAllBytes();
		assertThat(process.exitValue())
				.withFailMessage(new String(stderr, StandardCharsets.UTF_8))
				.isEqualTo(expected);
		assertThat(stdout).isEmpty();
		assertThat(stderr).isEmpty();
	}

	private static void setPermissions(Path path, int mode) throws IOException {
		EnumSet<PosixFilePermission> permissions = EnumSet.noneOf(PosixFilePermission.class);
		if ((mode & 0400) != 0) permissions.add(PosixFilePermission.OWNER_READ);
		if ((mode & 0200) != 0) permissions.add(PosixFilePermission.OWNER_WRITE);
		if ((mode & 0100) != 0) permissions.add(PosixFilePermission.OWNER_EXECUTE);
		Files.setPosixFilePermissions(path, permissions);
	}

	private static String sha256(Path file) throws Exception {
		return sha256(Files.readAllBytes(file));
	}

	private static String sha256(byte[] bytes) throws Exception {
		return "sha256:" + HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(bytes));
	}

	private static final class MergedApprovalFixture implements AutoCloseable {

		private final Path repository;
		private final Path reviewedSpec;
		private final Path runtimeRoot;
		private final Path javaHome;
		private final Path javaMarker;
		private final Path node;
		private final String executionId;
		private final String recordPath;
		private final Set<String> preflightBefore;

		private MergedApprovalFixture(
				Path repository,
				Path reviewedSpec,
				Path runtimeRoot,
				Path javaHome,
				Path javaMarker,
				Path node,
				String executionId,
				String recordPath,
				Set<String> preflightBefore) {
			this.repository = repository;
			this.reviewedSpec = reviewedSpec;
			this.runtimeRoot = runtimeRoot;
			this.javaHome = javaHome;
			this.javaMarker = javaMarker;
			this.node = node;
			this.executionId = executionId;
			this.recordPath = recordPath;
			this.preflightBefore = preflightBefore;
		}

		private static MergedApprovalFixture create(Path temp) throws Exception {
			Path source = repository();
			Path syntheticRepository = temp.resolve("repository");
			Files.createDirectories(syntheticRepository);
			git(syntheticRepository, null, "init", "-q");
			git(syntheticRepository, null, "config", "user.name", "PinPop Fixture");
			git(syntheticRepository, null, "config", "user.email", "fixture@invalid.local");
			git(syntheticRepository, null, "config", "commit.gpgSign", "false");

			Files.writeString(
					syntheticRepository.resolve("implementation.txt"),
					"implementation fixture\n", StandardCharsets.UTF_8);
			git(syntheticRepository, null, "add", "implementation.txt");
			git(syntheticRepository, "2026-07-16T23:58:00Z", "commit", "-qm", "implement fixture");
			String implementationRef = gitOutput(
					syntheticRepository, null, "rev-parse", "HEAD").trim();

			Path executionRoot = syntheticRepository.resolve("docs/executions");
			Path featureRoot = syntheticRepository.resolve("docs/specs/features").resolve(FEATURE);
			Files.createDirectories(executionRoot.resolve(FEATURE));
			Files.createDirectories(featureRoot.resolve("work-items"));
			Files.createDirectories(syntheticRepository.resolve("scripts/harness"));
			Files.createDirectories(syntheticRepository.resolve("scripts"));
			Files.copy(source.resolve("docs/executions/README.md"), executionRoot.resolve("README.md"));
			Files.copy(
					source.resolve("docs/executions/execution.template.md"),
					executionRoot.resolve("execution.template.md"));
			Files.copy(
					source.resolve("scripts/harness/validate-executions.sh"),
					syntheticRepository.resolve("scripts/harness/validate-executions.sh"));
			setPermissions(
					syntheticRepository.resolve("scripts/harness/validate-executions.sh"), 0700);
			Files.copy(source.resolve("scripts/harness/document-projections.mjs"),
					syntheticRepository.resolve("scripts/harness/document-projections.mjs"));
			Path launcher = syntheticRepository.resolve(LAUNCHER);
			Files.copy(source.resolve(LAUNCHER), launcher);
			setPermissions(launcher, 0700);

			StringBuilder spec = new StringBuilder()
					.append("# Spec: Large Live Calibration Fixture\n\n")
					.append("Status: Reviewed\n")
					.append("Change class: high-risk\n")
					.append("Approval: Approved\n")
					.append("Approved by: spec-approver\n")
					.append("Approved at: 2026-07-16T23:55:00Z\n")
					.append("Approval reference: spec-approval-123\n")
					.append("Implementation ref: ").append(implementationRef).append('\n')
					.append("Execution approval: Pending\n")
					.append("Review result: Pass\n")
					.append("Reviewed by: spec-reviewer\n")
					.append("Reviewed at: 2026-07-17T00:00:00Z\n\n")
					.append("## Large Fixture Payload\n\n");
			while (spec.toString().getBytes(StandardCharsets.UTF_8).length < 140_000) {
				spec.append("- source-free-reviewed-spec-padding-0123456789abcdef\n");
			}
			Path reviewedSpec = featureRoot.resolve("spec.md");
			Files.writeString(reviewedSpec, spec, StandardCharsets.UTF_8);
			Files.writeString(featureRoot.resolve("review.md"), String.join("\n",
					"# Review: Large Live Calibration Fixture",
					"", "Status: Complete", "Result: Pass", "Feature slug: `" + FEATURE + "`",
					"Change class: high-risk", "Reviewed by: spec-reviewer",
					"Implementation ref: " + implementationRef, ""), StandardCharsets.UTF_8);
			Files.writeString(
					featureRoot.resolve("work-items/run.md"),
					String.join("\n", "# Work Item: Run", "", "Status: Merged",
							"Feature slug: `" + FEATURE + "`", "Work ID: `run`",
							"Merged ref: " + implementationRef, ""),
					StandardCharsets.UTF_8);
			git(syntheticRepository, null, "add", "docs", "scripts");
			git(syntheticRepository, "2026-07-17T00:05:00Z", "commit", "-qm", "review spec");
			String specRef = gitOutput(syntheticRepository, null, "rev-parse", "HEAD").trim();

			String executionId = "calibration-15-v9"
					+ Integer.toUnsignedString(temp.toString().hashCode());
			String recordPath = "docs/executions/" + FEATURE + "/" + executionId + ".md";
			Path record = syntheticRepository.resolve(recordPath);
			String outerCommand = outerCommand(executionId, recordPath);
			Path node = executableOnPath("node");
			String nodeVersion = processOutput(node.toString(), "--version").trim();
			Path javaHome = temp.resolve("approved-java");
			Path javaMarker = temp.resolve("java-executed");
			Files.createDirectories(javaHome.resolve("bin"));
			Path fakeJava = javaHome.resolve("bin/java");
			Files.writeString(fakeJava,
					"#!/bin/sh\n/usr/bin/touch '" + javaMarker + "'\nexit 22\n",
					StandardCharsets.UTF_8);
			setPermissions(fakeJava, 0700);

			Path runtimeRoot = selectedTemporaryRoot()
					.resolve("pinpop-live-calibration").resolve(executionId);
			assertThat(runtimeRoot).doesNotExist();
			Path bundleRoot = runtimeRoot.resolve("bundle");
			Files.createDirectories(bundleRoot.resolve("lib"));
			setPermissions(runtimeRoot, 0700);
			Path runner = bundleRoot.resolve("runner.jar");
			Path library = bundleRoot.resolve("lib/fixture.jar");
			Files.writeString(runner, "runner", StandardCharsets.UTF_8);
			Files.writeString(library, "library", StandardCharsets.UTF_8);
			setPermissions(runner, 0400);
			setPermissions(library, 0400);
			String bundleManifest = String.join("\n",
					"format=pinpop.place-resolution-live-calibration-bundle/v1",
					"specRef=" + specRef,
					"implementationRef=" + implementationRef,
					"protocolVersion=pinpop.place-resolution-live-calibration-runner/v1",
					"runnerMembership=sourceSets.main.output+closed-live-test-output",
					"libraryConfiguration=runtimeClasspath-external-jars",
					"fileCount=2",
					row("lib/fixture.jar", library),
					row("runner.jar", runner)) + "\n";
			Path bundleManifestPath = bundleRoot.resolve("bundle-manifest-v1.txt");
			Files.writeString(bundleManifestPath, bundleManifest, StandardCharsets.UTF_8);
			setPermissions(bundleManifestPath, 0400);
			setPermissions(bundleRoot.resolve("lib"), 0500);
			setPermissions(bundleRoot, 0500);
			Path urlManifest = runtimeRoot.resolve("manifest.json");
			Files.writeString(urlManifest, "{\"fixture\":true}\n", StandardCharsets.UTF_8);
			setPermissions(urlManifest, 0600);

			String providerTuple = "{\"EXTRACTION_PROVIDERS_ENABLED\":true,"
					+ "\"APIFY_ENABLED\":true,\"APIFY_ACTOR_BUILD\":\"1.2.3\","
					+ "\"APIFY_MAX_TOTAL_CHARGE_USD\":\"0.05\","
					+ "\"MODEL_INFERENCE_ENABLED\":true,\"PLACE_RESOLUTION_ENABLED\":true,"
					+ "\"KAKAO_LOCAL_ENABLED\":true}";
			String bindings = String.join("\n",
					"bindingVersion: pinpop.place-resolution-live-calibration-execution-binding/v1",
					"executionId: " + executionId,
					"specRef: " + specRef,
					"implementationRef: " + implementationRef,
					"protocolVersion: pinpop.place-resolution-live-calibration-runner/v1",
					"bundleTreeSha256: " + sha256(bundleManifestPath),
					"manifestSha256: " + sha256(urlManifest),
					"launcherSha256: " + sha256(launcher),
					"validatorNodeVersion: " + nodeVersion,
					"validatorNodeBinarySha256: " + sha256(node),
					"javaRuntimeId: synthetic-java",
					"javaBinarySha256: " + sha256(fakeJava),
					"providerConfigCanonicalTuple: " + providerTuple,
					"providerConfigSha256: "
							+ sha256((providerTuple + "\n").getBytes(StandardCharsets.UTF_8)));
			Files.writeString(record,
					executionRecord("Prepared", executionId, specRef, outerCommand, bindings, false),
					StandardCharsets.UTF_8);
			git(syntheticRepository, null, "add", recordPath);
			git(syntheticRepository, "2026-07-17T00:15:00Z", "commit", "-qm", "review command");
			Files.writeString(record,
					executionRecord("Approved", executionId, specRef, outerCommand, bindings, true),
					StandardCharsets.UTF_8);
			git(syntheticRepository, null, "add", recordPath);
			git(syntheticRepository, "2026-07-17T00:25:00Z", "commit", "-qm", "approve execution");
			String approvalRef = gitOutput(syntheticRepository, null, "rev-parse", "HEAD").trim();
			git(syntheticRepository, null, "update-ref", "refs/remotes/origin/develop", approvalRef);

			return new MergedApprovalFixture(
					syntheticRepository, reviewedSpec, runtimeRoot, javaHome, javaMarker, node,
					executionId, recordPath, preflightDirectories());
		}

		private Process startValidator() throws IOException {
			ProcessBuilder builder = new ProcessBuilder(
					"/bin/bash", "--noprofile", "--norc",
					"scripts/harness/validate-executions.sh", "--require-merged-approved",
					this.recordPath).directory(this.repository.toFile());
			Map<String, String> environment = builder.environment();
			environment.keySet().removeIf(name -> name.startsWith("PINPOP_"));
			environment.put("PATH", this.node.getParent() + ":/usr/bin:/bin");
			return builder.start();
		}

		private Process startLauncher() throws IOException {
			ProcessBuilder builder = new ProcessBuilder(
					outerCommandList(this.executionId, this.recordPath))
					.directory(this.repository.toFile());
			Map<String, String> environment = builder.environment();
			environment.keySet().removeIf(name -> name.startsWith("PINPOP_"));
			environment.put("PATH", this.node.getParent() + ":/usr/bin:/bin");
			environment.put("JAVA_HOME", this.javaHome.toString());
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
			deleteExactTree(this.runtimeRoot);
		}
	}

	private static String executionRecord(
			String status,
			String executionId,
			String specRef,
			String command,
			String bindings,
			boolean approved) {
		return String.join("\n",
				"# Execution: " + executionId,
				"", "Status: " + status, "Feature slug: `" + FEATURE + "`",
				"Execution ID: `" + executionId + "`", "Spec ref: " + specRef,
				"Created at: 2026-07-17T00:06:00Z",
				"Target: source-free/live-calibration-fixture",
				"Execution scope: Exercise one source-free launcher fixture",
				"Execution command: " + command,
				"Command reviewed by: command-reviewer",
				"Command reviewed at: 2026-07-17T00:10:00Z",
				"Command review reference: command-review-123",
				"Execution approval: " + (approved ? "Approved" : "Pending"),
				"Execution approved by: " + (approved ? "human-approver" : "TODO"),
				"Execution approved at: " + (approved ? "2026-07-17T00:20:00Z" : "TODO"),
				"Execution approval reference: " + (approved ? "approval-456" : "TODO"),
				"Approval commit: TODO", "Execution actor: TODO", "Started at: TODO",
				"Finished at: TODO", "Exit code: TODO", "Result: Pending",
				"Result reference: TODO", "", "## Intent", "",
				"Exercise the source-free merged approval fixture.", "", "## Preconditions", "",
				"```text", bindings, "```", "", "## Rollback Plan", "",
				"- Remove only the exact source-free fixture paths.", "", "## Verification Plan", "",
				"- Require the merged gate and exact launcher completion marker.", "",
				"## Secret Boundary", "", "- No secret or Provider input is used.", "",
				"## Result Summary", "", "Pending until execution.", "",
				"## Verification Evidence", "", "Pending until execution.", "",
				"## External-State Impact", "", "Pending until execution.", "",
				"## Next Action", "", "Pending until execution.", "");
	}

	private static String row(String relative, Path file) throws Exception {
		return relative + "\t0400\t" + Files.size(file) + "\t" + sha256(file);
	}

	private static Path executableOnPath(String name) throws IOException {
		String path = System.getenv("PATH");
		for (String entry : path.split(":")) {
			Path candidate = Path.of(entry).resolve(name);
			if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return candidate;
		}
		throw new IOException("required executable not found: " + name);
	}

	private static String processOutput(String... command) throws Exception {
		Process process = new ProcessBuilder(command).start();
		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
		assertThat(process.exitValue()).withFailMessage(stderr).isZero();
		return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
	}

	private static String outerCommand(String executionId, String recordPath) {
		return String.join(" ", outerCommandList(executionId, recordPath));
	}

	private static List<String> outerCommandList(String executionId, String recordPath) {
		List<String> command = new ArrayList<>(List.of(
				"/usr/bin/env",
				"-u", "BASH_ENV", "-u", "ENV", "-u", "SHELLOPTS", "-u", "BASHOPTS",
				"-u", "CDPATH", "-u", "GLOBIGNORE", "-u", "POSIXLY_CORRECT",
				"-u", "NODE_OPTIONS", "-u", "NODE_PATH", "-u", "JDK_JAVA_OPTIONS",
				"-u", "JAVA_TOOL_OPTIONS", "-u", "_JAVA_OPTIONS", "-u", "CLASSPATH",
				"-u", "LD_PRELOAD", "-u", "LD_LIBRARY_PATH", "-u", "DYLD_INSERT_LIBRARIES",
				"-u", "DYLD_LIBRARY_PATH", "-u", "PINPOP_ROOT_DIR",
				"-u", "PINPOP_EXECUTION_ROOT", "-u", "PINPOP_BASE_REF", "-u", "GIT_DIR",
				"-u", "GIT_WORK_TREE", "-u", "GIT_INDEX_FILE", "-u", "GIT_OBJECT_DIRECTORY",
				"-u", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "-u", "GIT_CEILING_DIRECTORIES",
				"-u", "GIT_CONFIG_GLOBAL", "-u", "GIT_CONFIG_SYSTEM", "-u", "GIT_CONFIG_COUNT",
				"-u", "GIT_CONFIG_PARAMETERS", "-u", "GIT_EXEC_PATH", "-u", "HTTP_PROXY",
				"-u", "HTTPS_PROXY", "-u", "ALL_PROXY", "-u", "NO_PROXY",
				"-u", "http_proxy", "-u", "https_proxy", "-u", "all_proxy", "-u", "no_proxy",
				"/bin/bash", "--noprofile", "--norc", "-p", LAUNCHER,
				"--arm=LIVE_PROVIDER_CALLS_APPROVED", "--execution-id=" + executionId,
				"--execution-record=" + recordPath));
		return command;
	}

	private static void git(Path repository, String date, String... arguments) throws Exception {
		gitOutput(repository, date, arguments);
	}

	private static String gitOutput(Path repository, String date, String... arguments)
			throws Exception {
		List<String> command = new ArrayList<>();
		command.add("/usr/bin/git");
		command.addAll(List.of(arguments));
		ProcessBuilder builder = new ProcessBuilder(command).directory(repository.toFile());
		if (date != null) {
			builder.environment().put("GIT_AUTHOR_DATE", date);
			builder.environment().put("GIT_COMMITTER_DATE", date);
		}
		Process process = builder.start();
		assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue();
		String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
		assertThat(process.exitValue()).withFailMessage(stderr).isZero();
		return stdout;
	}

	private static void deleteExactTree(Path root) throws IOException {
		if (!Files.exists(root)) return;
		try (var paths = Files.walk(root)) {
			List<Path> owned = paths.toList();
			for (Path path : owned) {
				if (Files.isDirectory(path)) setPermissions(path, 0700);
				else setPermissions(path, 0600);
			}
			for (Path path : owned.stream().sorted(Comparator.reverseOrder()).toList()) {
				Files.delete(path);
			}
		}
	}
}
