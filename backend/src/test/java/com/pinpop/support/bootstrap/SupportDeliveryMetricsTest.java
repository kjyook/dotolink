package com.pinpop.support.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.support.application.port.out.SupportNotificationPort;
import com.pinpop.support.application.port.out.SupportNotificationPort.*;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SupportDeliveryMetricsTest {
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    @AfterEach void closeRegistry() { registry.close(); }
    private final Metadata metadata = new Metadata("SUP-AAAAAAAAAAAA", "BUG", "WEB", "1.2", "42", Instant.parse("2026-10-22T00:00:00Z"), "합성 비공개 제목", "합성 비공개 문의 본문");

    @Test void successReturnsTheOriginalResultAndOnlyClosedLabelsWithoutMetadata() {
        var result = Result.sent("123456789");
        var port = new SupportDeliveryMetrics(value -> { assertThat(value).isSameAs(metadata); return result; }, registry);
        assertThat(port.send(metadata)).isSameAs(result);
        assertThat(registry.getMeters()).hasSize(1);
        var counter = registry.get("pinpop.support.delivery_results").tags("outcome", "success", "failure", "none").counter();
        assertThat(counter.count()).isEqualTo(1);
        assertThat(counter.getId().getTags()).extracting(tag -> tag.getKey() + "=" + tag.getValue())
            .containsExactly("failure=none", "outcome=success");
        assertThat(registry.getMeters().toString()).doesNotContain(metadata.title(),metadata.body(),metadata.number());
    }

    @ParameterizedTest @EnumSource(Failure.class)
    void everyClosedFailureIsRecordedIncludingNonterminalOutcomes(Failure failure) {
        var result = failure == Failure.RATE_LIMITED ? Result.limited(new BigDecimal("120.5")) : Result.failed(failure);
        assertThat(new SupportDeliveryMetrics(value -> result, registry).send(metadata)).isSameAs(result);
        assertThat(registry.get("pinpop.support.delivery_results").tags("outcome", "failure", "failure", failure.name()).counter().count()).isEqualTo(1);
        assertThat(registry.getMeters()).hasSize(1);
    }

    @Test void unexpectedPortExceptionRecordsTheSameNetworkOutcomeUsedByTheService() {
        var failure = new IllegalStateException("synthetic private material");
        var port = new SupportDeliveryMetrics(value -> { throw failure; }, registry);
        assertThatThrownBy(() -> port.send(metadata)).isSameAs(failure);
        assertThat(registry.get("pinpop.support.delivery_results").tags("outcome", "failure", "failure", "NETWORK").counter().count()).isEqualTo(1);
        assertThat(registry.getMeters().toString()).doesNotContain("synthetic private material", metadata.number(),metadata.title(),metadata.body());
    }

    @Test void missingRegistryDoesNotPreventDelivery() {
        var result = Result.sent("123456789");
        assertThat(new SupportDeliveryMetrics(value -> result, null).send(metadata)).isSameAs(result);
    }

    @Test void brokenRegistryCannotMaskSuccessOrReplaceTheOriginalPortException() {
        var registry = mock(MeterRegistry.class);
        when(registry.counter(anyString(), any(String[].class))).thenThrow(new IllegalStateException("synthetic registry failure"));
        var result = Result.sent("123456789");
        assertThat(new SupportDeliveryMetrics(value -> result, registry).send(metadata)).isSameAs(result);
        var failure = new IllegalStateException("synthetic port failure");
        SupportNotificationPort port = new SupportDeliveryMetrics(value -> { throw failure; }, registry);
        assertThatThrownBy(() -> port.send(metadata)).isSameAs(failure);
    }
}
