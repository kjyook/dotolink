package com.pinpop.myhome.infrastructure;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * RICH earnings upsert in the credit's own transaction. Only owners with a profile count, only credits
 * inserted at or after {@code max(policy_started_at, profile.created_at)}, bucketed by the insert's KST week.
 */
public final class JdbcPlaygroundEarnings {
    private JdbcPlaygroundEarnings() {}

    /** {@code insertedAt} is the credit's ledger insertion DB time; eligibility and the week bucket both use it. */
    public static void record(JdbcClient jdbc, UUID owner, long amount, java.time.Instant insertedAt) {
        if (amount <= 0) return;
        jdbc.sql("""
            INSERT INTO pinpop.playground_earning(owner_id,period_key,earned,updated_at)
            SELECT p.owner_id, k.period_key, :amount, CAST(:at AS timestamptz)
            FROM pinpop.playground_profile p
            JOIN pinpop.playground_release r ON r.singleton
            CROSS JOIN (VALUES ('TOTAL'), (to_char(date_trunc('week', CAST(:at AS timestamptz) AT TIME ZONE 'Asia/Seoul'), 'YYYY-MM-DD'))) AS k(period_key)
            WHERE p.owner_id=:owner AND CAST(:at AS timestamptz) >= GREATEST(r.policy_started_at, p.created_at)
            ON CONFLICT (owner_id,period_key) DO UPDATE SET earned=pinpop.playground_earning.earned+EXCLUDED.earned, updated_at=EXCLUDED.updated_at
            """).param("owner", owner).param("amount", amount).param("at", java.sql.Timestamp.from(insertedAt)).update();
    }
}
