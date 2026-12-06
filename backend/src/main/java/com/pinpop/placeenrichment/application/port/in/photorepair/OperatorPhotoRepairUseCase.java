package com.pinpop.placeenrichment.application.port.in.photorepair;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OperatorPhotoRepairUseCase {
    int PAGE_SIZE = 50;

    enum Reason {
        STALE_SELECTION, PHOTO_PRESENT, SOURCE_NOT_ALLOWED, ALREADY_RUNNING, COOLDOWN,
        ADMISSION_DISABLED, WORKER_UNAVAILABLE, BUDGET_UNAVAILABLE, GLOBAL_CAPACITY
    }

    enum Failure { FORBIDDEN, NOT_READY, INVALID_KEY, KEY_EXPIRED, KEY_CONFLICT, UNAVAILABLE }

    final class Rejected extends RuntimeException {
        private final Failure failure;

        public Rejected(Failure failure) {
            super(failure.name());
            this.failure = failure;
        }

        public Failure failure() { return failure; }
    }

    record Selection(UUID publicPlaceId, String selectionVersion) { }
    record Candidate(UUID publicPlaceId, String name, String address, String selectionVersion) { }
    record Page(List<Candidate> items, UUID nextCursor) { }
    record Result(UUID publicPlaceId, String status, Reason reason, Instant retryAt) { }

    Page list(UUID actor, UUID cursor);
    List<Result> submit(UUID actor, String key, List<Selection> selection);
}
