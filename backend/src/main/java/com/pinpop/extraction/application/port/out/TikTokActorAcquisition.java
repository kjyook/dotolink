package com.pinpop.extraction.application.port.out;

import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.ContentType;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Fallback;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Result;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Normalizer;

@FunctionalInterface
public interface TikTokActorAcquisition {
    Result acquire(Target post, ContentType expectedType, Fallback authority, Normalizer normalize);
}
