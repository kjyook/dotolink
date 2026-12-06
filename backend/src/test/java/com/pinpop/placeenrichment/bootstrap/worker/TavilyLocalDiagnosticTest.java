package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@ExtendWith(OutputCaptureExtension.class)
class TavilyLocalDiagnosticTest {
	@Test
	void localDiagnosticDoesNotNeedAMeterRegistry(CapturedOutput output) {
		var environment = new MockEnvironment();
		environment.setActiveProfiles("worker", "local-compose");
		var telemetry = new PlaceEnrichmentConsumerBootstrapConfiguration()
			.placeEnrichmentTavilyTelemetry(new DefaultListableBeanFactory()
				.getBeanProvider(MeterRegistry.class), environment);
		telemetry.record(event());
		assertThat(output).contains("tavily_stage", "NO_SUPPORTED_FACT", "resultCount=5")
			.doesNotContain("sourceUrl=", "raw_content=", "query=", "providerPlaceId=", "Authorization");
	}

	@Test
	void nonLocalProfileKeepsMetricsWithoutAddingDiagnosticLogs(CapturedOutput output) {
		var beans = new DefaultListableBeanFactory();
		var registry = new SimpleMeterRegistry();
		beans.registerSingleton("meterRegistry", registry);
		var environment = new MockEnvironment();
		environment.setActiveProfiles("worker");
		new PlaceEnrichmentConsumerBootstrapConfiguration()
			.placeEnrichmentTavilyTelemetry(beans.getBeanProvider(MeterRegistry.class), environment)
			.record(event());
		assertThat(output).doesNotContain("tavily_stage");
		assertThat(registry.get("pinpop.place.enrichment.provider.calls").counter().count()).isEqualTo(1);
	}

	private static TavilyTelemetry.Event event() {
		return new TavilyTelemetry.Event(TavilyTelemetry.Provider.TAVILY,
			TavilyTelemetry.Operation.SEARCH_BASIC, TavilyTelemetry.Stage.TAVILY_SEARCH,
			TavilyTelemetry.Outcome.NOT_FOUND, TavilyTelemetry.Reason.NONE,
			TavilyTelemetry.Diagnostic.NO_SUPPORTED_FACT, "tavily-place-research-repair.v4",
			1, 0, 0, 5, 0, 0, 5, 0, 0, 0, 0, 0, 0, 25);
	}
}
