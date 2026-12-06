package com.pinpop.support.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Application chooses each short unit of work; bootstrap supplies its mechanism. */
public interface SupportDeliveryStore {
    record Candidate(UUID eventId, UUID ticketId) {}
    record Control(UUID token, Instant until, Instant cooldown) {}
    record Row(Candidate candidate, SupportNotificationPort.Metadata metadata, Instant expiresAt,
               String state, int attempts, int manualAttempts, int requestedRetries, Instant lastAttempt,
               Instant nextAttempt, UUID token, Instant until) {}
    interface Session {
        Instant now();
        Optional<Control> control();
        Optional<Control> completionControl();
        boolean takeControl(UUID token, Instant until);
        boolean renewControl(UUID token, Instant until);
        void extendCooldown(Instant until);
        List<Candidate> due(int maximum);
        Optional<Row> lock(Candidate candidate);
        Optional<Row> completionRow(Candidate candidate);
        boolean claim(Row row, UUID globalToken, UUID token, Instant until, boolean manual);
        boolean transition(Row row, UUID globalToken, boolean liveLease, String state,
                           SupportNotificationPort.Failure failure, Instant next, String messageId);
    }
    <T> T transaction(Function<Session, T> work);
    final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public Unavailable() { super("delivery storage unavailable", null, false, false); }
    }
}
