package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import io.micrometer.common.KeyValue;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ProductionMetricsConfigurationTest {
    @Test void sharedEnrichmentHistogramsAndQueueOriginsSurviveTheProductionFilter() {
        var registry = ProductionMetricsTestRegistry.filtered(new io.micrometer.prometheusmetrics.PrometheusMeterRegistry(
            io.micrometer.prometheusmetrics.PrometheusConfig.DEFAULT));
        try {
            var elapsed = java.time.Duration.ofSeconds(15);
            registry.timer("pinpop.shared.enrichment.stage.duration", "phase", "JOB_IMAGE_READY").record(elapsed);
            registry.timer("pinpop.enrichment.intent.stage.duration", "phase", "INTENT_IMAGE_READY").record(elapsed);
            registry.timer("pinpop.image.resource.duration", "kind", "OCR", "phase", "wait").record(elapsed);
            registry.timer("pinpop.shared.images.codec.processing").record(elapsed);
            registry.timer("pinpop.shared.enrichment.stage.duration", "phase", "private-text").record(elapsed);
            registry.timer("pinpop.shared.enrichment.stage.duration", "phase", "EXECUTION", "owner_id", "private-owner").record(elapsed);
            registry.gauge("pinpop.shared.enrichment.queue", io.micrometer.core.instrument.Tags.of("origin","OPERATOR","state","ELIGIBLE"), 1);
            assertThat(registry.scrape()).contains("pinpop_shared_enrichment_stage_duration_seconds_bucket",
                "pinpop_enrichment_intent_stage_duration_seconds_bucket","pinpop_shared_images_codec_processing_seconds_bucket",
                "pinpop_image_resource_duration_seconds_bucket","origin=\"OPERATOR\"")
                .doesNotContain("private-text","private-owner","owner_id");
        } finally {
            registry.close();
        }
    }

    @Test void terminalTimersKeepProfilesAndExactBucketsWithoutBroadeningTheLabelAllowlist() {
        var registry = ProductionMetricsTestRegistry.filtered(new io.micrometer.prometheusmetrics.PrometheusMeterRegistry(
                io.micrometer.prometheusmetrics.PrometheusConfig.DEFAULT));
        try {
            var observation = new com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobObservation(registry, "worker");
            for (var profile : com.pinpop.extractionjob.domain.ExtractionResultProfile.values()) {
                observation.record(com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.QUEUE_WAIT,
                    profile, com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Outcome.NO_CANDIDATE, 500_000_000L);
                observation.record(com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Stage.ACCEPT_TO_TERMINAL,
                    profile, com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Outcome.NO_CANDIDATE, 2_000_000_000L);
                observation.workerFailure(profile, com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure.COMPLETION_REJECTED);
            }
            registry.timer("pinpop.extraction.jobs.stage", "role", "worker", "stage", "accept_to_terminal", "profile", "private-sentinel", "outcome", "ready").record(java.time.Duration.ofSeconds(3));
            registry.counter("pinpop.unrelated", "profile", "NAVER_V1").increment();
            registry.timer("pinpop.extraction.jobs.stage", "role", "worker", "stage", "accept_to_terminal", "profile", "NAVER_V1", "outcome", "ready", "jobId", "private-job").record(java.time.Duration.ofSeconds(3));
            String scrape = registry.scrape();
            assertThat(scrape).contains("pinpop_extraction_jobs_stage_seconds_count", "pinpop_extraction_jobs_worker_failure_total", "outcome=\"no_candidate\"", "le=\"900.0\"")
                .doesNotContain("private-sentinel", "private-job", "pinpop_unrelated");
            var timer = registry.get("pinpop.extraction.jobs.stage").tags("profile", "NAVER_V1", "stage", "accept_to_terminal").timer();
            assertThat(timer.count()).isEqualTo(1);
            assertThat(timer.takeSnapshot().histogramCounts()).extracting(c -> c.bucket() / 1_000_000_000d)
                .containsExactly(1d,5d,15d,30d,60d,120d,300d,600d,900d);
        } finally { registry.close(); }
    }

    @Test void identityParserAndExclusionSchemaStaysClosed(){
        var tags=new java.util.HashMap<>(java.util.Map.of("profile","naver-direct-enrichment.v1","parser","naver-public-html.v2","images","naver-direct-images.v1","reason","DESCRIPTION"));
        assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.image.excluded.by_reason",tags)).isTrue();
        tags.put("reason","https://private.example/image");
        assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.image.excluded.by_reason",tags)).isFalse();
        tags.put("reason","DESCRIPTION");tags.put("parser","naver-public-html.v3");tags.put("images","naver-direct-images.v2");
        assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.image.excluded.by_reason",tags)).isTrue();
        tags.put("parser","naver-public-html.v4");
        assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.image.excluded.by_reason",tags)).isTrue();
        tags.put("parser","naver-public-html.v5");
        assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.image.excluded.by_reason",tags)).isTrue();
        tags.put("parser","naver-public-html.v6");
        assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.image.excluded.by_reason",tags)).isFalse();
    }

    @Test void reviewDiagnosticsUseOnlyClosedCountReasons(){
        var tags=new java.util.HashMap<>(java.util.Map.of("profile","naver-direct-enrichment.v1","parser","naver-public-html.v5","images","naver-direct-images.v2","stage","ROW","field","NONE","reason","KEYWORD_COUNT"));
        for(String reason:java.util.List.of("REVIEW_SELECTED","REVIEW_DUPLICATE","REVIEW_BRANCH_DROPPED","REVIEW_INPUT_LIMIT","KEYWORD_COUNT","SUMMARY_PRESENT","SUMMARY_DROPPED")){
            tags.put("reason",reason);assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).isTrue();
        }
        tags.put("reason","private review payload");assertThat(com.pinpop.opsobservability.application.service.NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).isFalse();
    }

    @Test void neutralNamespacesHaveExactNamesKeysAndValuesWithoutRelaxingOtherBusinessMetrics() {
        try (var fixture = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var registry = ProductionMetricsTestRegistry.filtered(fixture.registry);
            var policy = io.micrometer.core.instrument.Tags.of("profile", "naver-direct-enrichment.v1",
                "parser", "naver-public-html.v1", "images", "naver-direct-images.v1");
            var tags = policy.and("operation", "TAVILY_SEARCH", "outcome", "SUCCEEDED");
            registry.counter("pinpop.neutral.enrichment.actual.calls", tags).increment();
            registry.counter("pinpop.neutral.images.stored", "policy", "naver-direct-images.v1", "outcome", "READY", "reason", "COLLECTED").increment(3);
            registry.counter("pinpop.neutral.enrichment.actual.calls", tags.and("jobId", "private-job")).increment();
            registry.counter("pinpop.neutral.enrichment.actual.calls", tags.and("outcome", "private-value")).increment();
            registry.counter("pinpop.neutral.enrichment.actual.calls", tags.and("profile", "private-profile")).increment();
            registry.counter("pinpop.neutral.enrichment.actual.calls", policy).increment();
            registry.counter("pinpop.neutral.enrichment.unknown", tags).increment();
            registry.counter("pinpop.neutral.images.stored", "policy", "private-policy", "outcome", "READY", "reason", "COLLECTED").increment();
            registry.counter("pinpop.neutral.images.unknown", "policy", "naver-direct-images.v1").increment();
            registry.counter("pinpop.unrelated", policy).increment();
            assertThat(registry.scrape()).contains("pinpop_neutral_enrichment_actual_calls_total", "pinpop_neutral_images_stored_total")
                .doesNotContain("private-", "pinpop_neutral_enrichment_unknown", "pinpop_neutral_images_unknown", "pinpop_unrelated");
            assertThat(registry.getMeters()).hasSize(2);
        }
    }

    @Test
    void newMetricSchemaRejectsPrivateUnknownAndWrongCombinationLabelsWhileOldTimersRemain() {
        var configuration = new ProductionMetricsConfiguration.Api();
        var prices = com.pinpop.opsobservability.infrastructure.price.ProviderPriceBook.load(null);
        try (var fixture = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var registry = fixture.registry;
            registry.config().meterFilter(configuration.privateMetricLabels()).meterFilter(configuration.providerPriceVersionLabels(prices));
            var telemetry = configuration.providerTelemetry(registry, prices, com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.none());
            telemetry.activate("tavily", "search", "none");
            registry.counter("pinpop.provider.dispatches", "provider", "tavily", "operation", "search", "model", "private-model").increment();
            registry.counter("pinpop.provider.dispatches", "provider", "kakao", "operation", "search", "model", "none").increment();
            registry.counter("pinpop.provider.dispatches", "provider", "tavily", "operation", "search", "model", "none", "jobId", "private-job").increment();
            registry.counter("pinpop.provider.estimated.cost.usd", "provider", "tavily", "operation", "search", "model", "none", "price_version", "unknown-version").increment();
            registry.counter("pinpop.provider.estimated.cost.usd", "provider", "tavily", "operation", "search", "model", "none").increment();
            registry.timer("pinpop.provider.http", "provider", "gemini", "operation", "generate", "outcome", "succeeded").record(java.time.Duration.ofMillis(1));
            registry.counter("pinpop.provider.concurrency.waits", "provider", "gemini", "outcome", "accepted").increment();
            assertThat(registry.scrape()).contains("pinpop_provider_dispatches_total", "pinpop_provider_price_config_valid 1.0", "pinpop_provider_http_seconds_count", "pinpop_provider_concurrency_waits_total")
                .doesNotContain("private-model", "private-job", "unknown-version", "operation=\"search\",provider=\"kakao\"");
        }
    }

    @Test
    void meterRegistrationFailureDoesNotPreventStartupAndInvalidOverrideIsVisible() {
        var configuration = new ProductionMetricsConfiguration.Api();
        var prices = com.pinpop.opsobservability.infrastructure.price.ProviderPriceBook.load("/absent-synthetic-price-file");
        org.assertj.core.api.Assertions.assertThatCode(() -> configuration.providerTelemetry(org.mockito.Mockito.mock(io.micrometer.core.instrument.MeterRegistry.class), prices, com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.none())).doesNotThrowAnyException();
        try (var fixture = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var registry = fixture.registry;
            configuration.providerTelemetry(registry, prices, com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.none()).open("tavily", "search", "none")
                .usage(java.util.Map.of("credit", java.math.BigDecimal.ONE), true, null, null);
            assertThat(registry.scrape()).contains("pinpop_provider_price_config_valid 0.0", "state=\"missing_price\"");
        }
    }

	@Test
	void onlyBoundedPlatformAndBusinessTagKeysCanBeExported() {
		var filter = new ProductionMetricsConfiguration.Api().privateMetricLabels();
		var registry = new io.micrometer.prometheusmetrics.PrometheusMeterRegistry(
				io.micrometer.prometheusmetrics.PrometheusConfig.DEFAULT);
		registry.config().meterFilter(filter);
		try {
			registry.counter("pinpop.extraction.push.requests", "provider", "apns", "outcome", "accepted").increment();
			registry.counter("pinpop.unsafe", "jobId", "private-id").increment();
			registry.counter("disk.free", "path", "/private/user").increment();
			registry.counter("rabbitmq.connections", "name", "container-private-id").increment();
			registry.timer("http.server.requests", "error", "none", "exception", "none", "uri", "UNKNOWN")
					.record(java.time.Duration.ofMillis(1));
			registry.timer("jvm.gc.pause", "gc", "G1 Young Generation", "action", "end of minor GC", "cause", "G1 Evacuation Pause")
					.record(java.time.Duration.ofMillis(1));
			io.micrometer.core.instrument.Gauge.builder("jdbc.connections.active", () -> 1)
					.tag("name", "authDataSource").register(registry);
			assertThat(registry.scrape()).contains("pinpop_extraction_push_requests_total")
					.contains("id=\"G1 Young Generation\"", "pool=\"authDataSource\"")
					.contains("http_server_requests_seconds_count").doesNotContain("error=")
					.doesNotContain("private-id", "/private/user", "container-private-id", "pinpop_unsafe");
		}
		finally { registry.close(); }
	}
	@Test
	void unknownAndMatchedRequestsNeverExposeRawPathQueryOrHighCardinalityContent() {
		var convention = new ProductionMetricsConfiguration.Api().privateHttpObservationConvention();
		var request = new MockHttpServletRequest("GET", "/private-user-123?token=secret");
		var response = new MockHttpServletResponse();
		var context = new ServerRequestObservationContext(request, response);
		assertThat(convention.getLowCardinalityKeyValues(context)).contains(KeyValue.of("uri", "UNKNOWN"));
		response.setStatus(404);
		assertThat(convention.getLowCardinalityKeyValues(context)).contains(KeyValue.of("uri", "NOT_FOUND"));
		context.setPathPattern("/api/v1/extraction-jobs/{jobId}");
		assertThat(convention.getLowCardinalityKeyValues(context)).contains(KeyValue.of("uri", "/api/v1/extraction-jobs/{jobId}"));
		assertThat(convention.getHighCardinalityKeyValues(context)).isEmpty();
	}
}
