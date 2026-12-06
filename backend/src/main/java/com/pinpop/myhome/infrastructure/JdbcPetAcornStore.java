package com.pinpop.myhome.infrastructure;

import com.pinpop.myhome.application.port.out.PetAcornStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain V59 adapter on the existing auth pool; transactions, owner lock and timeouts stay in bootstrap/service. */
public final class JdbcPetAcornStore implements PetAcornStore {
    /** Placeholder for "exclude nothing": never a UUIDv4, so never a stored request id. */
    private static final UUID NOBODY = new UUID(0, 0);
    private final JdbcClient jdbc;
    private final Supplier<Instant> fixedClock;

    public JdbcPetAcornStore(JdbcClient jdbc) { this(jdbc, null); }

    /**
     * {@code fixedClock} replaces {@code clock_timestamp()} with a caller-chosen instant (tests of KST boundaries and
     * expiry); the KST day is still derived by PostgreSQL {@code AT TIME ZONE 'Asia/Seoul'}.
     */
    public JdbcPetAcornStore(JdbcClient jdbc, Supplier<Instant> fixedClock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.fixedClock = fixedClock;
    }

    @Override public Clock clock() {
        var statement = fixedClock == null
            ? jdbc.sql("SELECT n, (n AT TIME ZONE 'Asia/Seoul')::date FROM (SELECT clock_timestamp() AS n) t")
            : jdbc.sql("SELECT n, (n AT TIME ZONE 'Asia/Seoul')::date FROM (SELECT CAST(:n AS timestamptz) AS n) t")
                .param("n", Timestamp.from(fixedClock.get()));
        return statement.query((rs, row) -> new Clock(rs.getTimestamp(1).toInstant(), rs.getObject(2, LocalDate.class))).single();
    }

    @Override public OptionalLong walletBalance(UUID owner) {
        return jdbc.sql("SELECT balance FROM pinpop.myhome_wallet WHERE owner_id = :owner").param("owner", owner).query(Long.class)
            .optional().map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }

    @Override public Optional<Question> question(UUID owner, UUID requestId) {
        return jdbc.sql("""
            SELECT request_id, kst_date, body_digest, status, dispatched, created_at, terminal_body FROM pinpop.pet_question
            WHERE owner_id = :owner AND request_id = :request FOR UPDATE
            """).param("owner", owner).param("request", requestId).query(JdbcPetAcornStore::question).optional();
    }

    @Override public List<Question> stale(UUID owner, Instant staleAt) {
        return jdbc.sql("""
            SELECT request_id, kst_date, body_digest, status, dispatched, created_at, terminal_body FROM pinpop.pet_question
            WHERE owner_id = :owner AND status = 'RESERVED' AND created_at <= :staleAt ORDER BY created_at, request_id FOR UPDATE
            """).param("owner", owner).param("staleAt", Timestamp.from(staleAt)).query(JdbcPetAcornStore::question).list();
    }

    @Override public int prune(UUID owner, LocalDate before, int limit) {
        return jdbc.sql("""
            DELETE FROM pinpop.pet_question WHERE owner_id = :owner AND request_id IN (
              SELECT request_id FROM pinpop.pet_question
              WHERE owner_id = :owner AND status IN ('ANSWERED', 'REFUNDED') AND kst_date < :before
              ORDER BY kst_date, request_id LIMIT :limit)
              AND status IN ('ANSWERED', 'REFUNDED') AND kst_date < :before
            """).param("owner", owner).param("before", before).param("limit", limit).update();
    }

    @Override public boolean chargeRecorded(UUID owner, UUID requestId) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM pinpop.pet_ledger WHERE owner_id = :owner AND business_key = :key)")
            .param("owner", owner).param("key", "pet:" + requestId + ":charge").query(Boolean.class).single();
    }

    @Override public boolean reservedAfter(UUID owner, Instant staleAt) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM pinpop.pet_question WHERE owner_id = :owner AND status = 'RESERVED' AND created_at > :staleAt)")
            .param("owner", owner).param("staleAt", Timestamp.from(staleAt)).query(Boolean.class).single();
    }

    @Override public int used(UUID owner, LocalDate kstDate, Instant staleAt, UUID excluding) {
        return jdbc.sql("""
            SELECT count(*) FROM pinpop.pet_question
            WHERE owner_id = :owner AND kst_date = :day AND request_id <> :excluding
              AND (dispatched OR (status = 'RESERVED' AND created_at > :staleAt))
            """).param("owner", owner).param("day", kstDate).param("excluding", excluding == null ? NOBODY : excluding)
            .param("staleAt", Timestamp.from(staleAt)).query(Integer.class).single();
    }

    @Override public void charge(UUID owner, UUID requestId, LocalDate kstDate, byte[] bodyDigest, Instant now, long nextBalance) {
        wallet(owner, nextBalance);
        jdbc.sql("INSERT INTO pinpop.pet_ledger(owner_id, business_key, reason, delta) VALUES (:owner, :key, 'PET_QUESTION', -10)")
            .param("owner", owner).param("key", "pet:" + requestId + ":charge").update();
        jdbc.sql("""
            INSERT INTO pinpop.pet_question(owner_id, request_id, kst_date, body_digest, created_at)
            VALUES (:owner, :request, :day, :digest, :now)
            """).param("owner", owner).param("request", requestId).param("day", kstDate).param("digest", bodyDigest)
            .param("now", Timestamp.from(now)).update();
    }

    @Override public void refund(UUID owner, UUID requestId, long nextBalance) {
        wallet(owner, nextBalance);
        jdbc.sql("INSERT INTO pinpop.pet_ledger(owner_id, business_key, reason, delta) VALUES (:owner, :key, 'PET_REFUND', 10)")
            .param("owner", owner).param("key", "pet:" + requestId + ":refund").update();
    }

    @Override public boolean settle(UUID owner, UUID requestId, Settlement settlement) {
        return jdbc.sql("""
            UPDATE pinpop.pet_question SET status = :status, outcome = :outcome, refund_reason = :reason, terminal_body = :body,
              settled_at = :settledAt
            WHERE owner_id = :owner AND request_id = :request AND status = 'RESERVED'
            """).param("status", settlement.status().name()).param("outcome", settlement.outcome())
            .param("reason", settlement.refundReason(), java.sql.Types.VARCHAR).param("body", settlement.terminalBody())
            .param("settledAt", Timestamp.from(settlement.settledAt())).param("owner", owner).param("request", requestId)
            .update() == 1;
    }

    @Override public boolean markDispatched(UUID owner, UUID requestId, Instant staleAt) {
        return jdbc.sql("""
            UPDATE pinpop.pet_question SET dispatched = true
            WHERE owner_id = :owner AND request_id = :request AND status = 'RESERVED' AND NOT dispatched AND created_at > :staleAt
            """).param("owner", owner).param("request", requestId).param("staleAt", Timestamp.from(staleAt)).update() == 1;
    }

    private void wallet(UUID owner, long nextBalance) {
        if (jdbc.sql("UPDATE pinpop.myhome_wallet SET balance = :balance, updated_at = clock_timestamp() WHERE owner_id = :owner")
                .param("balance", nextBalance).param("owner", owner).update() != 1)
            throw new IllegalStateException("wallet missing");
    }

    private static Question question(ResultSet rs, int row) throws SQLException {
        return new Question(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getBytes(3),
            Status.valueOf(rs.getString(4)), rs.getBoolean(5), rs.getTimestamp(6).toInstant(), rs.getBytes(7));
    }
}
