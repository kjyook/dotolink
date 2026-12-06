package com.pinpop.placeimage.application.port.in;
import java.time.Duration;
import java.util.UUID;
/** Only invoked after current owned-card/membership/source authorization; never exposes an object URL. */
public interface ReadSharedImageObjectUseCase {
    boolean ready();
    byte[] read(UUID imageId,String version,Duration remaining);
}
