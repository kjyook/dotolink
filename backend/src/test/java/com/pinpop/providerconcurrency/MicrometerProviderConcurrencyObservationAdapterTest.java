package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.infrastructure.observability.MicrometerProviderConcurrencyObservationAdapter;
import io.micrometer.core.instrument.Statistic;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class MicrometerProviderConcurrencyObservationAdapterTest {

	@Test
	void closedLowCardinalityDurationAndValueMetricsReachTheProductionRegistry() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		var adapter = new MicrometerProviderConcurrencyObservationAdapter(registry);
		adapter.observe(new ProviderConcurrencyObservation(
				"pinpop.provider.concurrency.admission.wait",
				"PREVIEW", "ADMISSION", "GRANTED", "NONE", "ACQUIRED",
				1, 23L));
		adapter.observe(new ProviderConcurrencyObservation(
				"pinpop.provider.concurrency.stage.inflight",
				"PLACE_RESOLUTION", "KAKAO", "SUCCEEDED", "PROVIDER_TERMINAL",
				"ACQUIRED", 4, null));
		adapter.observe(new ProviderConcurrencyObservation(
				"pinpop.provider.concurrency.stage.inflight",
				"PLACE_RESOLUTION", "KAKAO", "SUCCEEDED", "PROVIDER_TERMINAL",
				"RELEASED", 1, null));

		assertThat(registry.find("pinpop.provider.concurrency.admission.wait")
				.tags("route", "PREVIEW", "stage", "ADMISSION", "outcome", "GRANTED",
						"reason", "NONE", "state", "ACQUIRED")
				.timer().count()).isEqualTo(1);
		var stateMeter = registry.find("pinpop.provider.concurrency.stage.inflight")
				.tags("route", "PLACE_RESOLUTION", "stage", "KAKAO",
						"outcome", "SUCCEEDED", "reason", "NONE",
						"state", "COMPLETED")
				.meter();
		assertThat(stateMeter).isNotNull();
		assertThat(stateMeter.measure())
				.anySatisfy(measurement -> {
					assertThat(measurement.getStatistic()).isEqualTo(Statistic.VALUE);
					assertThat(measurement.getValue()).isEqualTo(1);
				})
				.anySatisfy(measurement -> {
					assertThat(measurement.getStatistic()).isEqualTo(Statistic.MAX);
					assertThat(measurement.getValue()).isEqualTo(4);
				});
	}

	@Test
	void globalCurrentAndMaximumStayExactAcrossBothRouteSeries() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		var adapter = new MicrometerProviderConcurrencyObservationAdapter(registry);
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, adapter);
		AdmissionLease preview = request(coordinator, ProviderRoute.PREVIEW);
		AdmissionLease place = request(coordinator, ProviderRoute.PLACE_RESOLUTION);
		var previewApify = stage(coordinator, preview, ProviderStage.APIFY);
		var placeApify = stage(coordinator, place, ProviderStage.APIFY);

		previewApify.close();
		placeApify.close();
		preview.close();
		place.close();

		for (String route : new String[] { "PREVIEW", "PLACE_RESOLUTION", "WALKING_ROUTE" }) {
			assertCurrentAndMaximum(registry, "pinpop.provider.concurrency.admission.active",
					route, "ADMISSION", 0, 2);
			assertCurrentAndMaximum(registry, "pinpop.provider.concurrency.stage.inflight",
					route, "APIFY", 0, 2);
		}
		coordinator.close();
	}

	@Test
	void unknownOrPrivateIdentityLikeTagsAndWrongDurationShapeFailClosed() {
		assertThatThrownBy(() -> new ProviderConcurrencyObservation(
				"pinpop.provider.concurrency.stage.inflight",
				"https://private.example/request", "KAKAO", "SUCCEEDED",
				"PROVIDER_TERMINAL", "RELEASED", 1, null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("route");
		assertThatThrownBy(() -> new ProviderConcurrencyObservation(
				"pinpop.provider.concurrency.stage.inflight",
				"PREVIEW", "KAKAO", "SUCCEEDED", "PROVIDER_TERMINAL",
				"RELEASED", 1, 1L))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("duration");
	}

	private static AdmissionLease request(
			BoundedProviderConcurrencyCoordinator coordinator,
			ProviderRoute route) {
		var result = coordinator.acquireRequest(new RequestAdmissionCommand(
				route, System.nanoTime() + Duration.ofSeconds(5).toNanos(), () -> false));
		return ((AdmissionResult.Granted) result).lease();
	}

	private static com.pinpop.providerconcurrency.application.port.in.StageLease stage(
			BoundedProviderConcurrencyCoordinator coordinator,
			AdmissionLease request,
			ProviderStage stage) {
		var result = coordinator.tryAcquireStage(new StageAdmissionCommand(
				request, stage, System.nanoTime() + Duration.ofSeconds(5).toNanos(),
				() -> false));
		return ((StageAdmissionResult.Granted) result).lease();
	}

	private static void assertCurrentAndMaximum(
			SimpleMeterRegistry registry,
			String metric,
			String route,
			String stage,
			double current,
			double maximum) {
		var meter = registry.find(metric)
				.tags("route", route, "stage", stage,
						"outcome", "SUCCEEDED", "reason", "NONE", "state", "COMPLETED")
				.meter();
		assertThat(meter).isNotNull();
		assertThat(meter.measure())
				.anySatisfy(measurement -> {
					assertThat(measurement.getStatistic()).isEqualTo(Statistic.VALUE);
					assertThat(measurement.getValue()).isEqualTo(current);
				})
				.anySatisfy(measurement -> {
					assertThat(measurement.getStatistic()).isEqualTo(Statistic.MAX);
					assertThat(measurement.getValue()).isEqualTo(maximum);
				});
	}
}
