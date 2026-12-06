package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.UUID;

/** Current owner/result rights, checked without paid providers during composition and save. */
@FunctionalInterface
public interface AsyncSelectionAuthority {
    boolean permits(UUID ownerId, UUID jobId, long revision, byte[] digest,
            long expiresAt, long remainingMillis);
}
