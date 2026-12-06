package com.pinpop.extractionjob.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Optional V44 writer gate. Absence must not prevent a Job/inbox from becoming terminal. */
public final class ExtractionFailurePushReadiness {
    public static final String CHECK_SHA256 = "490796c8f31bc15f07aa36addfc9944d2e1f6f72f2861c7ced34a94ea05c0284";
    private ExtractionFailurePushReadiness() { }
    public static boolean ready(JdbcClient jdbc) {
        if (!Boolean.TRUE.equals(jdbc.sql("select to_regclass('public.flyway_schema_history') is not null").query(Boolean.class).single())) return false;
        return Boolean.TRUE.equals(jdbc.sql("""
            select exists (select 1 from public.flyway_schema_history where version='44' and success)
            and exists (select 1 from pg_constraint where conrelid=to_regclass('pinpop.extraction_job_push_deliveries')
                and conname='extraction_job_push_deliveries_event_check' and contype='c' and convalidated
                and encode(sha256(convert_to(pg_get_constraintdef(oid,true),'UTF8')),'hex')=case when exists(select 1 from public.flyway_schema_history where version='49' and success) then :successor else :hash end)
            """).param("hash",CHECK_SHA256).param("successor",ExtractionCompletionReadiness.PUSH_CHECK_SHA256).query(Boolean.class).single());
    }
    static boolean currentEpoch(JdbcClient jdbc, java.util.UUID job) {
        return Boolean.TRUE.equals(jdbc.sql("""
            select exists (select 1 from pinpop.extraction_jobs j where j.id=:job
                and (j.result_profile<>'NAVER_V1' or j.data_epoch=(select epoch from pinpop.place_runtime_state)))
            """).param("job",job).query(Boolean.class).single());
    }
}
