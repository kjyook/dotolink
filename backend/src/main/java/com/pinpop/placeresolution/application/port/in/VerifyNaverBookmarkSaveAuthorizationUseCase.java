package com.pinpop.placeresolution.application.port.in;

import java.util.UUID;

/** Called after exact committed-receipt lookup, before a new MAP mutation. */
public interface VerifyNaverBookmarkSaveAuthorizationUseCase {
    void verify(UUID owner, UUID epoch, UUID itemId, String token, String candidateId,
            String saveProof, long deadlineNanos);
}
