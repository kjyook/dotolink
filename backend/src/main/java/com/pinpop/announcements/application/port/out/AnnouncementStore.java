package com.pinpop.announcements.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AnnouncementStore {
    final class PersistenceFailure extends RuntimeException {
        private static final long serialVersionUID=1L;
        public PersistenceFailure() { super("storage unavailable",null,false,false); }
    }
    record Row(UUID id,String category,String title,String body,boolean pinned,String status,long revision,Instant publishedAt,Instant createdAt,Instant updatedAt) {}
    record Selection(int size,Boolean pinned,Instant anchorAt,UUID anchorId,String status) {}
    record Receipt(UUID actor,String action,UUID target,String key,byte[] fingerprint,Instant issuedAt,Instant expiresAt,UUID announcement,long revision) {}
    Instant now();
    Optional<Row> find(UUID id,boolean publishedOnly,boolean lock);
    List<Row> list(boolean publishedOnly,Selection selection);
    void insert(Row row,UUID actor);
    void update(Row row,UUID actor);
    Optional<Receipt> receipt(UUID actor,String action,UUID target,String key);
    void receipt(Receipt receipt);
    void audit(UUID id,UUID actor,String action,long revision,Instant now);
}
