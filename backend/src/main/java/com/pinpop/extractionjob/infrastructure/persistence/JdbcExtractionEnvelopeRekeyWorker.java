package com.pinpop.extractionjob.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionEnvelopeRekeyStore;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Rekeys only key/nonce/ciphertext columns using exact-AAD and old-bytes CAS. */
public final class JdbcExtractionEnvelopeRekeyWorker implements ExtractionEnvelopeRekeyStore {

	private final JdbcClient jdbc;
	private final TransactionTemplate transactions;
	private final ExtractionDataCipher cipher;
	private final boolean retentionAuthorized;

	public JdbcExtractionEnvelopeRekeyWorker(JdbcClient jdbc, TransactionTemplate transactions,
			ExtractionDataCipher cipher, boolean retentionAuthorized) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.cipher = Objects.requireNonNull(cipher, "cipher");
		this.retentionAuthorized = retentionAuthorized;
		if (cipher.activeKeyId() == null) {
			throw new IllegalArgumentException("rekey requires an active data-key identity");
		}
	}

	@Override
	public int rekeyOnce() {
		if (!this.retentionAuthorized) return 0;
		return rekey(this::job) + rekey(this::result) + rekey(this::grant)
				+ rekey(this::device) + rekey(this::push);
	}

	private int rekey(Function<String, Integer> operation) {
		return Objects.requireNonNull(this.transactions.execute(ignored ->
				operation.apply(this.cipher.activeKeyId())));
	}

	private int job(String active) {
		Optional<Job> candidate = this.jdbc.sql("""
				select id, owner_id, client_request_id, operation,
				       url_key_id, url_nonce, url_ciphertext, coalesce(to_jsonb(extraction_jobs)->>'result_profile','LEGACY_V1') as result_profile
				from pinpop.extraction_jobs
				where tombstoned_at is null and retention_revoked_at is null
				  and expires_at > transaction_timestamp()
				  and url_key_id <> :active
				order by id for update skip locked limit 1
				""").param("active", active).query(this::jobRow).optional();
		if (candidate.isEmpty()) return 0;
		Job row = candidate.orElseThrow();
		return replace(row.envelope(), ExtractionEnvelopeAad.jobUrl(row.ownerId(), row.id(),
				row.operation(), row.clientRequestId(), com.pinpop.extractionjob.domain.ExtractionResultProfile.valueOf(row.profile())), next -> this.jdbc.sql("""
				update pinpop.extraction_jobs set url_key_id = :new_key,
				 url_nonce = :new_nonce, url_ciphertext = :new_ciphertext
				where id = :id and owner_id = :owner and client_request_id = :request
				  and operation = :operation and tombstoned_at is null
				  and retention_revoked_at is null and expires_at > transaction_timestamp()
				  and url_key_id = :old_key
				  and url_nonce = :old_nonce and url_ciphertext = :old_ciphertext
				""").param("new_key", next.keyId()).param("new_nonce", next.nonce())
				.param("new_ciphertext", next.ciphertext()).param("id", row.id())
				.param("owner", row.ownerId()).param("request", row.clientRequestId())
				.param("operation", row.operation().name()).param("old_key", row.envelope().keyId())
				.param("old_nonce", row.envelope().nonce())
				.param("old_ciphertext", row.envelope().ciphertext()).update());
	}

	private int result(String active) {
		Optional<Result> candidate = this.jdbc.sql("""
				select r.job_id, r.owner_id, r.result_revision, r.result_digest, r.expires_at,
				       r.source_context_snapshot_id, r.result_key_id, r.result_nonce,
				       r.result_ciphertext, coalesce(to_jsonb(r)->>'result_profile','LEGACY_V1') as result_profile,nullif(to_jsonb(r)->>'data_epoch','')::uuid as data_epoch,
                       coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') as source_platform
				from pinpop.extraction_job_results r
				join pinpop.extraction_jobs j on j.id = r.job_id and j.owner_id = r.owner_id
				where r.expires_at > transaction_timestamp() and j.retention_revoked_at is null
				  and r.result_key_id <> :active
				order by r.job_id for update of r skip locked limit 1
				""").param("active", active).query(this::resultRow).optional();
		if (candidate.isEmpty()) return 0;
		Result row = candidate.orElseThrow();
		return replace(row.envelope(), "NAVER_V1".equals(row.profile())?ExtractionEnvelopeAad.naverResult(row.ownerId(),row.jobId(),row.resultRevision(),row.resultDigest(),row.snapshotId(),row.epoch(),row.sourcePlatform(),row.expiry()):"QUALITY_V2".equals(row.profile()) ? ExtractionEnvelopeAad.qualityResult(row.ownerId(), row.jobId(), row.resultRevision(), row.resultDigest(), row.snapshotId()) : ExtractionEnvelopeAad.result(row.ownerId(), row.jobId(),
				row.resultRevision(), row.resultDigest(), row.snapshotId()), plaintext -> {
            if ("TIKTOK".equals(row.sourcePlatform()) || "YOUTUBE".equals(row.sourcePlatform())) {
                if (!"NAVER_V1".equals(row.profile()) || !java.security.MessageDigest.isEqual(
                        row.resultDigest(), NaverResultEnvelopeCodec.digest(plaintext))) {
                    throw new IllegalArgumentException("Social rekey result digest mismatch");
                }
                if (!row.epoch().equals(NaverResultEnvelopeCodec.decode(plaintext, row.sourcePlatform()).naver().dataEpoch()))
                    throw new IllegalArgumentException("Social rekey result epoch mismatch");
            }
        }, next -> this.jdbc.sql("""
				update pinpop.extraction_job_results set result_key_id = :new_key,
				 result_nonce = :new_nonce, result_ciphertext = :new_ciphertext
				where job_id = :job and owner_id = :owner and result_revision = :revision
				  and result_digest = :digest and source_context_snapshot_id is not distinct from :snapshot
				  and expires_at > transaction_timestamp()
				  and exists (select 1 from pinpop.extraction_jobs j
				              where j.id = :job and j.owner_id = :owner
				                and j.retention_revoked_at is null)
				  and result_key_id = :old_key and result_nonce = :old_nonce
				  and result_ciphertext = :old_ciphertext
				""").param("new_key", next.keyId()).param("new_nonce", next.nonce())
				.param("new_ciphertext", next.ciphertext()).param("job", row.jobId())
				.param("owner", row.ownerId()).param("revision", row.resultRevision())
				.param("digest", row.resultDigest()).param("snapshot", row.snapshotId())
				.param("old_key", row.envelope().keyId()).param("old_nonce", row.envelope().nonce())
				.param("old_ciphertext", row.envelope().ciphertext()).update());
	}

	private int grant(String active) {
		Optional<Grant> candidate = this.jdbc.sql("""
				select id, owner_id, installation_id, installation_generation,
				       grant_generation, client_request_id,
				       replay_key_id, replay_nonce, replay_ciphertext
				from pinpop.native_share_ingestion_grants
				where revoked_at is null and replay_expires_at > transaction_timestamp()
				  and replay_key_id <> :active
				order by id for update skip locked limit 1
				""").param("active", active).query(this::grantRow).optional();
		if (candidate.isEmpty()) return 0;
		Grant row = candidate.orElseThrow();
		return replace(row.envelope(), ExtractionEnvelopeAad.grantReplay(row.ownerId(), row.id(),
				row.installationId(), row.installationGeneration(), row.generation(),
				row.clientRequestId()), next -> this.jdbc.sql("""
				update pinpop.native_share_ingestion_grants set replay_key_id = :new_key,
				 replay_nonce = :new_nonce, replay_ciphertext = :new_ciphertext
				where id = :id and owner_id = :owner and installation_id = :installation
				  and installation_generation = :installation_generation
				  and grant_generation = :generation and client_request_id = :request
				  and revoked_at is null and replay_expires_at > transaction_timestamp()
				  and replay_key_id = :old_key and replay_nonce = :old_nonce
				  and replay_ciphertext = :old_ciphertext
				""").param("new_key", next.keyId()).param("new_nonce", next.nonce())
				.param("new_ciphertext", next.ciphertext()).param("id", row.id())
				.param("owner", row.ownerId()).param("installation", row.installationId())
				.param("installation_generation", row.installationGeneration())
				.param("generation", row.generation()).param("request", row.clientRequestId())
				.param("old_key", row.envelope().keyId()).param("old_nonce", row.envelope().nonce())
				.param("old_ciphertext", row.envelope().ciphertext()).update());
	}

	private int device(String active) {
		Optional<Device> candidate = this.jdbc.sql("""
				select id, owner_id, installation_id, installation_generation,
				       client_generation, environment, bundle_id,
				       token_key_id, token_nonce, token_ciphertext
				from pinpop.native_notification_devices
				where status = 'ACTIVE' and expires_at > transaction_timestamp()
				  and token_key_id <> :active
				order by id for update skip locked limit 1
				""").param("active", active).query(this::deviceRow).optional();
		if (candidate.isEmpty()) return 0;
		Device row = candidate.orElseThrow();
		return replace(row.envelope(), ExtractionEnvelopeAad.deviceToken(row.ownerId(), row.id(),
				row.installationId(), row.installationGeneration(), row.generation(), row.environment(),
				row.bundleId()), next -> this.jdbc.sql("""
				update pinpop.native_notification_devices set token_key_id = :new_key,
				 token_nonce = :new_nonce, token_ciphertext = :new_ciphertext
				where id = :id and owner_id = :owner and installation_id = :installation
				  and installation_generation = :installation_generation
				  and client_generation = :generation and environment = :environment
				  and status = 'ACTIVE' and expires_at > transaction_timestamp()
				  and bundle_id = :bundle and token_key_id = :old_key
				  and token_nonce = :old_nonce and token_ciphertext = :old_ciphertext
				""").param("new_key", next.keyId()).param("new_nonce", next.nonce())
				.param("new_ciphertext", next.ciphertext()).param("id", row.id())
				.param("owner", row.ownerId()).param("installation", row.installationId())
				.param("installation_generation", row.installationGeneration())
				.param("generation", row.generation()).param("environment", row.environment())
				.param("bundle", row.bundleId()).param("old_key", row.envelope().keyId())
				.param("old_nonce", row.envelope().nonce())
				.param("old_ciphertext", row.envelope().ciphertext()).update());
	}

	private int push(String active) {
		Optional<Push> candidate = this.jdbc.sql("""
				select p.id, p.owner_id, p.job_id, p.notification_revision,
				       p.device_id, p.device_generation, p.resume_key_id,
				       p.resume_nonce, p.resume_ciphertext
				from pinpop.extraction_job_push_deliveries p
				join pinpop.extraction_jobs j on j.id = p.job_id and j.owner_id = p.owner_id
				where p.expires_at > transaction_timestamp() and j.retention_revoked_at is null
				  and p.resume_key_id <> :active
				order by p.id for update of p skip locked limit 1
				""").param("active", active).query(this::pushRow).optional();
		if (candidate.isEmpty()) return 0;
		Push row = candidate.orElseThrow();
		return replace(row.envelope(), ExtractionEnvelopeAad.pushResume(row.ownerId(), row.id(),
				row.jobId(), row.notificationRevision(), row.deviceId(), row.deviceGeneration()),
				next -> this.jdbc.sql("""
				update pinpop.extraction_job_push_deliveries set resume_key_id = :new_key,
				 resume_nonce = :new_nonce, resume_ciphertext = :new_ciphertext
				where id = :id and owner_id = :owner and job_id = :job
				  and notification_revision = :revision and device_id = :device
				  and device_generation = :generation and resume_key_id = :old_key
				  and expires_at > transaction_timestamp()
				  and exists (select 1 from pinpop.extraction_jobs j
				              where j.id = :job and j.owner_id = :owner
				                and j.retention_revoked_at is null)
				  and resume_nonce = :old_nonce and resume_ciphertext = :old_ciphertext
				""").param("new_key", next.keyId()).param("new_nonce", next.nonce())
				.param("new_ciphertext", next.ciphertext()).param("id", row.id())
				.param("owner", row.ownerId()).param("job", row.jobId())
				.param("revision", row.notificationRevision()).param("device", row.deviceId())
				.param("generation", row.deviceGeneration()).param("old_key", row.envelope().keyId())
				.param("old_nonce", row.envelope().nonce())
				.param("old_ciphertext", row.envelope().ciphertext()).update());
	}

	private int replace(ExtractionDataCipher.Envelope old, byte[] aad,
			Function<ExtractionDataCipher.Envelope, Integer> update) {
        return replace(old, aad, ignored -> { }, update);
    }

    private int replace(ExtractionDataCipher.Envelope old, byte[] aad, java.util.function.Consumer<byte[]> validate,
            Function<ExtractionDataCipher.Envelope, Integer> update) {
		byte[] plaintext = this.cipher.decrypt(old, aad);
		try {
            validate.accept(plaintext);
			ExtractionDataCipher.Envelope next = this.cipher.encrypt(plaintext, aad);
			if (!this.cipher.activeKeyId().equals(next.keyId())) {
				throw new IllegalStateException("rekey did not use the active key");
			}
			return update.apply(next) == 1 ? 1 : 0;
		}
		finally { Arrays.fill(plaintext, (byte) 0); }
	}

	private Job jobRow(ResultSet row, int ignored) throws SQLException {
		return new Job(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("client_request_id", UUID.class),
				ExtractionJobOperation.valueOf(row.getString("operation")), envelope(row, "url"), row.getString("result_profile"));
	}
	private Result resultRow(ResultSet row, int ignored) throws SQLException {
		return new Result(row.getObject("job_id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getLong("result_revision"), row.getBytes("result_digest"),
				row.getObject("source_context_snapshot_id", UUID.class), envelope(row, "result"), row.getString("result_profile"), row.getObject("data_epoch", UUID.class), row.getString("source_platform"), row.getObject("expires_at", java.time.OffsetDateTime.class).toInstant());
	}
	private Grant grantRow(ResultSet row, int ignored) throws SQLException {
		return new Grant(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("installation_id", UUID.class),
				row.getObject("installation_generation", UUID.class), row.getLong("grant_generation"),
				row.getObject("client_request_id", UUID.class), envelope(row, "replay"));
	}
	private Device deviceRow(ResultSet row, int ignored) throws SQLException {
		return new Device(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("installation_id", UUID.class),
				row.getObject("installation_generation", UUID.class), row.getLong("client_generation"),
				row.getString("environment"), row.getString("bundle_id"), envelope(row, "token"));
	}
	private Push pushRow(ResultSet row, int ignored) throws SQLException {
		return new Push(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("job_id", UUID.class), row.getLong("notification_revision"),
				row.getObject("device_id", UUID.class), row.getLong("device_generation"),
				envelope(row, "resume"));
	}
	private static ExtractionDataCipher.Envelope envelope(ResultSet row, String prefix)
			throws SQLException {
		return new ExtractionDataCipher.Envelope(row.getString(prefix + "_key_id"),
				row.getBytes(prefix + "_nonce"), row.getBytes(prefix + "_ciphertext"));
	}

	private record Job(UUID id, UUID ownerId, UUID clientRequestId,
			ExtractionJobOperation operation, ExtractionDataCipher.Envelope envelope, String profile) { }
	private record Result(UUID jobId, UUID ownerId, long resultRevision, byte[] resultDigest,
			UUID snapshotId, ExtractionDataCipher.Envelope envelope, String profile, UUID epoch, String sourcePlatform, java.time.Instant expiry) { }
	private record Grant(UUID id, UUID ownerId, UUID installationId,
			UUID installationGeneration, long generation, UUID clientRequestId,
			ExtractionDataCipher.Envelope envelope) { }
	private record Device(UUID id, UUID ownerId, UUID installationId,
			UUID installationGeneration, long generation, String environment, String bundleId,
			ExtractionDataCipher.Envelope envelope) { }
	private record Push(UUID id, UUID ownerId, UUID jobId, long notificationRevision,
			UUID deviceId, long deviceGeneration, ExtractionDataCipher.Envelope envelope) { }
}
