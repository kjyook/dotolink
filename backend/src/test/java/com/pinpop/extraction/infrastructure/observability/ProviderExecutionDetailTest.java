package com.pinpop.extraction.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.*;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

class ProviderExecutionDetailTest {
    @Test void defaultAndTypedCarriersCannotContainSensitiveFreeText() {
        assertThat(Create.notEvaluated().failure()).isEqualTo(Failure.NOT_EVALUATED);
        for (var type : new Class<?>[]{Create.class, Cleanup.class}) {
            for (var component : type.getRecordComponents()) {
                assertThat(component.getType().isEnum() || Number.class.isAssignableFrom(component.getType()) || component.getType() == int.class).isTrue();
            }
        }
        assertThat(CleanupReason.from("R7_FORBIDDEN_PROVIDER_MESSAGE")).isEqualTo(CleanupReason.OTHER);
    }
    @Test void boundsAndSaturationRejectContradictoryFacts() {
        assertThatThrownBy(() -> new Create(Invocation.INVOKED, Failure.NONE, Flag.NO, 99, 1L, Flag.NO, 7000L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Create(Invocation.INVOKED, Failure.NONE, Flag.NO, 200, 60001L, Flag.NO, 7000L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Create(Invocation.INVOKED, Failure.NONE, Flag.NO, 200, 1L, Flag.YES, 7000L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Create(Invocation.NOT_INVOKED, Failure.NOT_STARTED, Flag.YES, null, null, Flag.NO, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Create(Invocation.INVOKED, Failure.KNOWN_ID_INVALID_RUN, Flag.NO, 200, 1L, Flag.NO, 7000L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Create(Invocation.INVOKED, Failure.HTTP_NON_2XX, Flag.NO, 200, 1L, Flag.NO, 7000L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> new Cleanup(CleanupDisposition.ATTEMPTED_UNCONFIRMED, null, CleanupReason.NONE, 0, 1, Flag.NO)).doesNotThrowAnyException();
        assertThatThrownBy(() -> new Cleanup(CleanupDisposition.NOT_ATTEMPTED_NO_RUN_ID, CleanupStatus.FAILED, CleanupReason.PROVIDER_CLEANUP_UNCONFIRMED, 1, 0, Flag.NO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Cleanup(CleanupDisposition.ATTEMPTED_FAILED, CleanupStatus.FAILED, CleanupReason.PROVIDER_CLEANUP_FAILED, 0, 0, Flag.NO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Cleanup(CleanupDisposition.ATTEMPTED_FAILED, CleanupStatus.FAILED, CleanupReason.PROVIDER_CLEANUP_FAILED, 0, 1001, Flag.NO)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void logsOnlyClosedFactsAndUsesIndependentTemplates() {
        try (var logs = new CapturedPipelineLogs(LoggingProviderObservationSink.class)) {
            var sink = new LoggingProviderObservationSink();
            sink.recordCreateDetail(new Create(Invocation.INVOKED, Failure.EXCHANGE_TIMEOUT, Flag.NO, 202, 7001L, Flag.NO, 7000L, 3000L));
            sink.recordCleanupDetail(new Cleanup(CleanupDisposition.NOT_ATTEMPTED_NO_RUN_ID, CleanupStatus.FAILED,
                    CleanupReason.PROVIDER_CLEANUP_UNCONFIRMED, 0, 0, Flag.NO));
            assertThat(logs.messages()).containsExactly(
                    "pipeline provider=APIFY stage=CREATE event=CREATE_DETAIL invocation=INVOKED failure=EXCHANGE_TIMEOUT run_id_known=NO http_status=202 elapsed_ms=7001 elapsed_saturated=NO request_timeout_ms=7000 connect_timeout_ms=3000",
                    "pipeline provider=APIFY stage=CLEANUP event=CLEANUP_DETAIL disposition=NOT_ATTEMPTED_NO_RUN_ID outcome=FAILED reason=PROVIDER_CLEANUP_UNCONFIRMED control_invocations=0 delete_invocations=0 counts_saturated=NO");
            logs.assertSafe();
        }
    }
    @Test void eachDetailLoggerFailureIsContainedAndOldSamRemainsUsable() {
        ProviderObservationSink lambda = ignored -> { };
        assertThatCode(() -> { lambda.recordCreateDetail(Create.notEvaluated()); lambda.recordCleanupDetail(null); }).doesNotThrowAnyException();
        for (var broken : new String[]{"CREATE_DETAIL", "CLEANUP_DETAIL"}) {
            Logger logger = mock(Logger.class, invocation -> {
                if (invocation.getMethod().getName().equals("info") && invocation.getArgument(0, String.class).contains(broken))
                    throw new IllegalStateException("R7_FORBIDDEN_PROVIDER_MESSAGE");
                return null;
            });
            var sink = new LoggingProviderObservationSink(logger);
            assertThatCode(() -> {
                sink.recordCreateDetail(Create.notEvaluated());
                sink.recordCleanupDetail(new Cleanup(CleanupDisposition.NOT_APPLICABLE, CleanupStatus.NOT_APPLICABLE, CleanupReason.NONE, 0, 0, Flag.NO));
            }).doesNotThrowAnyException();
            assertThat(org.mockito.Mockito.mockingDetails(logger).getInvocations()).hasSize(2);
        }
    }
}
