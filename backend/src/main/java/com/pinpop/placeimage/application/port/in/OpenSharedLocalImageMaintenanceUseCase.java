package com.pinpop.placeimage.application.port.in;
import java.time.Duration;
import java.util.UUID;
/** Local CLI composition boundary; no write/read credentials or persistence adapter escapes. */
public interface OpenSharedLocalImageMaintenanceUseCase {
    Session open();
    interface Session extends AutoCloseable {boolean ready();boolean delete(UUID id,Duration timeout);void close();}
}
