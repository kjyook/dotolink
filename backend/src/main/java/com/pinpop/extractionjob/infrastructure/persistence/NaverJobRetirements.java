package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Owner-bound durable retirement lookup remains usable after a reset deletes the job row. */
final class NaverJobRetirements {
    private NaverJobRetirements() { }
    static boolean contains(JdbcClient jdbc, UUID owner, UUID epoch, UUID job, boolean includeTikTok) {
        return contains(jdbc, owner, epoch, job, SocialSourceContract.tiktok(includeTikTok));
    }

    static boolean contains(JdbcClient jdbc, UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        return jdbc.sql("""
            select exists(select 1 from pinpop.place_cutover_retirements
                where entity_kind='EXTRACTION_JOB' and entity_id=:job and owner_id=:owner)
            or exists(select 1 from pinpop.extraction_jobs where id=:job and owner_id=:owner
                and result_profile='NAVER_V1' and data_epoch<>:epoch
                and coalesce(to_jsonb(extraction_jobs)->>'source_platform','INSTAGRAM') in (:source_platforms))
            """).param("job",job).param("owner",owner).param("epoch",epoch).param("source_platforms", contract.jobPlatforms()).query(Boolean.class).single();
    }
}
