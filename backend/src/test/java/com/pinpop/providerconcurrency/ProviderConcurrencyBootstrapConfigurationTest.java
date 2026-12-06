package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservationPort;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.bootstrap.ProviderConcurrencyBootstrapConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class ProviderConcurrencyBootstrapConfigurationTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(
					ConfigurationPropertiesAutoConfiguration.class))
			.withUserConfiguration(
					MeterRegistryConfiguration.class,
					ProviderConcurrencyBootstrapConfiguration.class)
			.withPropertyValues("pinpop.provider-concurrency.mode=provider-scoped");

	@Test
	void apiRuntimeBindsOneCoordinatorAndMicrometerSinkFromTheCanonicalYamlValue() {
		new ApplicationContextRunner()
				.withConfiguration(AutoConfigurations.of(
						ConfigurationPropertiesAutoConfiguration.class))
				.withUserConfiguration(
						MeterRegistryConfiguration.class,
						ProviderConcurrencyBootstrapConfiguration.class)
				.withPropertyValues("pinpop.provider-concurrency.mode=provider-scoped")
				.run(context -> {
			assertThat(context).hasSingleBean(ProviderConcurrencyCoordinator.class);
			assertThat(context).hasSingleBean(ProviderConcurrencyObservationPort.class);
			assertThat(context).hasSingleBean(ProviderConcurrencyMode.class);
			assertThat(context.getBean(ProviderConcurrencyMode.class))
					.isEqualTo(ProviderConcurrencyMode.PROVIDER_SCOPED);
			ProviderConcurrencyCoordinator coordinator =
					context.getBean(ProviderConcurrencyCoordinator.class);
			var result = coordinator.acquireRequest(new RequestAdmissionCommand(
					ProviderRoute.PREVIEW,
					System.nanoTime() + java.time.Duration.ofSeconds(1).toNanos(),
					() -> false));
			assertThat(result).isInstanceOf(AdmissionResult.Granted.class);
			((AdmissionResult.Granted) result).lease().close();
			MeterRegistry registry = context.getBean(MeterRegistry.class);
			assertThat(registry.find("pinpop.provider.concurrency.admission.wait")
					.tags("route", "PREVIEW", "stage", "ADMISSION", "outcome", "GRANTED",
							"reason", "NONE", "state", "ACQUIRED")
					.timer().count()).isEqualTo(1);
		});
	}

	@Test
	void exactRollbackValueBindsAndUnknownOrBlankValuesFailBeforeUse() {
		this.runner.withPropertyValues(
				"pinpop.provider-concurrency.mode=current-global-fail-fast")
				.run(context -> assertThat(context.getBean(ProviderConcurrencyMode.class))
						.isEqualTo(ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST));
		this.runner.withPropertyValues("pinpop.provider-concurrency.mode=unknown")
				.run(context -> assertThat(context).hasFailed());
		this.runner.withPropertyValues("pinpop.provider-concurrency.mode=")
				.run(context -> assertThat(context).hasFailed());
		new ApplicationContextRunner()
				.withConfiguration(AutoConfigurations.of(
						ConfigurationPropertiesAutoConfiguration.class))
				.withUserConfiguration(
						MeterRegistryConfiguration.class,
						ProviderConcurrencyBootstrapConfiguration.class)
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void invalidModeFailsBeforeAnyRegularProviderClientBeanCanBeConstructed() {
		AtomicInteger providerClientConstructions = new AtomicInteger();
		this.runner.withPropertyValues("pinpop.provider-concurrency.mode=unknown")
				.withBean(FakeProviderClient.class, () -> {
					providerClientConstructions.incrementAndGet();
					return new FakeProviderClient();
				})
				.run(context -> {
					assertThat(context).hasFailed();
					assertThat(providerClientConstructions).hasValue(0);
				});
	}

	@Test
	void defaultMicrometerBindingPublishesActualAdmissionCancellationRemoval()
			throws Exception {
		this.runner.run(context -> {
			ProviderConcurrencyCoordinator coordinator =
					context.getBean(ProviderConcurrencyCoordinator.class);
			MeterRegistry registry = context.getBean(MeterRegistry.class);
			List<AdmissionLease> active = new ArrayList<>();
			for (int index = 0; index < 8; index++) {
				active.add(((AdmissionResult.Granted) coordinator.acquireRequest(
						new RequestAdmissionCommand(
								ProviderRoute.PREVIEW,
								System.nanoTime() + Duration.ofSeconds(5).toNanos(),
								() -> false))).lease());
			}
			AtomicBoolean cancelled = new AtomicBoolean();
			try (ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor()) {
				Future<AdmissionResult> waiting = caller.submit(() -> coordinator.acquireRequest(
						new RequestAdmissionCommand(
								ProviderRoute.PLACE_RESOLUTION,
								System.nanoTime() + Duration.ofSeconds(5).toNanos(),
								cancelled::get)));
				awaitMeter(registry, "pinpop.provider.concurrency.admission.depth");
				cancelled.set(true);
				assertThat(waiting.get(1, TimeUnit.SECONDS))
						.isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.CANCELLED));
			}
			assertThat(registry.find("pinpop.provider.concurrency.cancellation.removed")
					.tags("route", "PLACE_RESOLUTION", "stage", "ADMISSION",
							"outcome", "CANCELLED", "reason", "REQUEST_CANCELLED",
							"state", "REMOVED")
					.summary().count()).isEqualTo(1);
			active.forEach(AdmissionLease::close);
		});
	}

	private static void awaitMeter(MeterRegistry registry, String name)
			throws InterruptedException {
		long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
		while (System.nanoTime() < deadline) {
			var meter = registry.find(name).meter();
			if (meter != null) {
				return;
			}
			Thread.sleep(1);
		}
		throw new AssertionError("expected Micrometer observation was not published");
	}

	@Test
	void enrichmentOnlyWorkerComposesCoordinatorWithoutExtractionFlags() {
		this.runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("worker"))
				.withPropertyValues("pinpop.place-enrichment.consumer-enabled=true",
						"pinpop.place-enrichment.map-first-worker-enabled=true")
				.run(context -> assertThat(context).hasSingleBean(ProviderConcurrencyCoordinator.class));
		this.runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("worker"))
				.withPropertyValues("pinpop.place-enrichment.consumer-enabled=true",
						"pinpop.place-enrichment.map-first-worker-enabled=false")
				.run(context -> assertThat(context).doesNotHaveBean(ProviderConcurrencyCoordinator.class));
	}

	@Test
	void workerProfileDoesNotComposeTheApiCoordinator() {
		this.runner.withInitializer(context -> context.getEnvironment()
				.setActiveProfiles("worker"))
				.run(context -> {
					assertThat(context).doesNotHaveBean(ProviderConcurrencyCoordinator.class);
					assertThat(context).doesNotHaveBean(ProviderConcurrencyObservationPort.class);
				});
	}

    @Test
    void sharedExtractionWorkerDerivesOnlyApifyCapacityAndKeepsSingleConsumerRollbackMode() {
        for (int cap=1;cap<=4;cap++) for (var mode:ProviderConcurrencyMode.values()) {
            var capacity=org.mockito.Mockito.mock(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class);
            org.mockito.Mockito.when(capacity.mode()).thenReturn(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.SHARED);
            var worker=runner.withInitializer(c->c.getEnvironment().setActiveProfiles("worker"))
                    .withPropertyValues("pinpop.extraction-jobs.enabled=true", "pinpop.extraction-jobs.worker-enabled=true",
                        "pinpop.apify-capacity.enabled=true", "pinpop.apify-capacity.max-runs="+cap,
                        "pinpop.provider-concurrency.mode="+mode.propertyValue())
                    .withBean(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class,()->capacity);
            int expected=cap;
            worker.run(context -> {
                assertThat(context).hasNotFailed();
                var coordinator=context.getBean(ProviderConcurrencyCoordinator.class);
                var profile=org.springframework.test.util.ReflectionTestUtils.getField(coordinator,"profile");
                assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(profile,"apifyCapacity")).isEqualTo(expected);
                assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(profile,"geminiCapacity")).isEqualTo(2);
                assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(profile,"kakaoCapacity")).isEqualTo(4);
                assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(profile,"admissionCapacity"))
                    .isEqualTo(mode==ProviderConcurrencyMode.PROVIDER_SCOPED?8:1);
            });
        }
    }

    @Test
    void sharedOverrideFailsClosedWithoutValidatedCapacityAndInvalidCapPreventsProviderConstruction() {
        var worker=runner.withInitializer(c->c.getEnvironment().setActiveProfiles("worker"))
                .withPropertyValues("pinpop.extraction-jobs.enabled=true", "pinpop.extraction-jobs.worker-enabled=true",
                    "pinpop.apify-capacity.enabled=true");
        worker.run(context->assertThat(context).hasFailed());
        for(var mode:new com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode[]{
                com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.CLOSED,
                com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.LEGACY}) {
            var capacity=org.mockito.Mockito.mock(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class);
            org.mockito.Mockito.when(capacity.mode()).thenReturn(mode);
            worker.withBean(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class,()->capacity)
                .run(context->assertThat(context).hasFailed());
        }
        for(String invalid:new String[]{"0","5","2.5","02",""}) {
            var constructions=new AtomicInteger();
            worker.withPropertyValues("pinpop.apify-capacity.max-runs="+invalid)
                .withBean(FakeProviderClient.class,()->{constructions.incrementAndGet();return new FakeProviderClient();})
                .run(context->{assertThat(context).hasFailed();assertThat(constructions).hasValue(0);});
        }
        runner.withPropertyValues("pinpop.apify-capacity.enabled=true", "pinpop.apify-capacity.max-runs=4")
            .run(context->{
                var profile=org.springframework.test.util.ReflectionTestUtils.getField(context.getBean(ProviderConcurrencyCoordinator.class),"profile");
                assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(profile,"apifyCapacity")).isEqualTo(2);
            });
        worker.withPropertyValues("pinpop.apify-capacity.enabled=false").run(context->{
            var profile=org.springframework.test.util.ReflectionTestUtils.getField(context.getBean(ProviderConcurrencyCoordinator.class),"profile");
            assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(profile,"apifyCapacity")).isEqualTo(2);
        });
    }

	@Configuration(proxyBeanMethods = false)
	static class MeterRegistryConfiguration {

		@Bean
		MeterRegistry meterRegistry() {
			return new SimpleMeterRegistry();
		}
	}

	private static final class FakeProviderClient {
	}
}
