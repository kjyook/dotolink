package com.pinpop.extractionjob.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface RetentionNotificationUseCases {

    Resolved resolve(UUID owner, UUID installation, byte[] digest);
    Preview preview(UUID actor, Audience audience, String title, String body);
    Receipt confirm(UUID actor, UUID preview, byte[] keyDigest);
    List<Batch> batches(UUID actor);

    enum Audience { SELF_TEST, REGISTERED }
    enum Destination { CARD_DETAIL, LIBRARY, APP_HOME }
    enum Problem { NOT_FOUND, FORBIDDEN, CONFLICT, EXPIRED, RECIPIENT_COUNT, UNAVAILABLE }

    record Resolved(Destination destination, UUID cardId, boolean firstOpen, boolean operator) {}
    record Preview(UUID previewId, Audience audience, String title, String body, int recipientCount,
        Instant opensAt, Instant expiresAt, Instant previewExpiresAt) {}
    record Receipt(UUID batchId, Instant opensAt, Instant expiresAt) {}
    record Batch(UUID batchId, Audience audience, Instant opensAt, Instant expiresAt, Instant createdAt,
        Instant closedAt, int recipientCount, int pendingCount, int inProgressCount, int acceptedCount,
        int skippedCount, int failedCount, int unknownCount, int expiredCount, int deletedCount) {}

    final class Failure extends RuntimeException {
        private final Problem problem;
        public Failure(Problem problem) {
            super(problem.name());
            this.problem = problem;
        }
        public Problem problem() { return problem; }
    }
}
