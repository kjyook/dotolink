package com.pinpop.support.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistence values are independent of the HTTP/incoming model. One caller-owned transaction. */
public interface SupportStore {
    final class PersistenceFailure extends RuntimeException {
        private static final long serialVersionUID=1L;
        public PersistenceFailure() { super("storage unavailable",null,false,false); }
    }
    record Diagnostics(String platform, String appVersion, String buildVersion, Integer osMajor, String screen) {}
    record Ticket(UUID id, String number, UUID owner, String category, String title, String body, Diagnostics diagnostics,
        Instant receivedAt, Instant expiresAt, Instant reviewedAt, UUID reviewedBy, String replyBody, Instant repliedAt,
        UUID replyActor, String deliveryState, int attempts, int manualAttempts, String lastFailure, Instant nextAttemptAt,
        Instant sentAt) {}
    record Receipt(UUID actor, String action, UUID target, String key, byte[] fingerprint, Instant issuedAt,
        Instant expiresAt, UUID ticketId, int status, Instant timestamp, UUID eventId, Integer attemptNumber) {}
    record Selection(int size, Instant anchorAt, UUID anchorId, String category, String reviewState, String replyState, String number) {}
    record Outbox(UUID id, String state, int attempts, int manualAttempts, Instant lastAttemptAt, Instant cooldownUntil, int requestedRetries) {}
    record Swept(int tickets, int receipts, int announcementAudits, int capabilityAudits, Instant completedAt) {}
    Instant now();
    Optional<UUID> owner(UUID ticketId);
    Optional<Ticket> ticket(UUID ticketId, UUID owner, boolean lock);
    List<Ticket> tickets(UUID owner, Selection selection);
    Optional<Receipt> receipt(UUID actor, String action, UUID target, String key);
    void receipt(Receipt receipt);
    boolean maintenanceReady(Instant now);
    long acceptedSince(UUID owner, Instant since);
    boolean insertTicket(UUID id, String number, UUID owner, String category, String title, String body, Diagnostics diagnostics, Instant now);
    void insertOutbox(UUID eventId, UUID ticketId, Instant now);
    void insertReply(UUID ticketId, UUID actor, String body, Instant now);
    void acknowledge(UUID ticketId, UUID actor, Instant now);
    void audit(UUID ticketId, UUID actor, String action, Instant now);
    Outbox lockOutbox(UUID ticketId);
    void enqueueRetry(UUID ticketId, Instant now);
    Swept sweep();
}
