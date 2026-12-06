package com.pinpop.placeimage.domain;

/** Normal exclusion for the explicit naver-direct-images.v1 policy, not a transport retry. */
public final class ImageQualityRejection extends RuntimeException {
    public ImageQualityRejection() { super("LOW_RESOLUTION", null, false, false); }
}
