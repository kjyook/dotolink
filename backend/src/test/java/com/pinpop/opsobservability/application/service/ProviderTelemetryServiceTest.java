package com.pinpop.opsobservability.application.service;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.opsobservability.fixture.ProviderMetricsFixture;
import com.pinpop.opsobservability.infrastructure.price.ProviderPriceBook;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProviderTelemetryServiceTest {
    @Test void duplicateCallbacksAndReportedZeroRemainOneObservation() {
        try(var fixture=new ProviderMetricsFixture()) {
            var call=fixture.telemetry.open("tavily","search","none");
            call.dispatched();call.dispatched();call.result("success");call.result("timeout");
            call.usage(Map.of("credit",BigDecimal.ZERO),true,null,null);call.usage(Map.of("credit",BigDecimal.TEN),true,null,null);
            assertThat(fixture.count(ProviderMetricSchema.DISPATCH,"provider","tavily","operation","search")).isEqualTo(1);
            assertThat(fixture.count(ProviderMetricSchema.RESULT,"provider","tavily","outcome","success")).isEqualTo(1);
            assertThat(fixture.count(ProviderMetricSchema.COST,"provider","tavily","state","estimated")).isEqualTo(1);
            assertThat(fixture.count(ProviderMetricSchema.ESTIMATED,"provider","tavily")).isZero();
            var run=fixture.telemetry.open("apify","actor_run","none");
            run.usage(Map.of("run",BigDecimal.ONE),true,null,BigDecimal.ZERO);
            assertThat(fixture.count(ProviderMetricSchema.COST,"provider","apify","state","reported_provisional")).isEqualTo(1);
        }
    }
    @Test void unknownUnsupportedResumedMissingPricesAndPartialUnitsAreDistinct() {
        try(var fixture=new ProviderMetricsFixture()) {
            fixture.telemetry.open("gemini","generate_content","private-model-id").usage(Map.of("output_token",BigDecimal.ONE),false,null,null);
            fixture.telemetry.open("tavily","research_run","none").usage(Map.of("credit",BigDecimal.TEN),true,"resumed_unaccounted",null);
            fixture.telemetry.open("kakao","keyword_search","none").usage(Map.of("request",BigDecimal.ONE),true,null,null);
            fixture.telemetry.open("tavily","extract","none").usage(Map.of("credit",new BigDecimal("1e-400")),true,null,null);
            assertThat(fixture.count(ProviderMetricSchema.COST,"provider","gemini","state","missing_usage")).isEqualTo(1);
            assertThat(fixture.count(ProviderMetricSchema.COST,"provider","tavily","state","resumed_unaccounted")).isEqualTo(1);
            assertThat(fixture.count(ProviderMetricSchema.USAGE,"provider","tavily","operation","research_run")).isZero();
            assertThat(fixture.count(ProviderMetricSchema.COST,"provider","kakao","state","missing_price")).isEqualTo(1);
            assertThat(fixture.count(ProviderMetricSchema.COST,"provider","tavily","state","missing_usage")).isEqualTo(1);
            assertThat(fixture.scrape()).doesNotContain("private-model-id");
        }
    }
    @Test void embeddingCompletenessRequiresOnlyActualInputTokensAndDistinguishesMissingUsageAndPrice() {
        var totals=new java.util.HashMap<String,Double>();
        var sink=(com.pinpop.opsobservability.application.port.out.ProviderMetricSink)(name,labels,value)->totals.merge(name+labels.toString(),value,Double::sum);
        var service=new ProviderTelemetryService(sink,ProviderPriceBook.load(null),Clock.fixed(java.time.Instant.parse("2026-10-23T00:00:00Z"),java.time.ZoneOffset.UTC));
        var call=service.open("gemini","batch_embed_contents","gemini-embedding-2");call.dispatched();call.result("success");
        call.usage(Map.of("input_uncached_token",new BigDecimal("1000")),true,"estimated",null);
        assertThat(totals.entrySet().stream().filter(e->e.getKey().startsWith(ProviderMetricSchema.ESTIMATED)).mapToDouble(Map.Entry::getValue).sum()).isCloseTo(0.0002,within(0.000000001));
        assertThat(totals.keySet()).noneMatch(k->k.contains("input_cached_token")||k.contains("output_token")||k.contains("thinking_token"));
        service.open("gemini","batch_embed_contents","gemini-embedding-2").usage(Map.of(),false,"missing_usage",null);
        assertThat(totals.entrySet().stream().filter(e->e.getKey().contains("state=missing_usage")).mapToDouble(Map.Entry::getValue).sum()).isEqualTo(1);
        var noPrices=ProviderPriceBook.parse("{\"schemaVersion\":1,\"prices\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        new ProviderTelemetryService(sink,noPrices,Clock.systemUTC()).open("gemini","batch_embed_contents","gemini-embedding-2")
                .usage(Map.of("input_uncached_token",BigDecimal.TEN),true,"estimated",null);
        assertThat(totals.entrySet().stream().filter(e->e.getKey().contains("state=missing_price")).mapToDouble(Map.Entry::getValue).sum()).isEqualTo(1);
    }
    @Test void sinkFailureCannotEscapeOrAffectCallLifecycle() {
        var service=new ProviderTelemetryService((name,labels,value)->{throw new IllegalStateException("private-marker");},ProviderPriceBook.load(null),Clock.systemUTC());
        assertThatCode(()->{service.activate("tavily","search","none");var call=service.open("tavily","search","none");call.dispatched();call.result("success");call.usage(Map.of("credit",BigDecimal.ONE),true,null,null);}).doesNotThrowAnyException();
    }
}
