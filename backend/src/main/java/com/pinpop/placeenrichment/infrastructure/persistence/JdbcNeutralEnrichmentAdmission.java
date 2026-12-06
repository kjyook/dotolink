package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentAdmissionPort;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Existing asynchronous admission ceilings, counted over every persisted neutral generation. */
public final class JdbcNeutralEnrichmentAdmission implements NeutralEnrichmentAdmissionPort {
    private final JdbcClient jdbc;
    public JdbcNeutralEnrichmentAdmission(JdbcClient jdbc) { this.jdbc=Objects.requireNonNull(jdbc); }
    @Override public boolean withinQuota(UUID owner,Instant now) {
        return decision(owner,now)==Decision.ALLOWED;
    }
    @Override public boolean globalCapacityAvailable(Instant now) {
        return decision(null, now) == Decision.ALLOWED;
    }
    @Override public Decision decision(UUID owner,Instant now) {
        return switch (detailedDecision(owner, now).limit()) {
            case ALLOWED -> Decision.ALLOWED;
            case USER_ACTIVE_LIMIT, USER_HOURLY_LIMIT, USER_DAILY_LIMIT -> Decision.USER_QUOTA;
            default -> Decision.CAPACITY;
        };
    }
    @Override public Admission detailedDecision(UUID owner,Instant now) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("admission requires caller transaction");
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.neutral-enrichment-admission.v1',0))").query((r,n)->true).single();
        // V31 binaries and databases remain usable before V34. Once present, both producers
        // share the same lock and pool; JOIN/cache-hit receipts never create another quota row.
        boolean shared=jdbc.sql("select to_regclass('pinpop.shared_place_enrichment_jobs') is not null").query(Boolean.class).single();
        String population=shared?"""
            (select owner_id,requested_at,terminal_at from pinpop.neutral_place_enrichment_jobs
             union all
             select r.owner_id,j.requested_at,j.terminal_at from pinpop.shared_place_enrichment_jobs j
             left join pinpop.private_shared_enrichment_receipts r on r.job_id=j.id and r.charged_leader) jobs
            """:"pinpop.neutral_place_enrichment_jobs";
        return jdbc.sql("""
            select count(*) filter(where owner_id=:owner and terminal_at is null)<10 as user_active,
              count(*) filter(where owner_id=:owner and requested_at>=:hour and requested_at<:hour_end)<50 as user_hour,
              count(*) filter(where owner_id=:owner and requested_at>=:day and requested_at<:day_end)<100 as user_day,
              count(*) filter(where terminal_at is null)<100 as global_active,
              count(*) filter(where requested_at>=:day and requested_at<:day_end)<500 as global_day
            from %s
            """.formatted(population)).param("owner",owner,java.sql.Types.OTHER).param("hour",at(now.truncatedTo(ChronoUnit.HOURS)))
            .param("hour_end",at(now.truncatedTo(ChronoUnit.HOURS).plus(1,ChronoUnit.HOURS)))
            .param("day",at(now.truncatedTo(ChronoUnit.DAYS))).param("day_end",at(now.truncatedTo(ChronoUnit.DAYS).plus(1,ChronoUnit.DAYS)))
            .query((row,n)-> {
                if (!row.getBoolean("global_active")) return new Admission(Limit.GLOBAL_ACTIVE_LIMIT, now.plusSeconds(15));
                if (!row.getBoolean("global_day")) return new Admission(Limit.GLOBAL_DAILY_LIMIT, now.truncatedTo(ChronoUnit.DAYS).plus(1, ChronoUnit.DAYS));
                if (!row.getBoolean("user_active")) return new Admission(Limit.USER_ACTIVE_LIMIT, now.plusSeconds(15));
                if (!row.getBoolean("user_hour")) return new Admission(Limit.USER_HOURLY_LIMIT, now.truncatedTo(ChronoUnit.HOURS).plus(1, ChronoUnit.HOURS));
                if (!row.getBoolean("user_day")) return new Admission(Limit.USER_DAILY_LIMIT, now.truncatedTo(ChronoUnit.DAYS).plus(1, ChronoUnit.DAYS));
                return new Admission(Limit.ALLOWED, null);
            }).single();
    }
    private static OffsetDateTime at(Instant value) { return value.atOffset(ZoneOffset.UTC); }
}
