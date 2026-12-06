package com.pinpop.extractionjob.infrastructure.messaging;

import com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext;
import com.pinpop.extractionjob.application.port.out.ExtractionJobMessagePublisher;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

public final class SqsExtractionJobPublisher implements ExtractionJobMessagePublisher {
    private final SqsExtractionJobQueue queue;
    private final ExtractionJobTraceContext traces;
    private final Function<UUID, String> encoder;

    public SqsExtractionJobPublisher(SqsExtractionJobQueue queue, Function<UUID, String> encoder) {
        this(queue, encoder, ExtractionJobTraceContext.none());
    }

    public SqsExtractionJobPublisher(SqsExtractionJobQueue queue, Function<UUID, String> encoder, ExtractionJobTraceContext traces) {
        this.traces = traces;
        this.queue = queue;
        this.encoder = encoder;
    }

    @Override public boolean publish(UUID jobId, BooleanSupplier finalEligibility) {
        return publish(jobId, finalEligibility, null);
    }

    @Override public boolean publish(UUID jobId, BooleanSupplier finalEligibility, String originTraceparent) {
        try (var scope = ExtractionJobTraceContext.producer(traces, originTraceparent)) {
            return queue.send(encoder.apply(jobId), 0, Duration.ofSeconds(5), finalEligibility, scope.traceparent());
        }
    }
}
