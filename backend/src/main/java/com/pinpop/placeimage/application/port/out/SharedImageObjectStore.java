package com.pinpop.placeimage.application.port.out;
import java.time.Duration;
import java.util.UUID;
public interface SharedImageObjectStore extends AutoCloseable {
    default void close() {}
    boolean ready();
    byte[] read(UUID imageId,String version,Duration budget);
    String put(UUID imageId,byte[] webp,Duration budget);
    /** True only after every version and delete marker for this exact opaque key is absent. */
    boolean deleteAllVersions(UUID imageId,Duration budget);
}
