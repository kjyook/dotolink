package com.pinpop.placeenrichment.application.service.operator;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;

import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.StoredAccepted;

final class OperatorEnrichmentMapping {
    private OperatorEnrichmentMapping() {}

    static <E extends Enum<E>> E value(Class<E> target, Enum<?> source) {
        return source == null ? null : Enum.valueOf(target, source.name());
    }

    static Accepted accepted(StoredAccepted stored) {
        return new Accepted(stored.publicPlaceId(), value(Acceptance.class, stored.status()),
                value(Mode.class, stored.mode()), value(BlockReason.class, stored.reason()), stored.retryAfter());
    }
}
