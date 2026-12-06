package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.extraction.infrastructure.apify.BoundedResponse;
import com.pinpop.extraction.infrastructure.apify.LiveCalibrationApifyTimingTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiBoundedResponse;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveCalibrationTimedTransportsTest {

	@Test
	void paidDispatchCounterIsDurableBeforeDelegateAndElapsedIsPayloadBlind(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, clock::get);
		state.commitInitial();
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		completeApify(state, clock);
		AtomicInteger calls = new AtomicInteger();
		var transport = LiveCalibrationTimedTransports.gemini((request, cap) -> {
			String duringDispatch = Files.readString(root.resolve("report.json"));
			assertThat(duringDispatch).contains("\"gemini\":1");
			calls.incrementAndGet();
			clock.addAndGet(4_000_000_000L);
			return new GeminiBoundedResponse(200, "{}".getBytes(StandardCharsets.UTF_8));
		}, state);

		transport.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:1"))
				.POST(HttpRequest.BodyPublishers.noBody()).build(), 32);

		assertThat(calls).hasValue(1);
		assertThat(Files.readString(root.resolve("report.json")))
				.contains("\"gemini\":1");
	}

	@Test
	void reportCommitFailurePreventsThePaidDelegate(@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, System::nanoTime);
		state.commitInitial();
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		// The state uses a real monotonic supplier here; prerequisites only establish ordering.
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, false);
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		state.after(cleanup, true);
		LiveCalibrationRunState.Dispatch gemini = state.beforeGemini();
		state.after(gemini, true);
		Files.setPosixFilePermissions(root.resolve("report.json"), EnumSet.of(
				PosixFilePermission.OWNER_READ));
		AtomicInteger calls = new AtomicInteger();
		var transport = LiveCalibrationTimedTransports.kakao((request, cap) -> {
			calls.incrementAndGet();
			return new KakaoBoundedResponse(200, "{}".getBytes(StandardCharsets.UTF_8));
		}, state);

		assertThatThrownBy(() -> transport.send(
				HttpRequest.newBuilder(URI.create("http://127.0.0.1:1")).GET().build(), 32))
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class);
		assertThat(calls).hasValue(0);
	}

	@Test
	void cooperativeStopBlocksDownstreamButStillAllowsCurrentApifyCleanup(
			@TempDir Path parent) throws Exception {
		Path root = ownerOnlyRoot(parent);
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				new LiveCalibrationFileStore(root), System::nanoTime);
		state.commitInitial();
		state.beginAttempt("case01", 1, 1);
		state.beforeResolution();
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, true);
		state.after(acquisition, false);
		state.signalStop(LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED);

		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		state.after(cleanup, true);

		assertThatThrownBy(state::beforeGemini)
				.isInstanceOf(LiveCalibrationRunState.StateFailure.class);
	}

	@Test
	void ApifyClosedClassifierSeparatesAcquisitionCleanupAndRejectsUnknown() throws Exception {
		AtomicInteger acquisitions = new AtomicInteger();
		AtomicInteger cleanups = new AtomicInteger();
		AtomicInteger delegateCalls = new AtomicInteger();
		LiveCalibrationApifyTimingTransport transport =
				new LiveCalibrationApifyTimingTransport((request, cap) -> {
					delegateCalls.incrementAndGet();
					return new BoundedResponse(200, new byte[0]);
				}, new LiveCalibrationApifyTimingTransport.Listener() {
					@Override
					public Object before(
							LiveCalibrationApifyTimingTransport.Stage stage,
							boolean actorCreate) {
						if (stage == LiveCalibrationApifyTimingTransport.Stage.ACQUISITION) {
							acquisitions.incrementAndGet();
							assertThat(actorCreate).isTrue();
						}
						else {
							cleanups.incrementAndGet();
						}
						return stage;
					}

					@Override
					public void after(Object token, boolean succeeded) {
						assertThat(succeeded).isTrue();
					}
				});

		transport.send(HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:1/v2/acts/apify~instagram-scraper/runs"
						+ "?build=1.2.3&timeout=60&waitForFinish=5"
						+ "&maxTotalChargeUsd=0.05&restartOnError=false"))
				.POST(HttpRequest.BodyPublishers.noBody()).build(), 32);
		transport.send(HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:1/v2/actor-runs/opaque/abort?gracefully=false"))
				.POST(HttpRequest.BodyPublishers.noBody()).build(), 32);

		assertThat(acquisitions).hasValue(1);
		assertThat(cleanups).hasValue(1);
		assertThat(delegateCalls).hasValue(2);
		assertThatThrownBy(() -> transport.send(HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:1/v2/unknown"))
				.GET().build(), 32)).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> transport.send(HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:1/v2/actor-runs/opaque"
						+ "?waitForFinish=5&waitForFinish=2"))
				.GET().build(), 32)).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> transport.send(HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:1/v2/actor-runs/opaque/extra"
						+ "?waitForFinish=5"))
				.GET().build(), 32)).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> transport.send(HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:1/v2/datasets/opaque/items/extra"
						+ "?limit=2&fields=type%2CshortCode%2Ccaption%2Curl%2CinputUrl%2CproductType"))
				.GET().build(), 32)).isInstanceOf(IllegalStateException.class);
		assertThat(delegateCalls).hasValue(2);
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

	private static void completeApify(
			LiveCalibrationRunState state,
			AtomicLong clock) {
		LiveCalibrationRunState.Dispatch acquisition = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.ACQUISITION, false);
		clock.addAndGet(12_000_000_000L);
		state.after(acquisition, true);
		LiveCalibrationRunState.Dispatch cleanup = state.beforeApify(
				LiveCalibrationRunState.ApifyStage.CLEANUP, false);
		clock.addAndGet(2_000_000_000L);
		state.after(cleanup, true);
	}
}
