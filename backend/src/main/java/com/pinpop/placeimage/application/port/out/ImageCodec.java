package com.pinpop.placeimage.application.port.out;

import java.time.Duration;

public interface ImageCodec {
    Encoded encode(byte[] input, Duration remaining) throws ImageFailure;
    /** inputByteCount is the measured complete input, or -1 when a custom processor did not measure it. */
    record Encoded(byte[] bytes, int width, int height, int inputByteCount, int sourceShortSide) {
        public Encoded(byte[] bytes, int width, int height, int inputByteCount) { this(bytes, width, height, inputByteCount, Math.min(width, height)); }
        public Encoded(byte[] bytes, int width, int height) { this(bytes, width, height, -1); }
        public Encoded { bytes = bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
        @Override public String toString() { return "Encoded[width=" + width + ", height=" + height + ", bytes=" + bytes.length + "]"; }
    }
}
