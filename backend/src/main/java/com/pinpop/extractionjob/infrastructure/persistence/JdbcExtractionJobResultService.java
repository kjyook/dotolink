package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore.StoredEnvelope;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.dao.DataAccessException;
import tools.jackson.databind.ObjectMapper;

/** Read-only READY projection. It never invokes a provider and never extends result TTL. */
public final class JdbcExtractionJobResultService implements ExtractionJobResultStore {

	private final JdbcClient jdbc;
	private final ExtractionDataCipher cipher;
	private final ObjectMapper mapper;
	private final boolean retentionAuthorized;

	public JdbcExtractionJobResultService(JdbcClient jdbc, ExtractionDataCipher cipher,
			ObjectMapper mapper, boolean retentionAuthorized) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.cipher = Objects.requireNonNull(cipher, "cipher");
		this.mapper = Objects.requireNonNull(mapper, "mapper");
		this.retentionAuthorized = retentionAuthorized;
	}

    private com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverAuthority=com.pinpop.extractionjob.application.port.out.NaverResultAuthority.unavailable();
    public JdbcExtractionJobResultService withNaverAuthority(com.pinpop.extractionjob.application.port.out.NaverResultAuthority value){naverAuthority=Objects.requireNonNull(value);return this;}
    @Override public Load loadV3(UUID owner,UUID job,UUID epoch) {
        return loadV3(owner, job, epoch, false);
    }

    @Override public Load loadV3(UUID owner, UUID job, UUID epoch, boolean includeTikTok) {
        return loadV3(owner, job, epoch, SocialSourceContract.tiktok(includeTikTok));
    }

    @Override public Load loadV3(UUID owner, UUID job, UUID epoch, SocialSourceContract contract) {
        if(owner==null||job==null||epoch==null)return new Rejected(Reason.NOT_FOUND);
        if(!epoch.equals(naverAuthority.currentEpoch(owner,false)))return new Rejected(Reason.RESULT_EXPIRED);
        try {
            if(NaverJobRetirements.contains(jdbc,owner,epoch,job,contract))return new Rejected(Reason.RESULT_EXPIRED);
            NaverStoredResultRights.require(jdbc,naverAuthority,owner,epoch,job,contract);
            var selected=jdbc.sql("""
                select j.status,j.failure_code,j.expires_at,j.retention_revoked_at,r.result_revision,r.result_digest,r.expires_at as result_expires_at,
                    r.source_context_snapshot_id,r.source_context_digest,r.result_key_id,r.result_nonce,r.result_ciphertext,r.original_observed_at,
                    s.extraction_output_sha256,rights.bindings::text as rights_bindings,
                    coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') as source_platform
                from pinpop.extraction_jobs j join pinpop.auth_users u on u.id=j.owner_id and u.status='ACTIVE'
                left join pinpop.extraction_job_results r on r.job_id=j.id and r.owner_id=j.owner_id and r.result_profile='NAVER_V1' and r.data_epoch=j.data_epoch
                left join pinpop.source_context_snapshots s on s.id=r.source_context_snapshot_id
                left join pinpop.place_observation_rights rights on rights.id=r.neutral_rights_id and rights.owner_id=r.owner_id and rights.data_epoch=r.data_epoch
                where j.id=:job and j.owner_id=:owner and j.result_profile='NAVER_V1' and j.data_epoch=:epoch
                    and coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') in (:source_platforms)
                    and j.tombstone_expires_at>clock_timestamp()
                """).param("job",job).param("owner",owner).param("epoch",epoch).param("source_platforms", contract.jobPlatforms()).query((row,n)->new NaverRow(row.getString("status"),row.getString("failure_code"),instant(row,"expires_at"),instant(row,"result_expires_at"),instant(row,"retention_revoked_at"),row.getLong("result_revision"),row.getBytes("result_digest"),row.getObject("source_context_snapshot_id",UUID.class),row.getBytes("source_context_digest"),row.getString("result_key_id")==null?null:new ExtractionDataCipher.Envelope(row.getString("result_key_id"),row.getBytes("result_nonce"),row.getBytes("result_ciphertext")),instant(row,"original_observed_at"),row.getBytes("extraction_output_sha256"),row.getString("rights_bindings"), row.getString("source_platform"))).optional();
            if(selected.isEmpty())return new Rejected(Reason.NOT_FOUND);var row=selected.orElseThrow();
            if(!databaseNow().isBefore(row.expiry()))return new Rejected(Reason.RESULT_EXPIRED);
            if(row.revoked()!=null||"FAILED".equals(row.status())&&!java.util.List.of("PLACE_PROVIDER_UNAVAILABLE","PROCESSING_DEADLINE_EXCEEDED").contains(row.failure()))return new Rejected(Reason.RESULT_FAILED);
            if(!java.util.List.of("READY","NO_CANDIDATE","FAILED").contains(row.status()))return new Rejected(Reason.RESULT_NOT_READY);
            if ("YOUTUBE".equals(row.sourcePlatform()) && row.envelope()!=null && !row.expiry().equals(row.resultExpiry())) return new Rejected(Reason.RESULT_PROJECTION_INVALID);
            if ("YOUTUBE".equals(row.sourcePlatform()) && "NO_CANDIDATE".equals(row.status()) && row.envelope() == null) {
                return new Rejected(retentionAuthorized ? Reason.RESULT_EMPTY : Reason.FEATURE_UNAVAILABLE);
            }
            if(row.envelope()==null)return new Rejected("FAILED".equals(row.status())?Reason.RESULT_FAILED:Reason.RESULT_PROJECTION_INVALID);
            if(!retentionAuthorized)return new Rejected(Reason.FEATURE_UNAVAILABLE);
            if(!digest(row.digest())||row.envelope().ciphertext().length>NaverResultEnvelopeCodec.CAP+16||row.snapshot()!=null&&(!digest(row.sourceDigest())||!Arrays.equals(row.sourceDigest(),row.actualDigest())))return new Rejected(Reason.RESULT_PROJECTION_INVALID);
            byte[] bytes=null;
            try {
                var rights=java.util.List.of(mapper.readValue(row.rights(),ExtractionJobWorkerStore.Right[].class));
                naverAuthority.require(owner,epoch,rights,false);
                bytes=cipher.decrypt(row.envelope(),ExtractionEnvelopeAad.naverResult(owner,job,row.revision(),row.digest(),row.snapshot(),epoch,row.sourcePlatform(),row.resultExpiry()));
                if(!java.security.MessageDigest.isEqual(NaverResultEnvelopeCodec.digest(bytes),row.digest()))throw new IllegalArgumentException("Naver digest");
                var decoded=NaverResultEnvelopeCodec.decode(bytes, row.sourcePlatform());var data=decoded.naver();
                if(!epoch.equals(data.dataEpoch())||!rights.equals(data.rightsBindings())||!row.observed().equals(decoded.providerObservedAt())
                        ||(row.snapshot()==null)!=(decoded.extractionOutputSha256()==null)||row.snapshot()!=null&&!decoded.extractionOutputSha256().equals(HexFormat.of().formatHex(row.sourceDigest()))
                        ||("READY".equals(row.status()))!=(data.candidateCount()>0))throw new IllegalArgumentException("Naver result binding");
                var ref=row.snapshot()==null?null:new ExtractionJobWorkerStore.SnapshotIdentity(row.snapshot(),HexFormat.of().parseHex(decoded.sourceContentSha256()),HexFormat.of().parseHex(decoded.extractionContractSha256()),row.sourceDigest(),row.observed());
                return new StoredNaver(job,row.revision(),row.digest(),row.expiry(),epoch,data,ref,row.sourcePlatform());
            } catch(IllegalArgumentException invalid){return new Rejected(Reason.RESULT_PROJECTION_INVALID);}
            finally {if(bytes!=null)Arrays.fill(bytes,(byte)0);}
        } catch(DataAccessException unavailable){return readFailure(unavailable);}
    }
    private record NaverRow(String status,String failure,Instant expiry,Instant resultExpiry,Instant revoked,long revision,byte[] digest,UUID snapshot,byte[] sourceDigest,ExtractionDataCipher.Envelope envelope,Instant observed,byte[] actualDigest,String rights,String sourcePlatform) { }

	@Override
	public Load load(UUID ownerId, UUID jobId) {
		if (ownerId == null || jobId == null) return new Rejected(Reason.NOT_FOUND);
		try {
			return loadStored(ownerId, jobId, false);
		}
		catch (DataAccessException unavailable) {
			return readFailure(unavailable);
		}
	}

	@Override public Load loadV2(UUID ownerId, UUID jobId) {
        if (ownerId == null || jobId == null) return new Rejected(Reason.NOT_FOUND);
        try { return loadStored(ownerId, jobId, true); }
        catch (DataAccessException unavailable) { return readFailure(unavailable); }
    }

    private static Load readFailure(DataAccessException failure) {
        ReadCategory category = transientReadCategory(failure);
        if (category == null) throw failure;
        try { org.slf4j.LoggerFactory.getLogger(JdbcExtractionJobResultService.class)
                .warn("extraction_job_read stage=RESULT category={} outcome=RETRYABLE", category); }
        catch (RuntimeException ignored) { /* logging does not change the response */ }
        return new Rejected(Reason.INTERNAL_RETRYABLE);
    }

    private enum ReadCategory { CONNECTION_UNAVAILABLE, STATEMENT_TIMEOUT, TRANSIENT_UNAVAILABLE }
    private static ReadCategory transientReadCategory(Throwable failure) {
        ReadCategory found = null;
        for (int depth = 0; failure != null && depth < 12; depth++, failure = failure.getCause()) {
            if (failure instanceof org.springframework.dao.QueryTimeoutException || failure instanceof java.sql.SQLTimeoutException)
                return ReadCategory.STATEMENT_TIMEOUT;
            if (failure instanceof org.springframework.jdbc.CannotGetJdbcConnectionException
                    || failure instanceof org.springframework.dao.DataAccessResourceFailureException)
                found = ReadCategory.CONNECTION_UNAVAILABLE;
            else if (found == null && (failure instanceof org.springframework.dao.TransientDataAccessException
                    || failure instanceof org.springframework.dao.RecoverableDataAccessException
                    || failure instanceof java.sql.SQLTransientException || failure instanceof java.sql.SQLRecoverableException))
                found = ReadCategory.TRANSIENT_UNAVAILABLE;
            if (failure instanceof java.sql.SQLException sql) {
                String state = sql.getSQLState();
                if ("57014".equals(state)) return ReadCategory.STATEMENT_TIMEOUT;
                if (state != null && (state.startsWith("08") || java.util.Set.of("57P01","57P02","57P03").contains(state)))
                    found = ReadCategory.CONNECTION_UNAVAILABLE;
            }
        }
        return found;
    }
    private Load loadStored(UUID ownerId, UUID jobId, boolean successor) {
		Optional<Row> selected = this.jdbc.sql("""
				select j.status, j.failure_code, j.retention_revoked_at, j.expires_at, coalesce(to_jsonb(j)->>'result_profile', 'LEGACY_V1') as result_profile, coalesce(to_jsonb(r)->>'result_profile', 'LEGACY_V1') as stored_profile,
				       r.result_revision, r.result_digest, r.source_context_snapshot_id,
				       r.source_context_digest, r.result_key_id, r.result_nonce,
				       r.result_ciphertext, r.original_observed_at,
				       s.extraction_output_sha256
				from pinpop.extraction_jobs j
				left join pinpop.extraction_job_results r on r.job_id = j.id and r.owner_id = j.owner_id
				left join pinpop.source_context_snapshots s on s.id = r.source_context_snapshot_id
				where j.id = :job and j.owner_id = :owner
                  and coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') = 'INSTAGRAM'
				  and j.tombstone_expires_at > transaction_timestamp()
				""").param("job", jobId).param("owner", ownerId)
				.query(this::row).optional();
		if (selected.isEmpty()) return new Rejected(Reason.NOT_FOUND);
		Row row = selected.orElseThrow();
		Instant now = databaseNow();
		if (!now.isBefore(row.expiresAt())) return new Rejected(Reason.RESULT_EXPIRED);
		if (row.retentionRevokedAt() != null) {
			return new Rejected(Reason.RESULT_FAILED);
		}
		if("NAVER_V1".equals(row.resultProfile()))return new Rejected(Reason.RESULT_PROFILE_UNSUPPORTED);
        if ("QUALITY_V2".equals(row.resultProfile())) {
            if (!successor) return new Rejected(Reason.RESULT_PROFILE_UNSUPPORTED);
            if (!retentionAuthorized) return new Rejected(Reason.FEATURE_UNAVAILABLE);
            boolean failedRecovery = "FAILED".equals(row.status())
                    && "PLACE_PROVIDER_UNAVAILABLE".equals(row.failureCode()) && row.resultEnvelope() != null;
            if ("FAILED".equals(row.status()) && !failedRecovery) return new Rejected(Reason.RESULT_FAILED);
            if (!failedRecovery && !java.util.List.of("READY", "NO_CANDIDATE").contains(row.status())) return new Rejected(Reason.RESULT_NOT_READY);
            return loadQuality(ownerId, jobId, row);
        }
        if ("FAILED".equals(row.status())) return new Rejected(Reason.RESULT_FAILED);
        if ("NO_CANDIDATE".equals(row.status())) return new Rejected(Reason.RESULT_EMPTY);
		if (!this.retentionAuthorized) return new Rejected(Reason.FEATURE_UNAVAILABLE);
		if (!("READY".equals(row.status()))) return new Rejected(Reason.RESULT_NOT_READY);
		if (row.resultEnvelope() == null || row.snapshotId() == null
				|| !digest(row.resultDigest()) || !digest(row.sourceContextDigest())
				|| !digest(row.storedSnapshotDigest())
				|| !Arrays.equals(row.sourceContextDigest(), row.storedSnapshotDigest())) {
			return new Rejected(Reason.RESULT_PROJECTION_INVALID);
		}
		byte[] plaintext = null;
		try {
			plaintext = this.cipher.decrypt(row.resultEnvelope(), ExtractionEnvelopeAad.result(
					ownerId, jobId, row.resultRevision(), row.resultDigest(), row.snapshotId()));
			StoredEnvelope stored = this.mapper.readValue(plaintext, StoredEnvelope.class);
			if (!"extraction-job-result-envelope.v1".equals(stored.schemaVersion())
					|| !stored.extractionOutputSha256().equals(
							HexFormat.of().formatHex(row.sourceContextDigest()))) {
				return new Rejected(Reason.RESULT_PROJECTION_INVALID);
			}
				var reference = new ExtractionJobWorkerStore.SnapshotIdentity(
						row.snapshotId(), HexFormat.of().parseHex(stored.sourceContentSha256()),
						HexFormat.of().parseHex(stored.extractionContractSha256()),
						HexFormat.of().parseHex(stored.extractionOutputSha256()),
						Instant.parse(stored.providerSnapshotObservedAt()));
				if (!reference.providerSnapshotObservedAt().equals(row.originalObservedAt())) {
					return new Rejected(Reason.RESULT_PROJECTION_INVALID);
				}
			return new Stored(jobId, row.resultRevision(), row.resultDigest(), row.expiresAt(),
					stored.selection(), reference);
		}
		catch (RuntimeException failure) {
			// AAD/decryption, schema, digest, timestamp, or canonical-shape failures are
			// immutable projection failures. Retrying the same Job/revision cannot repair them.
			return new Rejected(Reason.RESULT_PROJECTION_INVALID);
		}
		finally {
			if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
		}
	}

    private Load loadQuality(UUID owner, UUID job, Row row) {
        if (!"QUALITY_V2".equals(row.storedProfile()) || row.resultEnvelope() == null || !digest(row.resultDigest())
                || row.resultEnvelope().ciphertext().length > QualityResultEnvelopeCodec.CAP + 16
                || row.snapshotId() != null && (!digest(row.sourceContextDigest()) || !Arrays.equals(row.sourceContextDigest(), row.storedSnapshotDigest())))
            return new Rejected(Reason.RESULT_PROJECTION_INVALID);
        byte[] plaintext = null;
        try {
            plaintext = cipher.decrypt(row.resultEnvelope(), ExtractionEnvelopeAad.qualityResult(owner, job, row.resultRevision(), row.resultDigest(), row.snapshotId()));
            if (!java.security.MessageDigest.isEqual(row.resultDigest(), QualityResultEnvelopeCodec.digest(plaintext))) throw new IllegalArgumentException("digest");
            var stored = QualityResultEnvelopeCodec.decode(plaintext);
            if (!Instant.parse(stored.providerObservedAt()).equals(row.originalObservedAt())
                    || (row.snapshotId() == null) != (stored.extractionOutputSha256() == null)
                    || row.snapshotId() != null && !stored.extractionOutputSha256().equals(HexFormat.of().formatHex(row.sourceContextDigest())))
                throw new IllegalArgumentException("quality snapshot binding");
            if (("READY".equals(row.status())) != (stored.quality().selection().candidateCount() > 0)) throw new IllegalArgumentException("quality terminal");
            if ("FAILED".equals(row.status()) && !stored.quality().lookupFailureRecovery()) throw new IllegalArgumentException("quality failure recovery");
            for (var c : stored.quality().inventory()) {
                var ref = c.sourceContextReference();
                if (ref == null || !ref.snapshotId().equals(row.snapshotId()) || !Arrays.equals(ref.extractionOutputSha256(), row.sourceContextDigest())
                        || !HexFormat.of().formatHex(ref.sourceContentSha256()).equals(stored.sourceContentSha256())
                        || !HexFormat.of().formatHex(ref.extractionContractSha256()).equals(stored.extractionContractSha256())
                        || c.providerObservedAt() != row.originalObservedAt().getEpochSecond()) throw new IllegalArgumentException("quality candidate binding");
            }
            var reference = row.snapshotId() == null ? null : new ExtractionJobWorkerStore.SnapshotIdentity(
                    row.snapshotId(), HexFormat.of().parseHex(stored.sourceContentSha256()),
                    HexFormat.of().parseHex(stored.extractionContractSha256()), row.sourceContextDigest(), row.originalObservedAt());
            return new StoredQuality(job, row.resultRevision(), row.resultDigest(), row.expiresAt(), stored.quality(), reference);
        } catch (RuntimeException invalid) { return new Rejected(Reason.RESULT_PROJECTION_INVALID); }
        finally { if (plaintext != null) Arrays.fill(plaintext, (byte) 0); }
    }

	private static boolean digest(byte[] value) {
		return value != null && value.length == 32;
	}

	private Row row(ResultSet rows, int ignored) throws SQLException {
		String key = rows.getString("result_key_id");
		return new Row(rows.getString("status"), instant(rows, "retention_revoked_at"),
				instant(rows, "expires_at"), rows.getLong("result_revision"),
				rows.getBytes("result_digest"),
				rows.getObject("source_context_snapshot_id", UUID.class),
				rows.getBytes("source_context_digest"),
					key == null ? null : new ExtractionDataCipher.Envelope(
							key, rows.getBytes("result_nonce"), rows.getBytes("result_ciphertext")),
					rows.getBytes("extraction_output_sha256"), instant(rows, "original_observed_at"), rows.getString("result_profile"), rows.getString("stored_profile"), rows.getString("failure_code"));
	}

	private Instant databaseNow() {
		return this.jdbc.sql("select transaction_timestamp()")
				.query((rows, ignored) -> rows.getObject(1, OffsetDateTime.class).toInstant()).single();
	}
	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private record Row(String status, Instant retentionRevokedAt, Instant expiresAt,
			long resultRevision, byte[] resultDigest, UUID snapshotId,
			byte[] sourceContextDigest, ExtractionDataCipher.Envelope resultEnvelope,
			byte[] storedSnapshotDigest, Instant originalObservedAt, String resultProfile, String storedProfile, String failureCode) { }
}
