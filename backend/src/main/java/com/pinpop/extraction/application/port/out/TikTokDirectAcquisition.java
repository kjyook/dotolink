package com.pinpop.extraction.application.port.out;

import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Command;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Result;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Normalizer;

@FunctionalInterface
public interface TikTokDirectAcquisition {
    Result acquire(Command command, Normalizer normalize);

    default InstagramOcrMediaAcquisition.Photos openCarousel(java.util.List<java.net.URI> slides,
            java.time.Duration budget, java.util.function.BooleanSupplier cancelled) {
        return null;
    }
}
