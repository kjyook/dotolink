package com.pinpop.extractionjob.application.port.in;
import java.util.UUID;
@FunctionalInterface
public interface CheckExtractionSelectionAuthorityUseCase {
    boolean permits(UUID ownerId, UUID jobId, long revision, byte[] digest, long expiresAt, long remainingMillis);
    /** Must be called inside the save transaction; lock is held through its commit. */
    default boolean lockForSave(UUID ownerId, UUID jobId, long revision, byte[] digest, long expiresAt, long proofExpiresAt) { return false; }
    default boolean lockNaverForSave(UUID owner,UUID epoch,UUID job,long revision,byte[] digest,long resultExpiresAt,long proofExpiresAt){return false;}
}
