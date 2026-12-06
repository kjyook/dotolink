package com.pinpop.placeenrichment.worker.consumer;

import com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import java.nio.charset.StandardCharsets;

/** A held delivery returns to SQS instead of occupying a consumer in a Rabbit recovery loop. */
public final class SqsPlaceEnrichmentConsumer {
    private final PlaceEnrichmentRequestDecoder decoder;
    private final PlaceEnrichmentTraceContext traces;
    private final ConsumePlaceEnrichmentJobUseCase consumer;
    private final PlaceEnrichmentConsumerPrerequisites prerequisites;
    private final PlaceEnrichmentConsumerReadiness readiness;
    private final java.util.function.ToIntFunction<PlaceEnrichmentRequestDecoder.DecodedRequest> dueTime;

    public SqsPlaceEnrichmentConsumer(PlaceEnrichmentRequestDecoder decoder,
            ConsumePlaceEnrichmentJobUseCase consumer, PlaceEnrichmentConsumerPrerequisites prerequisites,
            PlaceEnrichmentConsumerReadiness readiness) {
        this(decoder, consumer, prerequisites, readiness, request -> 0);
    }

    public SqsPlaceEnrichmentConsumer(PlaceEnrichmentRequestDecoder decoder,
            ConsumePlaceEnrichmentJobUseCase consumer, PlaceEnrichmentConsumerPrerequisites prerequisites,
            PlaceEnrichmentConsumerReadiness readiness,
            java.util.function.ToIntFunction<PlaceEnrichmentRequestDecoder.DecodedRequest> dueTime) {
        this(decoder, consumer, prerequisites, readiness, dueTime, PlaceEnrichmentTraceContext.none());
    }

    public SqsPlaceEnrichmentConsumer(PlaceEnrichmentRequestDecoder decoder, ConsumePlaceEnrichmentJobUseCase consumer,
            PlaceEnrichmentConsumerPrerequisites prerequisites, PlaceEnrichmentConsumerReadiness readiness,
            java.util.function.ToIntFunction<PlaceEnrichmentRequestDecoder.DecodedRequest> dueTime, PlaceEnrichmentTraceContext traces) {
        this.traces = traces; this.dueTime = dueTime;
        this.decoder = decoder; this.consumer = consumer;
        this.prerequisites = prerequisites; this.readiness = readiness;
    }

    public int handle(String body) { return handle(body, null); }

    public int handle(String body, String traceparent) {
        try (var scope = PlaceEnrichmentTraceContext.consumer(traces, traceparent)) { return handleBody(body); }
    }

    private int handleBody(String body) {
        try {
            var decoded = decoder.decodeBody(body.getBytes(StandardCharsets.UTF_8));
            var check = prerequisites.check(decoded.profile());
            if (!check.ready()) return 60;
            int remaining = dueTime.applyAsInt(decoded);
            if (remaining > 0) return remaining;
            readiness.ready();
            var result = consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(
                    decoded.jobId(), decoded.providerPlaceId(), decoded.requestedAt(), decoded.profile()));
            return switch (result.outcome()) {
                case ACK -> 0;
                case REJECT_NO_REQUEUE -> -1;
                case HOLD_THEN_NACK_REQUEUE -> {
                    if (result.holdState() == null) yield 60;
                    // One bounded reconciliation preserves the existing fence; further recovery is redelivery.
                    yield switch (consumer.reconcile(result.holdState()).status()) {
                        case ACK -> 0;
                        case REJECT_NO_REQUEUE -> -1;
                        case NACK_REQUEUE, RETRY_PROBE -> 60;
                    };
                }
            };
        } catch (PlaceEnrichmentRequestDecoder.TransportPoison poison) { return -1; }
        catch (RuntimeException unavailable) { return 60; }
    }
}
