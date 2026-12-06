package com.pinpop.extractionjob.worker.consumer;

import com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import java.nio.charset.StandardCharsets;

/** Returns delete (0), DLQ (-1), or retry visibility seconds to the delivery composition. */
public final class SqsExtractionJobConsumer {
    private final ExtractionJobMessageCodec codec;
    private final ExtractionJobTraceContext traces;
    private final RunExtractionJobUseCase jobs;

    public SqsExtractionJobConsumer(ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs) {
        this(codec, jobs, ExtractionJobTraceContext.none());
    }

    public SqsExtractionJobConsumer(ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs, ExtractionJobTraceContext traces) {
        this.traces = traces; this.codec = codec; this.jobs = jobs;
    }

    public int handle(String body) { return handle(body, null); }

    public int handle(String body, String traceparent) {
        try (var scope = ExtractionJobTraceContext.consumer(traces, traceparent)) { return handleBody(body); }
    }

    private int handleBody(String body) {
        try {
            return switch (jobs.run(codec.decode(body.getBytes(StandardCharsets.UTF_8)))) {
                case ACK -> 0;
                case REJECT_NO_REQUEUE -> -1;
                case NACK_REQUEUE -> 60;
            };
        } catch (ExtractionJobMessageCodec.Poison poison) { return -1; }
        catch (RuntimeException unavailable) { return 60; }
    }
}
