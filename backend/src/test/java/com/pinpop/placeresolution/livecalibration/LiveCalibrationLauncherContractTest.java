package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveCalibrationLauncherContractTest {

	private static final String EXECUTION_ID = "calibration-15-v999999";
	private static final String RECORD =
			"docs/executions/place-resolution-live-provider-timing-calibration/"
					+ EXECUTION_ID + ".md";
	private static final String SHORT_LAUNCHER =
			"scripts/run-place-resolution-live-calibration.sh";
	private static final String FORMER_LONG_LAUNCHER =
			"scripts/run-place-resolution-live-provider-timing-calibration.sh";

	@Test
	void invalidLauncherArgumentsRefuseSilentlyWithExactExit20() throws Exception {
		Path repository = repository();
		Process process = new ProcessBuilder(
				"/bin/bash", SHORT_LAUNCHER, "--wrong")
				.directory(repository.toFile())
				.start();

		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(20);
		assertThat(process.getInputStream().readAllBytes()).isEmpty();
		assertThat(process.getErrorStream().readAllBytes()).isEmpty();
	}

	@Test
	void correctedBashOrderAndCanonicalShortPathReachControlledLauncherRefusal()
			throws Exception {
		Process process = start(repository(), exactOuterCommand(SHORT_LAUNCHER));

		assertSilentExit(process, 20);
	}

	@Test
	void formerInvalidBashOptionOrderStopsBeforeTheLauncherWithExit2() throws Exception {
		List<String> command = new ArrayList<>(sanitizedEnvPrefix());
		command.addAll(List.of(
				"/bin/bash", "-p", "--noprofile", "--norc", SHORT_LAUNCHER,
				"--arm=LIVE_PROVIDER_CALLS_APPROVED",
				"--execution-id=" + EXECUTION_ID,
				"--execution-record=" + RECORD));

		Process process = start(repository(), command);

		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(2);
		assertThat(process.getInputStream().readAllBytes()).isEmpty();
	}

	@Test
	void nonexistentFormerLongPathStopsBeforeTheLauncherWithExit127() throws Exception {
		Process process = start(repository(), exactOuterCommand(FORMER_LONG_LAUNCHER));

		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(127);
		assertThat(process.getInputStream().readAllBytes()).isEmpty();
		assertThat(repository().resolve(FORMER_LONG_LAUNCHER)).doesNotExist();
	}

	@Test
	void alternateExistingLauncherPathEntersBodyAndRefusesWithExit20(@TempDir Path temp)
			throws Exception {
		Path alternate = temp.resolve("alternate-launcher.sh");
		Files.copy(repository().resolve(SHORT_LAUNCHER), alternate,
				StandardCopyOption.COPY_ATTRIBUTES);
		alternate.toFile().setExecutable(true, true);

		List<String> command = new ArrayList<>(sanitizedEnvPrefix());
		command.addAll(List.of(
				"/bin/bash", "--noprofile", "--norc", "-p", alternate.toString(),
				"--arm=LIVE_PROVIDER_CALLS_APPROVED",
				"--execution-id=" + EXECUTION_ID,
				"--execution-record=" + RECORD));

		assertSilentExit(start(repository(), command), 20);
	}

	@Test
	void exactOuterSanitizerPreventsPreBodyBashEnvironmentInjection(@TempDir Path temp)
			throws Exception {
		Path marker = temp.resolve("must-not-exist");
		Path bashEnvironment = temp.resolve("injected.sh");
		Files.writeString(bashEnvironment, "touch '" + marker + "'\n");
		ProcessBuilder builder = new ProcessBuilder(exactOuterCommand(SHORT_LAUNCHER))
				.directory(repository().toFile());
		builder.environment().put("BASH_ENV", bashEnvironment.toString());
		builder.environment().put("NODE_OPTIONS", "--require=/must/not/load.js");

		assertSilentExit(builder.start(), 20);
		assertThat(marker).doesNotExist();
	}

	@Test
	void sanitizedPathNodeShadowIsRejectedBeforeTheApprovedCandidateRuns(@TempDir Path temp)
			throws Exception {
		Path approvedDirectory = temp.resolve("approved");
		Path shadowDirectory = temp.resolve("system-shadow");
		Files.createDirectories(approvedDirectory);
		Files.createDirectories(shadowDirectory);
		Path approved = approvedDirectory.resolve("node");
		Path shadow = shadowDirectory.resolve("node");
		Files.writeString(approved, "#!/bin/sh\nexit 0\n");
		Files.writeString(shadow, "#!/bin/sh\nexit 0\n");
		approved.toFile().setExecutable(true, true);
		shadow.toFile().setExecutable(true, true);

		String gate = "node_candidate=$1; PATH=$2:$3; export PATH; "
				+ "[ \"$(type -P node 2>/dev/null)\" = \"$node_candidate\" ] || exit 20";
		Process process = new ProcessBuilder(
				"/bin/bash", "--noprofile", "--norc", "-p", "-c", gate, "gate",
				approved.toString(), shadowDirectory.toString(), approvedDirectory.toString())
				.start();

		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(20);
		assertThat(Files.readString(repository().resolve(SHORT_LAUNCHER))).contains(
				"[ \"$(type -P node 2>/dev/null)\" = \"$node_candidate\" ] || refuse");
	}

	@Test
	void JavaOuterEntrypointPreservesProtocolExit20WithoutOutput() throws Exception {
		String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
		Process process = new ProcessBuilder(
				java,
				"-cp",
				System.getProperty("java.class.path"),
				LiveProviderTimingCalibrationMain.class.getName(),
				"--wrong")
				.directory(Path.of("").toAbsolutePath().normalize().toFile())
				.start();

		assertSilentExit(process, 20);
	}

	@Test
	void reportIntegrityFailureMapsTo22AndOtherEscapedStateFailureIsDefect1() {
		assertThat(LiveProviderTimingCalibrationMain.topLevelExit(
				new LiveCalibrationRunState.StateFailure(
						LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED)))
				.isEqualTo(22);
		assertThat(LiveProviderTimingCalibrationMain.topLevelExit(
				new LiveCalibrationRunState.StateFailure(
						LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID)))
				.isEqualTo(1);
	}

	@Test
	void JavaEntrypointRejectsMalformedCliBeforeEnvironmentOrFilesystemAccess() {
		assertThatThrownBy(() -> LiveProviderTimingCalibrationMain.execute(
				new String[] { "--wrong" }, key -> {
					throw new AssertionError("environment must not be read");
				}))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class)
				.hasMessage("launcher argument mismatch");
	}

	@Test
	void fixedRootHostStatAndMktempContractsAreClosedAcrossShellGradleAndJava()
			throws Exception {
		String launcher = Files.readString(repository().resolve(SHORT_LAUNCHER));
		String build = Files.readString(repository().resolve("backend/build.gradle"));
		Path selected = LiveCalibrationProtocol.selectTemporaryRoot();
		Path expected = Files.isDirectory(Path.of("/private/tmp"),
				java.nio.file.LinkOption.NOFOLLOW_LINKS)
				&& !Files.isSymbolicLink(Path.of("/private/tmp"))
				? Path.of("/private/tmp") : Path.of("/tmp");

		assertThat(selected).isEqualTo(expected);
		assertThat(LiveCalibrationProtocol.runtimeRoot(EXECUTION_ID)).isEqualTo(
				selected.resolve("pinpop-live-calibration").resolve(EXECUTION_ID));
		assertThat(LiveCalibrationProtocol.statValue("mode", selected)).matches("[0-9]+");
		assertThatThrownBy(() -> LiveCalibrationProtocol.statValue("path", selected))
				.isInstanceOf(LiveCalibrationProtocol.ProtocolFailure.class);
		assertThat(launcher).contains(
				"for candidate_root in /private/tmp /tmp",
				"case \"$host_family\" in Darwin|Linux)",
				"Darwin:nlink) format=%l",
				"Linux:nlink) format=%h",
				"case \"$mktemp_candidate\" in /usr/bin/mktemp|/bin/mktemp)",
				"${selected_root}/pinpop-live-calibration-preflight.XXXXXXXX",
				"runtime_root=\"${selected_root}/pinpop-live-calibration/${execution_id}\"");
		assertThat(build).contains(
				"for (String value : ['/private/tmp', '/tmp'])",
				"host == 'Darwin' ? '-f' : '-c'",
				"new File(selectedRoot,");
		assertThat(launcher + build).doesNotContain(
				"${TMPDIR}", "${TMP}", "${TEMP}", "System.getenv('TMP");
	}

	@Test
	void launcherClosesTheBundleHeaderAndBoundsChildOutputBeforeJavaExec() throws Exception {
		String launcher = Files.readString(repository().resolve(SHORT_LAUNCHER));
		int manifestLoop = launcher.indexOf("while IFS= read -r manifest_line");
		int javaExec = launcher.indexOf("exec \"$JAVA_HOME/bin/java\"");

		assertThat(manifestLoop).isGreaterThan(0).isLessThan(javaExec);
		assertThat(launcher.substring(manifestLoop, javaExec)).contains(
				"format=pinpop.place-resolution-live-calibration-bundle/v1",
				"specRef=${spec_ref}",
				"implementationRef=${implementation_ref}",
				"protocolVersion=${protocol_version}",
				"runnerMembership=sourceSets.main.output+closed-live-test-output",
				"libraryConfiguration=runtimeClasspath-external-jars",
				"[ \"$runner_row_count\" -eq 1 ]");
		assertThat(launcher).contains(
				"capture_bounded 32768 git_safe status",
				"capture_bounded 32768 /usr/bin/env -u APIFY_API_TOKEN");
		assertThat(launcher.indexOf("capture_bounded 32768 /usr/bin/env"))
				.isLessThan(javaExec);
	}

	@Test
	void bundlePreparationRequiresOfflineSingleUseAndGloballySortsManifestRows()
			throws Exception {
		String build = Files.readString(repository().resolve("backend/build.gradle"));
		int validator = build.indexOf("def validateLiveCalibrationBundleInputs");
		int isolatedCompile = build.indexOf("def registerLiveCalibrationCompilation");
		int manifest = build.indexOf("def materializeManifest");

		assertThat(validator).isGreaterThan(0).isLessThan(isolatedCompile);
		assertThat(build.substring(validator, isolatedCompile)).contains(
				"gradle.startParameter.offline",
				"org.gradle.launcher.daemon.server.scaninfo.DaemonScanInfo",
				"!daemonScanInfo.singleUse");
		assertThat(build.substring(manifest)).contains(
				"def paths = ['runner.jar'] + externalJars.collect",
				"utf8Sort(paths)");
	}

	private static Path repository() {
		return Path.of("").toAbsolutePath().normalize().getParent();
	}

	private static Process start(Path repository, List<String> command) throws Exception {
		return new ProcessBuilder(command).directory(repository.toFile()).start();
	}

	private static void assertSilentExit(Process process, int expected) throws Exception {
		assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
		assertThat(process.exitValue()).isEqualTo(expected);
		assertThat(process.getInputStream().readAllBytes()).isEmpty();
		assertThat(process.getErrorStream().readAllBytes()).isEmpty();
	}

	private static List<String> exactOuterCommand(String launcher) {
		List<String> command = new ArrayList<>(sanitizedEnvPrefix());
		command.addAll(List.of(
				"/bin/bash", "--noprofile", "--norc", "-p", launcher,
				"--arm=LIVE_PROVIDER_CALLS_APPROVED",
				"--execution-id=" + EXECUTION_ID,
				"--execution-record=" + RECORD));
		return command;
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
