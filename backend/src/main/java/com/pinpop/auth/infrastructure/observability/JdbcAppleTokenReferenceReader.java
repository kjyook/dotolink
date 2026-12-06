package com.pinpop.auth.infrastructure.observability;

import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Includes expired and terminal holders until their actual token material has been erased. */
public final class JdbcAppleTokenReferenceReader {
    private final JdbcClient jdbc;
    private final String active;
    private final Set<String> readable;
    public JdbcAppleTokenReferenceReader(JdbcClient jdbc, String active, Set<String> readable) {
        this.jdbc = java.util.Objects.requireNonNull(jdbc);
        this.active = active;
        this.readable = Set.copyOf(readable);
    }
    public References read() {
        var rows = this.jdbc.sql("""
                select kid, count(*) as references from (
                    select apple_refresh_key_id as kid from pinpop.auth_oauth_identities
                    union all select apple_refresh_key_id from pinpop.auth_signup_continuations
                    union all select apple_refresh_key_id from pinpop.auth_withdrawal_tombstones
                ) holders where kid is not null group by kid
                """).query((row, n) -> new KeyCount(row.getString("kid"), row.getLong("references"))).list();
        long total = 0, stale = 0, unreadable = 0;
        for (KeyCount row : rows) {
            total += row.count();
            if (!row.id().equals(this.active)) stale += row.count();
            if (!this.readable.contains(row.id())) unreadable += row.count();
        }
        return new References(total, stale, unreadable);
    }
    private record KeyCount(String id, long count) { }
    public record References(long total, long stale, long unreadable) { }
}
