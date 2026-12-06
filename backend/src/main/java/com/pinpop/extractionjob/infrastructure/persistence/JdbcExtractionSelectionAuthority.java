package com.pinpop.extractionjob.infrastructure.persistence;

import java.util.UUID;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.function.BooleanSupplier;
import com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A bounded current-rights read; never decrypts/reissues a result or invokes a provider. */
public final class JdbcExtractionSelectionAuthority implements CheckExtractionSelectionAuthorityUseCase {
    private final JdbcClient jdbc;
    private final BooleanSupplier retained;
    private final org.springframework.transaction.support.TransactionTemplate transactions;
    public JdbcExtractionSelectionAuthority(JdbcClient jdbc, BooleanSupplier retained, org.springframework.transaction.support.TransactionTemplate transactions) {
        this.jdbc = jdbc; this.retained = retained; this.transactions = transactions;
    }
    @Override public boolean permits(UUID ownerId, UUID jobId, long revision, byte[] digest,
            long expiresAt, long remainingMillis) {
        if (!retained.getAsBoolean() || remainingMillis <= 0) return false;
        try {
            return Boolean.TRUE.equals(transactions.execute(status -> {
                jdbc.sql("select set_config('statement_timeout', :timeout, true)").param("timeout", Long.toString(Math.min(remainingMillis,750))).query(String.class).single();
                return read(ownerId, jobId, revision, digest, expiresAt, Long.MAX_VALUE, false);
            }));
        } catch (RuntimeException unavailable) { throw new IllegalStateException("selection authority unavailable"); }
    }
    @Override public boolean lockForSave(UUID ownerId, UUID jobId, long revision, byte[] digest, long expiresAt, long proofExpiresAt) {
        if (!retained.getAsBoolean() || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) return false;
        jdbc.sql("select set_config('lock_timeout', '750', true)").query(String.class).single();
        return read(ownerId,jobId,revision,digest,expiresAt,proofExpiresAt,true);
    }
    @Override public boolean lockNaverForSave(UUID owner,UUID epoch,UUID job,long revision,byte[] digest,long expiresAt,long proofExpiresAt){
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())return false;
        jdbc.sql("select set_config('lock_timeout','750',true)").query(String.class).single();
        return jdbc.sql("""
            select 1 from pinpop.extraction_jobs j join pinpop.extraction_job_results r on r.job_id=j.id and r.owner_id=j.owner_id
            join pinpop.auth_users u on u.id=j.owner_id
            join pinpop.place_runtime_state e on e.singleton=true and e.epoch=j.data_epoch
            where j.id=:job and j.owner_id=:owner and j.data_epoch=:epoch and r.data_epoch=:epoch
            and j.result_profile='NAVER_V1' and r.result_profile='NAVER_V1' and u.status='ACTIVE'
            and j.status in ('READY','NO_CANDIDATE','FAILED') and j.retention_revoked_at is null and j.tombstoned_at is null
            and j.expires_at>clock_timestamp() and r.expires_at>clock_timestamp()
            and r.result_revision=:revision and r.result_digest=:digest and date_trunc('second',r.expires_at)=:expiry
            and extract(epoch from clock_timestamp())<:proofExpiry for share of j,r,u
            """).param("job",job).param("owner",owner).param("epoch",epoch).param("revision",revision).param("digest",digest)
            .param("expiry",OffsetDateTime.ofInstant(Instant.ofEpochSecond(expiresAt),ZoneOffset.UTC)).param("proofExpiry",proofExpiresAt).query(Integer.class).optional().isPresent();
    }
    private boolean read(UUID ownerId, UUID jobId, long revision, byte[] digest, long expiresAt, long proofExpiresAt, boolean lock) {
        return jdbc.sql("""
                select 1 from pinpop.extraction_jobs j
                  join pinpop.extraction_job_results r on r.job_id = j.id and r.owner_id = j.owner_id
                  join pinpop.auth_users u on u.id = j.owner_id
                  where j.id = :job and j.owner_id = :owner and (j.status = 'READY' OR (j.result_profile = 'QUALITY_V2' AND r.result_profile = 'QUALITY_V2'
                    AND (j.status = 'NO_CANDIDATE' OR (j.status = 'FAILED' AND j.failure_code = 'PLACE_PROVIDER_UNAVAILABLE'))))
                    and j.result_profile<>'NAVER_V1' and r.result_profile<>'NAVER_V1' and u.status = 'ACTIVE' and j.retention_revoked_at is null and j.tombstoned_at is null
                    and j.expires_at > transaction_timestamp() and r.expires_at > transaction_timestamp()
                    and r.result_revision = :revision and r.result_digest = :digest
                    and date_trunc('second', r.expires_at) = :expiry
                    and extract(epoch from clock_timestamp()) < :proof_expiry
                """ + (lock ? " for share of j, r, u" : "")).param("proof_expiry", proofExpiresAt).param("job", jobId).param("owner", ownerId).param("revision", revision)
                .param("digest", digest).param("expiry", OffsetDateTime.ofInstant(Instant.ofEpochSecond(expiresAt), ZoneOffset.UTC))
                .query(Integer.class).optional().isPresent();
    }
}
