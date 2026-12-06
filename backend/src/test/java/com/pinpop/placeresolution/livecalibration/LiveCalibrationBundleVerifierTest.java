package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveCalibrationBundleVerifierTest {

	@Test
	void exactBundlePassesAndAnUnmanifestedEntryFailsClosed(@TempDir Path parent)
			throws Exception {
		Fixture fixture = fixture(parent.resolve("valid"));

		LiveCalibrationBundleVerifier.VerifiedBundle verified =
				LiveCalibrationBundleVerifier.verify(fixture.bundle, fixture.binding);

		assertThat(verified.runnerJar())
				.isEqualTo(fixture.bundle.resolve("runner.jar").toAbsolutePath());
		assertThat(verified.libraries())
				.containsExactly(fixture.lib.resolve("a.jar").toAbsolutePath());

		setMode(fixture.bundle, PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE);
		Files.writeString(fixture.bundle.resolve("extra"), "drift");
		setMode(fixture.bundle, PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_EXECUTE);
		assertThatThrownBy(() -> LiveCalibrationBundleVerifier.verify(
				fixture.bundle, fixture.binding))
				.isInstanceOf(LiveCalibrationBundleVerifier.BundleFailure.class);
	}

	@Test
	void headerAndRowOrderDriftFailEvenWhenTheManifestDigestIsRebound(@TempDir Path parent)
			throws Exception {
		Fixture header = fixture(parent.resolve("header"));
		String headerBytes = new String(header.manifestBytes, StandardCharsets.UTF_8)
				.replace("format=" + LiveCalibrationProtocol.BUNDLE_VERSION,
						"format=unknown");
		rewriteManifest(header, headerBytes);
		assertThatThrownBy(() -> LiveCalibrationBundleVerifier.verify(
				header.bundle,
				bindingWithBundle(LiveCalibrationProtocol.sha256(
						headerBytes.getBytes(StandardCharsets.UTF_8)))))
				.isInstanceOf(LiveCalibrationBundleVerifier.BundleFailure.class);

		Fixture order = fixture(parent.resolve("order"));
		String ordered = new String(order.manifestBytes, StandardCharsets.UTF_8);
		int rows = ordered.indexOf("lib/a.jar");
		String prefix = ordered.substring(0, rows);
		String[] rowLines = ordered.substring(rows).split("\n");
		String reversed = prefix + rowLines[1] + "\n" + rowLines[0] + "\n";
		rewriteManifest(order, reversed);
		assertThatThrownBy(() -> LiveCalibrationBundleVerifier.verify(
				order.bundle,
				bindingWithBundle(LiveCalibrationProtocol.sha256(
						reversed.getBytes(StandardCharsets.UTF_8)))))
				.isInstanceOf(LiveCalibrationBundleVerifier.BundleFailure.class);
	}

	@Test
	void modeSymlinkAndHardlinkDriftFailClosed(@TempDir Path parent) throws Exception {
		Fixture mode = fixture(parent.resolve("mode"));
		setMode(mode.bundle.resolve("runner.jar"),
				PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
		assertRejected(mode);

		Fixture symlink = fixture(parent.resolve("symlink"));
		Path symlinkTarget = symlink.bundle.getParent().resolve("outside.jar");
		Files.writeString(symlinkTarget, "library-bytes");
		setMode(symlink.lib, PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
		Files.delete(symlink.lib.resolve("a.jar"));
		Files.createSymbolicLink(symlink.lib.resolve("a.jar"), symlinkTarget);
		setMode(symlink.lib, PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_EXECUTE);
		assertRejected(symlink);

		Fixture hardlink = fixture(parent.resolve("hardlink"));
		Path hardlinkTarget = hardlink.bundle.getParent().resolve("outside.jar");
		Files.writeString(hardlinkTarget, "library-bytes");
		setMode(hardlinkTarget, PosixFilePermission.OWNER_READ);
		setMode(hardlink.lib, PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
		Files.delete(hardlink.lib.resolve("a.jar"));
		Files.createLink(hardlink.lib.resolve("a.jar"), hardlinkTarget);
		setMode(hardlink.lib, PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_EXECUTE);
		assertRejected(hardlink);
	}

	private static Fixture fixture(Path parent) throws Exception {
		Path bundle = parent.resolve("bundle");
		Path lib = bundle.resolve("lib");
		Files.createDirectories(lib);
		byte[] runner = "runner-bytes".getBytes(StandardCharsets.UTF_8);
		byte[] library = "library-bytes".getBytes(StandardCharsets.UTF_8);
		Files.write(bundle.resolve("runner.jar"), runner);
		Files.write(lib.resolve("a.jar"), library);
		String manifest = "format=" + LiveCalibrationProtocol.BUNDLE_VERSION + "\n"
				+ "specRef=" + "1".repeat(40) + "\n"
				+ "implementationRef=" + "2".repeat(40) + "\n"
				+ "protocolVersion=" + LiveCalibrationProtocol.PROTOCOL_VERSION + "\n"
				+ "runnerMembership=sourceSets.main.output+closed-live-test-output\n"
				+ "libraryConfiguration=runtimeClasspath-external-jars\n"
				+ "fileCount=2\n"
				+ "lib/a.jar\t0400\t" + library.length + "\t"
				+ LiveCalibrationProtocol.sha256(library) + "\n"
				+ "runner.jar\t0400\t" + runner.length + "\t"
				+ LiveCalibrationProtocol.sha256(runner) + "\n";
		byte[] manifestBytes = manifest.getBytes(StandardCharsets.UTF_8);
		Files.write(bundle.resolve("bundle-manifest-v1.txt"), manifestBytes);
		setMode(bundle, PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE);
		setMode(lib, PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE);
		setMode(bundle.resolve("runner.jar"), PosixFilePermission.OWNER_READ);
		setMode(lib.resolve("a.jar"), PosixFilePermission.OWNER_READ);
		setMode(bundle.resolve("bundle-manifest-v1.txt"), PosixFilePermission.OWNER_READ);
		return new Fixture(bundle, lib, manifestBytes,
				bindingWithBundle(LiveCalibrationProtocol.sha256(manifestBytes)));
	}

	private static void rewriteManifest(Fixture fixture, String value) throws Exception {
		setMode(fixture.bundle.resolve("bundle-manifest-v1.txt"),
				PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
		Files.writeString(fixture.bundle.resolve("bundle-manifest-v1.txt"), value);
		setMode(fixture.bundle.resolve("bundle-manifest-v1.txt"),
				PosixFilePermission.OWNER_READ);
	}

	private static void assertRejected(Fixture fixture) {
		assertThatThrownBy(() -> LiveCalibrationBundleVerifier.verify(
				fixture.bundle, fixture.binding))
				.isInstanceOf(LiveCalibrationBundleVerifier.BundleFailure.class);
	}

	private static LiveCalibrationProtocol.ExecutionBinding bindingWithBundle(String bundleSha) {
		LiveCalibrationProtocol.ExecutionBinding original = LiveCalibrationTestFixtures.binding();
		return new LiveCalibrationProtocol.ExecutionBinding(
				original.executionId(), original.specRef(), original.implementationRef(), bundleSha,
				original.manifestSha256(), original.launcherSha256(),
				original.validatorNodeVersion(), original.validatorNodeBinarySha256(),
				original.javaRuntimeId(), original.javaBinarySha256(), original.providerConfig(),
				original.providerConfigSha256(), original.bindingSha256(), original.exactBlock());
	}

	private static void setMode(Path path, PosixFilePermission... permissions) throws Exception {
		Files.setPosixFilePermissions(path, EnumSet.copyOf(java.util.List.of(permissions)));
	}

	private record Fixture(
			Path bundle,
			Path lib,
			byte[] manifestBytes,
			LiveCalibrationProtocol.ExecutionBinding binding) {
	}
}
