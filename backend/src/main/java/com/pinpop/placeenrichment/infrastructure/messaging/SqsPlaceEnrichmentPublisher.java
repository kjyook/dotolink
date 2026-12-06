package com.pinpop.placeenrichment.infrastructure.messaging;

import com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import java.nio.charset.StandardCharsets;

public final class SqsPlaceEnrichmentPublisher implements PlaceEnrichmentMessagePublisherPort {
    private final SqsPlaceEnrichmentQueue queue;
    private final PlaceEnrichmentTraceContext traces;
    private final RabbitPlaceEnrichmentRequestEncoder encoder = new RabbitPlaceEnrichmentRequestEncoder();

    public SqsPlaceEnrichmentPublisher(SqsPlaceEnrichmentQueue queue) { this(queue, PlaceEnrichmentTraceContext.none()); }
    public SqsPlaceEnrichmentPublisher(SqsPlaceEnrichmentQueue queue, PlaceEnrichmentTraceContext traces) { this.queue = queue; this.traces = traces; }

    @Override public PublishResult publish(PublishRequest request, Route route) {
        String parent = route == Route.RETRY_60_SECONDS ? PlaceEnrichmentTraceContext.capture(traces) : request.originTraceparent();
        try (var scope = PlaceEnrichmentTraceContext.producer(traces, parent)) {
        return queue.send(new String(encoder.encode(request), StandardCharsets.UTF_8),
                route == Route.RETRY_60_SECONDS ? 60 : 0, DECISION_TIMEOUT, () -> true, scope.traceparent())
                ? PublishResult.CONFIRMED : PublishResult.PUBLISH_UNKNOWN;
        }
    }
}
