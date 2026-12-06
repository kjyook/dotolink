package com.pinpop.announcements.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public interface AnnouncementUseCases {
    enum Category { GENERAL, UPDATE, MAINTENANCE, INCIDENT }
    enum Status { DRAFT, PUBLISHED, WITHDRAWN }
    enum Code { INVALID_REQUEST, INVALID_CURSOR, INVALID_IDEMPOTENCY_KEY, OPERATOR_FORBIDDEN, NOT_FOUND,
        IDEMPOTENCY_CONFLICT, REVISION_CONFLICT, IDEMPOTENCY_EXPIRED, PAYLOAD_TOO_LARGE, UNSUPPORTED_MEDIA_TYPE,
        FEATURE_UNAVAILABLE, WRITE_DISABLED, TEMPORARILY_UNAVAILABLE }
    enum Field {
        CATEGORY("category"), TITLE("title"), BODY("body"), CURSOR("cursor"), PAGE_SIZE("pageSize"),
        EXPECTED_REVISION("expectedRevision"), IDEMPOTENCY_KEY("idempotencyKey");
        private final String wire; Field(String wire) { this.wire=wire; } public String wire() { return wire; }
    }
    final class Failure extends RuntimeException {
        private static final long serialVersionUID=1L;
        private final Code code; private final Field field;
        public Failure(Code code) { this(code,null); }
        public Failure(Code code,Field field) { super(code.name(),null,false,false);this.code=code;this.field=field; }
        public Code code() { return code; } public Field field() { return field; }
    }
    record Actor(UUID userId) { public Actor { Objects.requireNonNull(userId); } }
    record Key(String value) {
        public Key { AnnouncementValues.validateKey(value); }
        public Instant issuedAt() { return Instant.ofEpochMilli(Long.parseLong(value.substring(11,24))); }
    }
    record Write(Category category,String title,String body,boolean pinned,Status status) {
        public Write {
            if(category==null) throw new Failure(Code.INVALID_REQUEST,Field.CATEGORY);
            if(status==null) throw new Failure(Code.INVALID_REQUEST);
            title=AnnouncementValues.text(title,Field.TITLE,80); body=AnnouncementValues.text(body,Field.BODY,10000);
        }
    }
    record Update(Write write,long expectedRevision) {
        public Update { Objects.requireNonNull(write); if(expectedRevision<1||expectedRevision>9007199254740991L) throw new Failure(Code.INVALID_REQUEST,Field.EXPECTED_REVISION); }
    }
    record Anchor(Boolean pinned,Instant at,UUID id) { public Anchor { Objects.requireNonNull(at);Objects.requireNonNull(id); } }
    record Query(int pageSize,Anchor anchor,Status status) {
        public Query { if(pageSize<1||pageSize>50) throw new Failure(Code.INVALID_REQUEST,Field.PAGE_SIZE); }
    }
    record Page<T>(List<T> items,boolean hasMore) { public Page { items=List.copyOf(items); } }
    record Summary(UUID id,Category category,String title,boolean pinned,Instant publishedAt,Instant updatedAt) {}
    record Detail(Summary summary,String body) {}
    record OperatorAnnouncement(UUID id,Category category,String title,String body,boolean pinned,Status status,long revision,Instant publishedAt,Instant createdAt,Instant updatedAt) {}
    record Mutation(UUID id,long revision) {}
    Page<Summary> published(Query query);
    Detail published(UUID id);
    Page<OperatorAnnouncement> operatorList(Actor actor,Query query);
    Mutation create(Actor actor,Write request,Key key);
    Mutation update(Actor actor,UUID id,Update request,Key key);
}
