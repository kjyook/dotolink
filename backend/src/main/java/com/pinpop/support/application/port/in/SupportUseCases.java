package com.pinpop.support.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public interface SupportUseCases {
    enum Category { BUG, USABILITY, SUGGESTION, OTHER }
    enum Platform { WEB, IOS, ANDROID }
    enum Screen { MY_PAGE, MAP, ARCHIVE, PLACE_DETAIL, EXTRACTION, OTHER }
    enum ReplyState { WAITING_FOR_REPLY, REPLIED }
    enum ReviewState { UNREVIEWED, REVIEWED }
    enum DeliveryState { PENDING, IN_FLIGHT, SENT, FAILED }
    enum DeliveryFailure { NETWORK, TIMEOUT, RATE_LIMITED, PROVIDER_5XX, PROVIDER_REJECTED, INVALID_RESPONSE, LEASE_EXPIRED, RETRY_EXHAUSTED }
    enum Action { CREATE_TICKET, PUBLISH_REPLY, ACKNOWLEDGE_TICKET, RETRY_NOTIFICATION }
    enum Code { INVALID_REQUEST, INVALID_CURSOR, INVALID_IDEMPOTENCY_KEY, OPERATOR_FORBIDDEN, NOT_FOUND,
        IDEMPOTENCY_CONFLICT, REVISION_CONFLICT, REPLY_ALREADY_EXISTS, NOTIFICATION_RETRY_NOT_ALLOWED,
        IDEMPOTENCY_EXPIRED, PAYLOAD_TOO_LARGE, UNSUPPORTED_MEDIA_TYPE, RATE_LIMITED,
        FEATURE_UNAVAILABLE, WRITE_DISABLED, TEMPORARILY_UNAVAILABLE }
    enum Field {
        CATEGORY("category"), TITLE("title"), BODY("body"), DIAGNOSTICS("diagnostics"), CURSOR("cursor"),
        PAGE_SIZE("pageSize"), EXPECTED_REVISION("expectedRevision"), IDEMPOTENCY_KEY("idempotencyKey");
        private final String wire;
        Field(String wire) { this.wire = wire; }
        public String wire() { return wire; }
    }
    final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final Code code;
        private final Field field;
        private final Long retryAfterSeconds;
        public Failure(Code code) { this(code, null, null); }
        public Failure(Code code, Field field) { this(code, field, null); }
        public Failure(Code code, Field field, Long retryAfterSeconds) {
            super(code.name(), null, false, false); this.code = code; this.field = field; this.retryAfterSeconds = retryAfterSeconds;
        }
        public Code code() { return code; }
        public Field field() { return field; }
        public Long retryAfterSeconds() { return retryAfterSeconds; }
    }
    record Actor(UUID userId) { public Actor { Objects.requireNonNull(userId); } }
    record Key(String value) {
        public Key { SupportValues.validateKey(value); }
        public Instant issuedAt() { return Instant.ofEpochMilli(Long.parseLong(value.substring(11, 24))); }
    }
    record Diagnostics(Platform platform, String appVersion, String buildVersion, Integer osMajor, Screen screen) {
        public Diagnostics {
            if (platform == null || screen == null || !SupportValues.version(appVersion) || !SupportValues.version(buildVersion)
                    || osMajor != null && (osMajor < 1 || osMajor > 99)) throw new Failure(Code.INVALID_REQUEST, Field.DIAGNOSTICS);
        }
    }
    record Create(Category category, String title, String body, Diagnostics diagnostics) {
        public Create {
            if (category == null) throw new Failure(Code.INVALID_REQUEST, Field.CATEGORY);
            title = SupportValues.text(title, Field.TITLE, 80); body = SupportValues.text(body, Field.BODY, 5000);
        }
    }
    record ReplyWrite(String body) { public ReplyWrite { body = SupportValues.text(body, Field.BODY, 5000); } }
    record Anchor(Instant receivedAt, UUID id) { public Anchor { Objects.requireNonNull(receivedAt); Objects.requireNonNull(id); } }
    record Query(int pageSize, Anchor anchor, Category category, ReviewState reviewState, ReplyState replyState, String ticketNumber) {
        public Query {
            if (pageSize < 1 || pageSize > 50) throw new Failure(Code.INVALID_REQUEST, Field.PAGE_SIZE);
            if (ticketNumber != null && (!ticketNumber.matches("SUP-[A-Z2-7]{12}") || anchor != null)) throw new Failure(Code.INVALID_REQUEST);
        }
    }
    record Page<T>(List<T> items, boolean hasMore) { public Page { items = List.copyOf(items); } }
    record TicketReceipt(UUID ticketId, String ticketNumber, Instant receivedAt, Instant expiresAt) {}
    record TicketSummary(UUID ticketId, String ticketNumber, Instant receivedAt, Instant expiresAt, Category category, String title, ReplyState replyState) {}
    record Reply(String body, Instant publishedAt) {}
    record TicketDetail(TicketSummary summary, String body, Diagnostics diagnostics, Reply reply) {}
    record Review(ReviewState state, Instant reviewedAt, UUID reviewedBy) {}
    record Delivery(DeliveryState state, int attempts, int manualAttempts, DeliveryFailure lastFailure, Instant nextAttemptAt, Instant sentAt) {}
    record OperatorTicketSummary(TicketSummary summary, ReviewState reviewState, DeliveryState deliveryState) {}
    record OperatorTicketDetail(TicketDetail ticket, Review review, Delivery delivery, UUID replyActorId) {}
    record Acknowledgement(UUID ticketId, Instant reviewedAt) {}
    record NotificationRetry(UUID ticketId, UUID eventId, int attemptNumber, Instant requestedAt) {}

    TicketReceipt create(Actor actor, Create request, Key key);
    Page<TicketSummary> ownerTickets(Actor actor, Query query);
    TicketDetail ownerTicket(Actor actor, UUID ticketId);
    List<String> operatorCapabilities(Actor actor);
    Page<OperatorTicketSummary> operatorTickets(Actor actor, Query query);
    OperatorTicketDetail operatorTicket(Actor actor, UUID ticketId);
    Reply publishReply(Actor actor, UUID ticketId, ReplyWrite request, Key key);
    Acknowledgement acknowledge(Actor actor, UUID ticketId, Key key);
    NotificationRetry retryNotification(Actor actor, UUID ticketId, Key key);
}
