package com.pinpop.placeimage.application.port.out;

import java.net.URI;
import java.time.Duration;

/** URL lives only for this invocation. Implementations must not retain it in errors or state. */
public interface ImageAssetProcessor {
    ImageCodec.Encoded fetchAndEncode(URI image, Duration remaining);
}
