package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.out.ImageCollectionObserver;
import com.pinpop.placeimage.domain.ImageLimits;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

final class PlaceImageMetrics implements ImageCollectionObserver {
    private final MeterRegistry registry;
    PlaceImageMetrics(MeterRegistry registry) { this.registry=registry; }
    @Override public void record(Event event) {
        Tags tags=Tags.of("policy",ImageLimits.POLICY,"basis",event.basis().name(),"outcome",event.outcome().name());
        registry.counter("pinpop.place.images.collections",tags.and("reason",event.reason().name())).increment();
        registry.counter("pinpop.place.images.candidates",tags).increment(event.candidates());
        registry.counter("pinpop.place.images.attempts",tags).increment(event.attempts());
        registry.counter("pinpop.place.images.stored",tags).increment(event.stored());
        registry.counter("pinpop.place.images.download.measured.bytes",tags).increment(event.measuredInputBytes());
        registry.counter("pinpop.place.images.download.unmeasured.attempts",tags).increment(event.unmeasuredInputAttempts());
        registry.counter("pinpop.place.images.upload.confirmed.bytes",tags).increment(event.confirmedUploadBytes());
        registry.counter("pinpop.place.images.upload.unconfirmed.attempts",tags).increment(event.unconfirmedUploadAttempts());
        event.rejections().forEach((reason,count)->registry.counter("pinpop.place.images.rejections",tags.and("reason",reason.name())).increment(count));
        registry.timer("pinpop.place.images.duration",tags).record(event.duration());
    }
}
