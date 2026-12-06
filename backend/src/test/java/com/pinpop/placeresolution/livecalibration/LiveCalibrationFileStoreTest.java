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

class LiveCalibrationFileStoreTest {

	@Test
	void probeLockAndAtomicReplacementAreDurableAndOneShot(@TempDir Path parent) throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);

		store.requireInitialTargetsAbsent();
		store.durabilityProbe();
		store.createPermanentLock("calibration-15-v1", "3".repeat(40),
				"sha256:" + "a".repeat(64));
		store.commit("first\n".getBytes(StandardCharsets.UTF_8));
		store.commit("second\n".getBytes(StandardCharsets.UTF_8));

		assertThat(Files.readString(root.resolve("report.json"))).isEqualTo("second\n");
		assertThat(Files.readString(root.resolve("RUN.lock")))
				.contains("schemaVersion=pinpop.place-resolution-live-calibration-lock/v1")
				.contains("sourceRef=" + "3".repeat(40));
		assertThatThrownBy(store::requireInitialTargetsAbsent)
				.isInstanceOf(LiveCalibrationFileStore.StoreFailure.class);
	}

	@Test
	void unsafeModeFailsBeforeAnyOutput(@TempDir Path root) throws Exception {
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE,
				PosixFilePermission.GROUP_READ));

		assertThatThrownBy(() -> new LiveCalibrationFileStore(root))
				.isInstanceOf(LiveCalibrationFileStore.StoreFailure.class);
	}

	@Test
	void reportIdentityReplacementAndSecondLockCreationFailClosed(@TempDir Path parent)
			throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		store.createPermanentLock("calibration-15-v1", "3".repeat(40),
				"sha256:" + "a".repeat(64));
		store.commit("first\n".getBytes(StandardCharsets.UTF_8));

		assertThatThrownBy(() -> store.createPermanentLock(
				"calibration-15-v1", "3".repeat(40), "sha256:" + "a".repeat(64)))
				.isInstanceOf(LiveCalibrationFileStore.StoreFailure.class);

		Files.delete(store.reportPath());
		Files.writeString(store.reportPath(), "replacement\n");
		Files.setPosixFilePermissions(store.reportPath(), EnumSet.of(
				PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
		assertThatThrownBy(() -> store.commit("second\n".getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(LiveCalibrationFileStore.StoreFailure.class);
	}

	@Test
	void killSwitchRequiresAnEmptyOwnerOnlyRegularFile(@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		Path stop = root.resolve("STOP");
		Files.createFile(stop);
		Files.setPosixFilePermissions(stop, EnumSet.of(
				PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));

		assertThat(store.killSwitchTriggered()).isTrue();

		Files.writeString(stop, "not-empty");
		assertThatThrownBy(store::killSwitchTriggered)
				.isInstanceOf(LiveCalibrationFileStore.StoreFailure.class);
	}

	@Test
	void failedWriteAheadSnapshotPreventsThePaidDispatch(@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, System::nanoTime);
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		Files.delete(store.reportPath());
		Files.writeString(store.reportPath(), "replacement\n");
		Files.setPosixFilePermissions(store.reportPath(), EnumSet.of(
				PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));

		assertThatThrownBy(() -> state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true))
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class)
				.hasMessage(LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED.name());
		assertThat(Files.readString(store.reportPath())).isEqualTo("replacement\n");
	}

	private static Path ownerOnlyRoot(Path parent) throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		return root;
	}
}
