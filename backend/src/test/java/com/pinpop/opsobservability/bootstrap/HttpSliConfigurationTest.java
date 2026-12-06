package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import com.pinpop.extraction.application.port.in.HttpOutcome;
import com.pinpop.extraction.api.HttpOutcomeResponse;
import com.pinpop.opsobservability.application.service.HttpSliSchema;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.context.request.async.WebAsyncTask;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

class HttpSliConfigurationTest {
    @Test void exactAsyncOriginsRetainBeforeAnyBusinessWorkEvenOnRejection() throws Exception {
        var selectors = java.util.List.of(
            "extractionjob.api.ExtractionJobController#create", "extractionjob.api.ExtractionJobController#retry",
            "extractionjob.api.NativeShareIngestionController#create", "savedplacecard.api.SavedPlaceCardBatchController#save",
            "savedplacecard.api.MixedPlaceCardBatchController#save", "savedplacecard.api.NaverPlaceBatchController#save",
            "savedplacecard.api.MapPlaceSaveController#save", "savedplacecard.api.NaverMapPlaceSaveController#save",
            "savedplacecard.api.SharedSavedPlaceEnrichmentController#refresh",
            "savedplacecard.api.SharedSavedPlaceEnrichmentController#query", "extractionjob.api.ExtractionJobController#get",
            "health.api.HealthCheckController#health");
        for (String selector : selectors) {
            var parts = selector.split("#"); var type = Class.forName("com.pinpop." + parts[0]);
            var method = java.util.Arrays.stream(type.getDeclaredMethods()).filter(m -> m.getName().equals(parts[1])).findFirst().orElseThrow();
            var handler = new HandlerMethod(org.mockito.Mockito.mock(type), method);
            boolean retain = selectors.indexOf(selector) < 9;
            assertThat(HttpSliHandlers.asyncOrigin(handler)).as(selector).isEqualTo(retain);
            var mapping = org.mockito.Mockito.mock(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
            org.mockito.Mockito.when(mapping.getHandler(org.mockito.ArgumentMatchers.any())).thenReturn(new org.springframework.web.servlet.HandlerExecutionChain(handler));
            var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory(); factory.registerSingleton("mapping", mapping);
            var spans = new java.util.concurrent.CopyOnWriteArrayList<io.opentelemetry.sdk.trace.data.SpanData>();
            var logs = new java.util.concurrent.CopyOnWriteArrayList<io.opentelemetry.sdk.logs.data.LogRecordData>();
            var resource = io.opentelemetry.sdk.resources.Resource.create(io.opentelemetry.api.common.Attributes.builder()
                .put("deployment.environment.name", "prod").put("service.name", "pinpop-api").build());
            var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
            try (var sink = RuntimeTelemetryTest.capture(resource, spans, logs, 1)) {
                var telemetry = new com.pinpop.opsobservability.application.service.RuntimeTelemetryService(sink, true);
                factory.registerSingleton("telemetry", telemetry);
                var filter = new HttpSliConfiguration().httpSliFilter(registry, factory.getBeanProvider(
                    org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class),
                    factory.getBeanProvider(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.class)).getFilter();
                var request = new MockHttpServletRequest("POST", "/private-unrelated-uri");
                request.addHeader("baggage", RuntimeTelemetryTest.SECRET);
                var response = new org.springframework.mock.web.MockHttpServletResponse();
                filter.doFilter(request, response, (req, res) -> {
                    sink.flush();
                    assertThat(spans).hasSize(retain ? 1 : 0); // Before handler, even if it rejects/does not enqueue.
                    assertThat(logs).isEmpty();
                    ((jakarta.servlet.http.HttpServletResponse) res).setStatus(400);
                    res.getWriter().write("unchanged");
                });
                sink.flush(); assertThat(response.getStatus()).isEqualTo(400);
                assertThat(response.getContentAsString()).isEqualTo("unchanged");
                assertThat(spans.toString() + logs + registry.scrape()).doesNotContain(RuntimeTelemetryTest.SECRET, "private-unrelated-uri");
            } finally { registry.close(); }
        }
        assertThat(HttpSliHandlers.asyncOrigin(null)).isFalse();
    }
    @Test void actualMvcRecordsOnlySelectedAsyncResponseAndNeverPrivatePathOrPayload() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(Fixture.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(HttpSliConfiguration.class).httpSliFilter(context.getBean(PrometheusMeterRegistry.class),
                    context.getBeanProvider(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class)).getFilter()).build();
            mvc.perform(get("/sli/good/private-id").param("token", "private-token"));
            mvc.perform(get("/sli/excluded"));
            var async = mvc.perform(get("/sli/async-bad")).andExpect(request().asyncStarted()).andReturn();
            mvc.perform(asyncDispatch(async));
            assertThat(async.getRequest().getAttribute(HttpSliConfiguration.RESULT)).isEqualTo("bad");
            mvc.perform(get("/unregistered-private-path"));
            var registry = context.getBean(PrometheusMeterRegistry.class);
            assertThat(registry.get(HttpSliSchema.TIMER).tags("group", "other", "result", "good").timer().count()).isEqualTo(1);
            assertThat(registry.get(HttpSliSchema.TIMER).tags("group", "other", "result", "bad").timer().count()).isEqualTo(1);
            assertThat(registry.get(HttpSliSchema.TIMER).tags("group", "other", "result", "excluded").timer().count()).isEqualTo(1);
            assertThat(registry.get(HttpSliSchema.TIMER).tags("group", "unmatched", "result", "excluded").timer().count()).isEqualTo(1);
            assertThat(registry.scrape()).doesNotContain("private-id", "private-token", "unregistered-private-path");
        }
    }

    @Test void typedFeatureResponsesAndStoredReceiptsReachTheCompletedRequest() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext()); context.register(Fixture.class); context.refresh();
            var registry = context.getBean(PrometheusMeterRegistry.class);
            var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean(HttpSliConfiguration.class)
                .httpSliFilter(registry, context.getBeanProvider(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class)).getFilter()).build();
            var stored = mvc.perform(get("/sli/home-conflict")).andReturn();
            assertThat(stored.getResponse().getStatus()).isEqualTo(409);
            assertThat(stored.getResponse().getContentAsByteArray()).isEqualTo("{\"code\":\"REVISION_CONFLICT\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            mvc.perform(get("/sli/support-quota"));
            mvc.perform(get("/sli/support-advice"));
            mvc.perform(get("/sli/home-unavailable"));
            mvc.perform(get("/sli/saved-conflict"));
            assertThat(registry.get(HttpSliSchema.TIMER).tags("group", "other", "result", "excluded").timer().count()).isEqualTo(4);
            assertThat(registry.get(HttpSliSchema.TIMER).tags("group", "other", "result", "bad").timer().count()).isEqualTo(1);
            var request = new MockHttpServletRequest();
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            com.pinpop.myhome.api.MyHomeAuthenticationFilter.problem(request, response,
                com.pinpop.myhome.application.port.in.MyHomeAccessUseCase.Code.AUTH_ACCESS_MISSING);
            assertThat(HttpSliConfiguration.result(request, "fast_read", response.getStatus(), false)).isEqualTo("excluded");
        }
    }

    @Test void sharedRefreshAndImageCapacityKeepTypedFailuresWithoutChangingPublicResponses() throws Exception {
        var service = org.mockito.Mockito.mock(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.class);
        var beans = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        beans.registerSingleton("sharedService", service);
        var controller = new com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController(
            beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.class),
            new org.springframework.mock.env.MockEnvironment(),
            beans.getBeanProvider(com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase.class));
        var id = java.util.UUID.fromString("00000000-0000-4000-8000-000000000001");
        var auth = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
            new com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch.Principal(id), null, java.util.List.of());
        var unavailable = new com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.Receipt(
            id, id, id, "SKIPPED", "CAPABILITY_UNAVAILABLE", id, null, "0", "0", null);
        byte[] originalBody = null;
        for (var outcome : com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.HttpResult.values()) {
            org.mockito.Mockito.when(service.refresh(id, id, id)).thenReturn(unavailable.withHttpResult(outcome));
            var request = new MockHttpServletRequest("POST", "/api/v2/saved-place-cards/" + id + "/enrichment-refresh");
            request.addHeader("X-PinPop-Place-Contract", "neutral-v2");
            request.addHeader("X-PinPop-Enrichment-Contract", "shared-place-v1");
            request.setContentType("application/json");
            request.setContent(("{\"requestId\":\"" + id + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var response = (ResponseEntity<?>) controller.refresh(id.toString(), request, auth).getCallable().call();
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(((com.pinpop.savedplacecard.application.port.in.HttpOutcome) response).httpOutcome().name())
                .isEqualTo(outcome.name());
            if (originalBody == null) originalBody = (byte[]) response.getBody();
            assertThat((byte[]) response.getBody()).isEqualTo(originalBody);
        }
        var field = controller.getClass().getDeclaredField("streams"); field.setAccessible(true);
        ((java.util.concurrent.Semaphore) field.get(controller)).acquire(16);
        var request = new MockHttpServletRequest("GET", "/api/v2/saved-place-cards/" + id + "/enrichment/images/" + id);
        request.addHeader("X-PinPop-Place-Contract", "neutral-v2"); request.addHeader("X-PinPop-Enrichment-Contract", "shared-place-v1");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        controller.image(id.toString(), id.toString(), request, response, auth);
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(HttpSliConfiguration.result(request, "other", 429, false)).isEqualTo("bad");
    }

    @Test void nativeShareFilterPreservesTypedRejectionBeforeMvc() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/native-share-ingestions");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var filter = new com.pinpop.extractionjob.api.NativeShareGrantAuthenticationFilter(
            new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                .getBeanProvider(com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.class));
        filter.doFilter(request, response, (req, res) -> { throw new AssertionError("invalid grant reached controller"); });
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(HttpSliConfiguration.result(request, "async_admission", response.getStatus(), false)).isEqualTo("excluded");
        request.addHeader("Authorization", "PinPopShare unavailable-grant");
        response = new org.springframework.mock.web.MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> { throw new AssertionError("missing capability reached controller"); });
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(HttpSliConfiguration.result(request, "async_admission", response.getStatus(), false)).isEqualTo("bad");
    }

    @Test void timeoutBeforeSelectedResponseIsBadAndCompletionCountsOnce() {
        var registry = ProductionMetricsTestRegistry.filtered(new PrometheusMeterRegistry(PrometheusConfig.DEFAULT));
        try {
            var request = new MockHttpServletRequest();
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            var exchange = new HttpSliConfiguration.Exchange(request, response, registry, "sync_extract", com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.none());
            exchange.onTimeout(null);
            assertThat(registry.find(HttpSliSchema.TIMER).timer()).isNull();
            request.setAttribute(HttpSliConfiguration.RESULT, "good");
            exchange.onComplete(null);
            exchange.onComplete(null);
            assertThat(registry.get(HttpSliSchema.TIMER).tag("result", "bad").timer().count()).isEqualTo(1);
            assertThat(registry.find(HttpSliSchema.TIMER).tag("result", "good").timer()).isNull();
        } finally { registry.close(); }
    }

    @Test void knownInputsKeepAvailabilityAndSuccessfulLatencyDenominatorsSeparate() {
        var registry = ProductionMetricsTestRegistry.filtered(new PrometheusMeterRegistry(PrometheusConfig.DEFAULT));
        try {
            HttpSliConfiguration.recordDuration(registry, "fast_read", "good", 500_000_000);
            HttpSliConfiguration.recordDuration(registry, "fast_read", "good", 1_500_000_000);
            HttpSliConfiguration.recordDuration(registry, "fast_read", "bad", 100_000_000);
            HttpSliConfiguration.recordDuration(registry, "fast_read", "excluded", 100_000_000);
            HttpSliConfiguration.recordDuration(registry, "sync_extract", "good", 70_000_000_000L);
            var good = registry.get(HttpSliSchema.TIMER).tags("group", "fast_read", "result", "good").timer();
            assertThat(good.count()).isEqualTo(2); // availability: 2 / (2 + 1); latency: 1 / 2
            assertThat(good.totalTime(java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(2);
            assertThat(good.takeSnapshot().histogramCounts()).filteredOn(c -> c.bucket() == 1_000_000_000d)
                .extracting(c -> c.count()).containsExactly(1d);
            assertThat(good.takeSnapshot().histogramCounts()).extracting(c -> c.bucket() / 1_000_000_000d)
                .containsExactly(.05d,.1d,.25d,.5d,1d,2d,5d,10d);
            assertThat(registry.get(HttpSliSchema.TIMER).tag("group", "sync_extract").timer().takeSnapshot().histogramCounts())
                .extracting(c -> c.bucket() / 1_000_000_000d).containsExactly(.1d,.5d,1d,2d,5d,10d,30d,60d,120d);
            registry.timer(HttpSliSchema.TIMER, "group", "private-path", "result", "good").record(java.time.Duration.ZERO);
            registry.timer(HttpSliSchema.TIMER, "group", "fast_read", "result", "good", "traceId", "private-id").record(java.time.Duration.ZERO);
            assertThat(registry.scrape()).doesNotContain("private-path", "private-id");
        } finally { registry.close(); }
    }

    @Test void handlerGroupsUseExactSelectorsIncludingReadPostAndHistoricalJobGet() throws Exception {
        assertGroup(com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController.class, "query", "fast_read");
        assertGroup(com.pinpop.extractionjob.api.ExtractionJobController.class, "get", "fast_read");
        assertGroup(com.pinpop.extractionjob.api.ExtractionJobController.class, "create", "async_admission");
        assertGroup(com.pinpop.auth.api.login.AuthLoginController.class, "callback", "auth_provider");
        assertGroup(com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteController.class, "find", "sync_extract");
        assertGroup(com.pinpop.announcements.api.AnnouncementController.class, "operatorList", "unmatched");
        assertGroup(com.pinpop.support.api.SupportController.class, "reply", "unmatched");
        assertGroup(com.pinpop.announcements.api.AnnouncementController.class, "list", "other");
        assertGroup(com.pinpop.support.api.SupportController.class, "create", "other");
        assertThat(HttpSliHandlers.group(null)).isEqualTo("unmatched");
    }

    @Test void unknown429And303AreBadAndServerFailureOverridesTypedExclusion() {
        var request = new MockHttpServletRequest();
        assertThat(HttpSliConfiguration.result(request, "auth_provider", 303, false)).isEqualTo("bad");
        assertThat(HttpSliConfiguration.result(request, "sync_extract", 429, false)).isEqualTo("bad");
        request.setAttribute(HttpSliConfiguration.RESULT, "excluded");
        assertThat(HttpSliConfiguration.result(request, "sync_extract", 429, false)).isEqualTo("excluded");
        assertThat(HttpSliConfiguration.result(request, "sync_extract", 503, false)).isEqualTo("bad");
        assertThat(HttpSliConfiguration.result(request, "sync_extract", 200, true)).isEqualTo("bad");
    }


    @Test void callableThreadReceivesOnlyTheNewServerContextAndRecordsOnce() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext()); context.register(Fixture.class,TraceFixture.class); context.refresh();
            var filter = context.getBean(HttpSliConfiguration.class).httpSliFilter(context.getBean(PrometheusMeterRegistry.class),
                context.getBeanProvider(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class),
                context.getBeanProvider(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.class)).getFilter();
            var mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filter).build();
            var result = mvc.perform(get("/sli/trace").header("traceparent",RuntimeTelemetryTest.PARENT).header("baggage","token="+RuntimeTelemetryTest.SECRET))
                .andExpect(request().asyncStarted()).andReturn();
            var done = mvc.perform(asyncDispatch(result)).andReturn();
            String carrier = done.getResponse().getContentAsString();
            assertThat(carrier).startsWith("00-").hasSize(55).doesNotContain("11111111111111111111111111111111");
            assertThat(context.getBean(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.class).capture()).isNull();
            context.getBean(com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink.class).flush();
            var signals = context.getBean(TraceFixture.class).spans;
            assertThat(signals).hasSize(1);
            assertThat(signals.getFirst().getSpanContext().getTraceId()).isEqualTo(carrier.substring(3,35));
        }
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class TraceFixture {
        final java.util.List<io.opentelemetry.sdk.trace.data.SpanData> spans = new java.util.concurrent.CopyOnWriteArrayList<>();
        @Bean(destroyMethod="close") com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink testSink() {
            return RuntimeTelemetryTest.capture(spans,new java.util.concurrent.CopyOnWriteArrayList<>(),1);
        }
        @Bean com.pinpop.opsobservability.application.port.in.RuntimeTelemetry testTelemetry(com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink sink) {
            return new com.pinpop.opsobservability.application.service.RuntimeTelemetryService(sink,false);
        }
        @Bean TraceEndpoint traceEndpoint(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry telemetry) { return new TraceEndpoint(telemetry); }
    }
    @RestController static class TraceEndpoint {
        final com.pinpop.opsobservability.application.port.in.RuntimeTelemetry telemetry;
        TraceEndpoint(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry telemetry) { this.telemetry=telemetry; }
        @GetMapping("/sli/trace") WebAsyncTask<String> trace() { return new WebAsyncTask<>(() -> telemetry.capture()); }
    }

    private static void assertGroup(Class<?> type, String name, String expected) {
        var method = java.util.Arrays.stream(type.getDeclaredMethods()).filter(value -> value.getName().equals(name))
            .filter(value -> java.lang.reflect.Modifier.isPublic(value.getModifiers())).findFirst().orElseThrow();
        assertThat(HttpSliHandlers.group(new HandlerMethod(org.mockito.Mockito.mock(type), method)))
            .isEqualTo(expected);
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false) @EnableWebMvc @Import(HttpSliConfiguration.class)
    static class Fixture {
        @Bean PrometheusMeterRegistry registry() { return ProductionMetricsTestRegistry.filtered(new PrometheusMeterRegistry(PrometheusConfig.DEFAULT)); }
        @Bean Endpoints endpoints() { return new Endpoints(); }
        @Bean SelectedFailureAdvice selectedFailureAdvice() { return new SelectedFailureAdvice(); }
    }

    @org.springframework.web.bind.annotation.RestControllerAdvice(assignableTypes = Endpoints.class)
    static class SelectedFailureAdvice {
        @org.springframework.web.bind.annotation.ExceptionHandler(com.pinpop.support.application.port.in.SupportUseCases.Failure.class)
        ResponseEntity<byte[]> failure(com.pinpop.support.application.port.in.SupportUseCases.Failure failure) {
            return new com.pinpop.support.api.SupportWire().failure(failure);
        }
    }

    @RestController
    static class Endpoints {
        @GetMapping("/sli/support-advice") ResponseEntity<byte[]> supportAdvice() {
            throw new com.pinpop.support.application.port.in.SupportUseCases.Failure(
                com.pinpop.support.application.port.in.SupportUseCases.Code.RATE_LIMITED, null, 60L);
        }
        @GetMapping("/sli/home-conflict") ResponseEntity<byte[]> homeConflict() {
            byte[] body = "{\"code\":\"REVISION_CONFLICT\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return com.pinpop.myhome.api.MyHomeWire.stored(java.nio.ByteBuffer.allocate(4 + body.length).putInt(409).put(body).array());
        }
        @GetMapping("/sli/home-unavailable") ResponseEntity<byte[]> homeUnavailable() { return com.pinpop.myhome.api.MyHomeWire.unavailable(); }
        @GetMapping("/sli/support-quota") ResponseEntity<byte[]> supportQuota() {
            return new com.pinpop.support.api.SupportWire().failure(new com.pinpop.support.application.port.in.SupportUseCases.Failure(
                com.pinpop.support.application.port.in.SupportUseCases.Code.RATE_LIMITED, null, 60L));
        }
        @GetMapping("/sli/saved-conflict") ResponseEntity<String> savedConflict() {
            var original = com.pinpop.savedplacecard.api.HttpOutcomeResponse.of(ResponseEntity.status(409).body("unchanged"),
                com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result.EXCLUDED);
            return com.pinpop.savedplacecard.api.HttpOutcomeResponse.preserve(ResponseEntity.status(original.getStatusCode())
                .headers(original.getHeaders()).header("Retry-After", "60").body(original.getBody()), original);
        }
        @GetMapping("/sli/good/{id}") ResponseEntity<String> good() { return ResponseEntity.ok("private-payload"); }
        @GetMapping("/sli/excluded") ResponseEntity<String> excluded() {
            return HttpOutcomeResponse.of(ResponseEntity.status(429).body("unchanged"), HttpOutcome.Result.EXCLUDED);
        }
        @GetMapping("/sli/async-bad") WebAsyncTask<ResponseEntity<String>> async() {
            return new WebAsyncTask<>(() -> HttpOutcomeResponse.of(ResponseEntity.ok("FAILED"), HttpOutcome.Result.BAD));
        }
    }
}
