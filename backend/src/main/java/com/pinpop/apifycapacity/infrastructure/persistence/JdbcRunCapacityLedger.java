package com.pinpop.apifycapacity.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import com.pinpop.apifycapacity.application.port.out.RunCapacityLedger;
import com.pinpop.apifycapacity.domain.CapacityConfiguration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain JDBC adapter; the bootstrap decorator supplies one short transaction per operation. */
public final class JdbcRunCapacityLedger implements RunCapacityLedger {
    private final JdbcClient jdbc;
    private final CapacityConfiguration configuration;
    public JdbcRunCapacityLedger(JdbcClient jdbc, CapacityConfiguration configuration) {
        this.jdbc = jdbc; this.configuration = configuration;
    }
    @Override public Mode inspect() { return mode(false); }
    private Mode mode(boolean lock) {
        // pg_get_* definitions depend on search_path. Canonicalize within this short transaction.
        jdbc.sql("set local search_path to pg_catalog").update();
        boolean history = jdbc.sql("select to_regclass('public.flyway_schema_history') is not null")
                .query(Boolean.class).single();
        if (!history) return Mode.CLOSED;
        boolean version = jdbc.sql("""
            select exists(select 1 from public.flyway_schema_history
            where version='23' and success and script='V23__add_apify_run_capacity.sql' and checksum=736544130)
                and (select count(*) from public.flyway_schema_history where version='23')=1
                and not exists(select 1 from public.flyway_schema_history where not success)
            """).query(Boolean.class).single();
        if (!version) {
            boolean predecessor = PredecessorHistory.valid(jdbc) && jdbc.sql("""
                select to_regclass('pinpop.apify_run_capacity') is null
                    and to_regclass('pinpop.apify_run_permits') is null
                    and to_regclass('pinpop.apify_run_start_demands') is null
                    and not exists(select 1 from pg_proc where pronamespace='pinpop'::regnamespace
                        and proname in ('guard_apify_capacity_configuration','prune_released_apify_run_permits'))
                """).query(Boolean.class).single();
            return !configuration.enabled() && predecessor ? Mode.LEGACY : Mode.CLOSED;
        }
        if (!CapacityCatalog.valid(jdbc)) return Mode.CLOSED;
        var rows = jdbc.sql("select account_scope, capacity, generation, activated_at, dispatch_enabled "
                + "from pinpop.apify_run_capacity where singleton" + (lock ? " for update" : ""))
                .query((rs, n) -> new Authority(rs.getString(1),rs.getInt(2),rs.getLong(3),
                        rs.getTimestamp(4) != null,rs.getBoolean(5))).list();
        if (rows.size() != 1) return Mode.CLOSED;
        Authority authority = rows.getFirst();
        if (!authority.activated()) return configuration.enabled() ? Mode.CLOSED : Mode.LEGACY;
        if (!configuration.accountScope().equals(authority.scope())
                || configuration.capacity() != authority.capacity()
                || configuration.generation() != authority.generation()) return Mode.CLOSED;
        return configuration.enabled() && authority.dispatchEnabled() ? Mode.SHARED : Mode.STOPPED;
    }
    @Override public boolean addDemand(UUID demand, UUID job, Instant latestStart) {
        if (mode(true) != Mode.SHARED || !pruneExpiredDemands()) return false;
        return jdbc.sql("""
            insert into pinpop.apify_run_start_demands(id, job_id, latest_start_at)
            select :id, :job, :deadline where clock_timestamp() < :deadline
            """).param("id",demand).param("job",job).param("deadline",Timestamp.from(latestStart)).update() == 1;
    }
    @Override public void removeDemand(UUID demand) {
        jdbc.sql("delete from pinpop.apify_run_start_demands where id=:id").param("id",demand).update();
    }
    /** Called only after mode(true) has taken the existing shared authority lock. */
    private boolean pruneExpiredDemands() {
        // Expired start opportunities authorize no dispatch. Use the existing deadline index
        // and at most 64 deletes; never prune a permit or a still-live Worker opportunity.
        jdbc.sql("""
            delete from pinpop.apify_run_start_demands where id in (
                select id from pinpop.apify_run_start_demands
                where latest_start_at<=clock_timestamp() order by latest_start_at limit 64)
            """).update();
        return !jdbc.sql("""
            select exists(select 1 from pinpop.apify_run_start_demands
                where latest_start_at<=clock_timestamp())
            """).query(Boolean.class).single();
    }
    @Override public Reservation reserve(UUID permit, UUID demand, UUID job, Instant latestStart) {
        if (mode(true) != Mode.SHARED) return Reservation.CLOSED;
        if (!pruneExpiredDemands()) return Reservation.WAIT;
        if (!jdbc.sql("select clock_timestamp() < :deadline").param("deadline",Timestamp.from(latestStart))
                .query(Boolean.class).single()) return Reservation.CLOSED;
        if (job != null && !jdbc.sql("""
            select exists(select 1 from pinpop.apify_run_start_demands
            where id=:id and job_id=:job and latest_start_at=:deadline and latest_start_at>clock_timestamp())
            """).param("id",demand).param("job",job).param("deadline",Timestamp.from(latestStart))
                .query(Boolean.class).single()) return Reservation.CLOSED;
        // The authority lock also serializes consume(). These durable states prove that the
        // dispatch CAS never committed; an expired executor cannot subsequently start them.
        jdbc.sql("""
            update pinpop.apify_run_permits set state='RELEASED', updated_at=clock_timestamp()
            where state in ('RESERVED','ARMED') and latest_start_at<=clock_timestamp()
            """).update();
        // This function takes the same authority lock and can delete only confirmed releases.
        if (!jdbc.sql("select pinpop.prune_released_apify_run_permits()").query(Boolean.class).single())
            return Reservation.WAIT;
        int occupied = jdbc.sql("select count(*) from pinpop.apify_run_permits where state<>'RELEASED'")
                .query(Integer.class).single();
        if (occupied >= configuration.capacity()) return Reservation.WAIT;
        boolean workerWaiting = jdbc.sql("""
            select exists(select 1 from pinpop.apify_run_start_demands where latest_start_at>clock_timestamp())
            """).query(Boolean.class).single();
        if (job == null && workerWaiting && occupied == configuration.capacity()-1) return Reservation.WAIT;
        jdbc.sql("""
            insert into pinpop.apify_run_permits(id, account_scope, generation, role, state, job_id, latest_start_at)
            values(:id,:scope,:generation,:role,:state,:job,:deadline)
            """).param("id",permit).param("scope",configuration.accountScope()).param("generation",configuration.generation())
                .param("role",job==null ? "API":"WORKER").param("state",job==null ? "ARMED":"RESERVED")
                .param("job",job).param("deadline",Timestamp.from(latestStart)).update();
        return Reservation.ACQUIRED;
    }
    @Override public boolean arm(UUID permit, UUID job, long fence, UUID lease) {
        if (mode(true) != Mode.SHARED) return false;
        return jdbc.sql("""
            update pinpop.apify_run_permits p set state='ARMED', processing_fence=:fence, lease_token=:lease,
                updated_at=clock_timestamp()
            where p.id=:id and p.role='WORKER' and p.state='RESERVED' and p.job_id=:job
                and p.account_scope=:scope and p.generation=:generation and p.latest_start_at>clock_timestamp()
                and exists(select 1 from pinpop.extraction_jobs j where j.id=:job and j.status='PROCESSING'
                    and j.processing_fence=:fence and j.lease_token=:lease and j.provider_dispatch_started_at is not null
                    and j.retention_revoked_at is null and j.lease_until>=clock_timestamp()+interval '120 seconds'
                    and j.processing_deadline_at>=clock_timestamp()+interval '120 seconds')
            """).param("id",permit).param("job",job).param("fence",fence).param("lease",lease)
                .param("scope",configuration.accountScope()).param("generation",configuration.generation()).update() == 1;
    }
    @Override public boolean consume(UUID permit, boolean worker) {
        if (mode(true) != Mode.SHARED) return false;
        return jdbc.sql("""
            update pinpop.apify_run_permits p set state='DISPATCHING', updated_at=clock_timestamp()
            where p.id=:id and p.role=:role and p.state='ARMED'
                and p.account_scope=:scope and p.generation=:generation and p.latest_start_at>clock_timestamp()
                and (p.role='API' or exists(select 1 from pinpop.extraction_jobs j
                    where j.id=p.job_id and j.status='PROCESSING' and j.processing_fence=p.processing_fence
                    and j.lease_token=p.lease_token and j.provider_dispatch_started_at is not null
                    and j.retention_revoked_at is null and j.lease_until>=clock_timestamp()+interval '120 seconds'
                    and j.processing_deadline_at>=clock_timestamp()+interval '120 seconds'))
            """).param("id",permit).param("role",worker?"WORKER":"API")
                .param("scope",configuration.accountScope()).param("generation",configuration.generation()).update()==1;
    }
    @Override public void cancelBeforeStart(UUID permit) {
        // No current-config check: mismatched/off replicas must still close proven non-starts.
        jdbc.sql("""
            update pinpop.apify_run_permits set state='RELEASED', updated_at=clock_timestamp()
            where id=:id and state in ('RESERVED','ARMED')
            """).param("id",permit).update();
    }
    @Override public void finish(UUID permit, boolean confirmed) {
        jdbc.sql("""
            update pinpop.apify_run_permits set state=:state, updated_at=clock_timestamp()
            where id=:id and state in ('DISPATCHING','UNKNOWN')
            """).param("id",permit).param("state",confirmed?"RELEASED":"UNKNOWN").update();
    }
    private record Authority(String scope, int capacity, long generation, boolean activated, boolean dispatchEnabled) { }
}
