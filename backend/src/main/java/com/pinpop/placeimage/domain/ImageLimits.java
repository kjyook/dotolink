package com.pinpop.placeimage.domain;

/** One collection delivery, independent of the text enrichment budget. */
public final class ImageLimits {
    public static final int CANDIDATES = 8, STORED = 3, REDIRECTS = 3;
    public static final int INPUT_BYTES = 8 * 1024 * 1024, OUTPUT_BYTES = 1024 * 1024;
    public static final long PIXELS = 25_000_000;
    public static final int LONG_SIDE = 1280;
    public static final int DIRECT_MIN_SHORT_SIDE = 320;
    public static final float QUALITY = 0.8f;
    public static final int CANDIDATE_SECONDS = 5, DELIVERY_SECONDS = 40;
    public static final String POLICY = "place-images.v1";
    private ImageLimits() { }
}
