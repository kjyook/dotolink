package com.pinpop.extractionjob.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Each persistent stage is a DB unit of work. The caller owns its elapsed-time deadline. */
public interface RunRetentionNotificationUseCase {
    boolean prepare(long deadline);
    List<Claim> claim(long deadline);
    Optional<Submission> begin(Claim claim, long deadline);
    void finish(Submission submission, Outcome outcome, Instant retryAfter, long providerNanos, long deadline);

    enum Outcome { ACCEPTED, RETRY, INVALID_DEVICE, FAILED, UNKNOWN }
    record Claim(UUID id, UUID fence) {}
    record Submission(Claim claim, UUID apnsId, String deviceToken, String environment, String bundleId,
        String title, String body, String locator, boolean operator, long queueAgeMillis, long sendDeadlineNanos) {
        @Override public String toString() { return "Submission[redacted]"; }
    }
}
