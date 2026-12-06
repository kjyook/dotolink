package com.pinpop.placeenrichment.application.port.out;

import java.time.Duration;
import java.util.Set;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointEvidence;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;

/** V3 only: one reservation and one bounded acquisition across search and observed-ID mobile. */
public interface DirectPlaceEvidencePort {
    default NaverJointEvidence collect(TargetProfile target, Set<String> allowedFields, Duration remaining,
            NeutralEnrichmentCallAccess.Reservation reservation, com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion version) {
        if(version != com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V3)
            throw new IllegalArgumentException("unsupported direct evidence parser");
        return collect(target,allowedFields,remaining,reservation);
    }
    /** Delivery-local deterministic recovery from the same core/ID-bound response only. */
    default java.util.List<com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation> photos(NaverJointEvidence evidence,TargetProfile target){return evidence.photoSources();}
    NaverJointEvidence collect(TargetProfile target, Set<String> allowedFields, Duration remaining,
        NeutralEnrichmentCallAccess.Reservation reservation);
}
