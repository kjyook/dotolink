package com.pinpop.placeresolution.infrastructure.bookmarkimport;

import com.pinpop.placeresolution.application.port.in.NaverBookmarkRightsUseCase;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkDirectSaveAdmission;
import com.pinpop.placeidentity.application.port.in.NaverBookmarkRightsProfile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Uses the same revision lock as the V52 operator transition and purge functions. */
public final class JdbcNaverBookmarkRights implements NaverBookmarkRightsUseCase, BookmarkDirectSaveAdmission {
    private static final String READINESS = readinessSql();
    private final Supplier<JdbcClient> clients;
    private final String revision;

    public JdbcNaverBookmarkRights(Supplier<JdbcClient> clients, String revision) {
        this.clients = clients;
        this.revision = revision;
    }

    @Override public boolean ready() {
        var jdbc = clients.get();
        if (jdbc == null || !NaverBookmarkRightsProfile.validRevision(revision)) return false;
        try { return jdbc.sql(READINESS).query(Boolean.class).single(); }
        catch (DataAccessException unavailable) { return false; }
    }

    @Override public boolean active(String revision, long deadlineNanos) {
        return deadlineNanos - System.nanoTime() > 0 && state(revision) == State.ACTIVE
                && deadlineNanos - System.nanoTime() > 0;
    }

    @Override public State state(String revision) {
        return current(revision) && ready() ? read(revision) : State.DENIED;
    }

    @Override public State lockForSave(String revision) {
        if (!current(revision)) return State.DENIED;
        lockCurrentRevision();
        return read(revision);
    }

    @Override public void lockCurrentRevision() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Bookmark rights lock requires a transaction");
        }
        if (!current(revision)) return;
        clients.get().sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.naver-bookmark-rights.v1:' || :revision, 0))")
                .param("revision", revision).query((row, index) -> 1).single();
    }

    @Override public java.util.Optional<java.util.UUID> localApproval(String value) {
        if (!current(value) || !ready()) return java.util.Optional.empty();
        try {
            return clients.get().sql("""
                    select a.authorization_id from pinpop.naver_bookmark_rights r
                    join pinpop.bookmark_local_verification_rights a on a.revision=r.revision
                    where r.revision=:revision and r.state='ACTIVE' and a.rights_updated_at=r.updated_at
                    """).param("revision", value).query(java.util.UUID.class).optional();
        } catch (DataAccessException unavailable) {
            return java.util.Optional.empty();
        }
    }

    private boolean current(String value) {
        return NaverBookmarkRightsProfile.validRevision(revision) && revision.equals(value);
    }

    private static String readinessSql() {
        try (var resource = JdbcNaverBookmarkRights.class.getResourceAsStream("/saved-place-card/bookmark-direct-v52/readiness.sql")) {
            if (resource == null) throw new IllegalStateException("missing Bookmark readiness contract");
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unavailable) {
            throw new IllegalStateException("cannot load Bookmark readiness contract", unavailable);
        }
    }

    private State read(String revision) {
        String state = clients.get().sql("select state from pinpop.naver_bookmark_rights where revision = :revision")
                .param("revision", revision).query(String.class).optional().orElse("");
        return switch (state) {
            case "ACTIVE" -> State.ACTIVE;
            case "READ_ONLY" -> State.READ_ONLY;
            default -> State.DENIED;
        };
    }
}
