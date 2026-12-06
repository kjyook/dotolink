package com.pinpop.placeenrichment.domain.mapfirst;

/** Closed group-level explanations; never a URL, filename, description or place identifier. */
public enum ImageExclusionReason {
    MOVING_MEDIA, CLIP_URL, STICKER_URL, DESCRIPTION, FILENAME, INVALID_FILENAME_ENCODING, STRUCTURAL_OR_TARGET_SCOPE
}
