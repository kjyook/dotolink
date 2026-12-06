package com.pinpop.placeimage.application.port.out;
import java.time.Duration;
public interface ImageObjectStore {
    void put(String objectKey, byte[] webp, Duration remaining);
}
