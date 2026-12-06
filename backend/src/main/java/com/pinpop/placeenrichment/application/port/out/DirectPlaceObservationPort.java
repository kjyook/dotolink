package com.pinpop.placeenrichment.application.port.out;

import java.time.Duration;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;

/** A single request-local public document observation; reservation is owned by the use case. */
public interface DirectPlaceObservationPort {
    default NaverPlaceObservation observe(TargetProfile target, java.util.Set<String> allowedFields, Duration remaining,
            NeutralEnrichmentCallAccess.Reservation reservation, com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion version) {
        if (version != com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V1) throw new IllegalArgumentException("unsupported direct parser");
        return observe(target, allowedFields, remaining, reservation);
    }
    NaverPlaceObservation observe(TargetProfile target, java.util.Set<String> allowedFields, Duration remaining, NeutralEnrichmentCallAccess.Reservation reservation);
}
