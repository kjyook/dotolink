package com.pinpop.placeenrichment.application.port.out;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates;
public interface SharedEnrichmentImageStage {
    String collect(Job job,NaverDirectImageCandidates.Selection selection);
    default String collectProgressive(Job job,NaverDirectImageCandidates.Selection selection) {
        throw new IllegalStateException("progressive images unavailable");
    }
}
