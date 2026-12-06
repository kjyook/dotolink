package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;
import java.io.IOException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.*;
import org.junit.jupiter.api.Test;

class CreateRequestDiagnosticsTest {
    @Test void typedCausePriorityNeverMatchesSensitiveMessages() {
        assertThat(CreateRequestDiagnostics.classify(new IOException("HttpTimeoutException"))).isEqualTo(Failure.IO_ERROR);
        assertThat(CreateRequestDiagnostics.classify(new HttpTimeoutException("private") {{ initCause(new HttpConnectTimeoutException("private")); }}))
                .isEqualTo(Failure.CONNECT_TIMEOUT);
        assertThat(CreateRequestDiagnostics.classify(new IOException("private", new UnknownHostException("private")))).isEqualTo(Failure.DNS_ERROR);
        var cycle = new IOException("private"); var second = new IOException("private", cycle); cycle.initCause(second);
        assertThat(CreateRequestDiagnostics.classify(cycle)).isEqualTo(Failure.IO_ERROR);
    }
    @Test void timeIsMonotonicBoundedRoundedUpAndFrozenAgainstLateHeaders() {
        var now = new AtomicLong(); var detail = new CreateRequestDiagnostics(now::get);
        detail.requestTimeout(Duration.ofNanos(1)); detail.connectTimeout(Duration.ofMillis(1001));
        detail.invoked(); detail.headers(202); now.set(Duration.ofMillis(65000).toNanos()); detail.freeze();
        detail.headers(503); detail.failure(Failure.IO_ERROR); now.set(0);
        var value = detail.snapshot();
        assertThat(value.elapsedMillis()).isEqualTo(60000); assertThat(value.elapsedSaturated()).isEqualTo(Flag.YES);
        assertThat(value.requestTimeoutMillis()).isEqualTo(1); assertThat(value.connectTimeoutMillis()).isEqualTo(1001);
        assertThat(value.httpStatus()).isEqualTo(202); assertThat(value.failure()).isEqualTo(Failure.NONE);
    }
    @Test void clockAndClassifierFaultsDegradeToUnevaluatedWithoutEscaping() {
        var badClock = new CreateRequestDiagnostics(() -> { throw new IllegalStateException("private"); });
        badClock.invoked(); badClock.headers(200);
        assertThat(badClock.snapshot().invocation()).isEqualTo(Invocation.NOT_EVALUATED);
        var badCause = new CreateRequestDiagnostics(System::nanoTime);
        badCause.invoked(); badCause.failed(new IOException("private") { @Override public synchronized Throwable getCause() { throw new IllegalStateException("private"); } });
        assertThat(badCause.snapshot().invocation()).isEqualTo(Invocation.NOT_EVALUATED);
    }
    @Test void unavailableOrOutOfRangeConfigurationIsNotInventedAndDurationDoesNotOverflow() {
        var detail = new CreateRequestDiagnostics(() -> 0);
        detail.requestTimeout(Duration.ofSeconds(Long.MAX_VALUE)); detail.connectTimeout(null); detail.invoked();
        assertThat(detail.snapshot().requestTimeoutMillis()).isNull(); assertThat(detail.snapshot().connectTimeoutMillis()).isNull();
    }
}
