package com.pinpop.extractionjob.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionPushDeliveryStore;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Claims encrypted delivery rows and applies APNs results with an exact lease/generation fence. */
public final class JdbcExtractionPushDeliveryStore implements ExtractionPushDeliveryStore {

    private com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverAuthority=com.pinpop.extractionjob.application.port.out.NaverResultAuthority.unavailable();
    public JdbcExtractionPushDeliveryStore withNaverAuthority(com.pinpop.extractionjob.application.port.out.NaverResultAuthority authority){naverAuthority=Objects.requireNonNull(authority);return this;}
	private final JdbcClient jdbc;
	private final TransactionTemplate transactions;
	private final ExtractionDataCipher cipher;

	public JdbcExtractionPushDeliveryStore(JdbcClient jdbc, TransactionTemplate transactions,
			ExtractionDataCipher cipher) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.cipher = Objects.requireNonNull(cipher, "cipher");
	}

    private boolean savedEligible(UUID job,UUID owner,UUID device,long generation){
        if(!ExtractionCompletionReadiness.ready(jdbc))return false;
        var epoch=jdbc.sql("""
            select c.data_epoch from pinpop.extraction_job_completions c
            join pinpop.extraction_jobs j on j.id=c.job_id and j.owner_id=c.owner_id
            join pinpop.native_notification_devices d on d.id=j.frozen_device_id and d.owner_id=j.owner_id
            where c.job_id=:job and c.owner_id=:owner and c.outcome='AUTO_SAVED' and c.hybrid_device
                and d.id=:device and d.hybrid_completion and d.client_generation=:generation
                and j.frozen_device_generation=d.client_generation and j.status='READY'
                and j.retention_revoked_at is null and j.expires_at>clock_timestamp()
            """).param("job",job).param("owner",owner).param("device",device).param("generation",generation).query(UUID.class).optional();
        if(epoch.isEmpty())return false;
        if(!epoch.get().equals(naverAuthority.currentEpoch(owner,false)))return false;
        NaverStoredResultRights.require(jdbc,naverAuthority,owner,epoch.get(),job);return true;
    }
    private boolean existingOnly(UUID job){return jdbc.sql("select created_place_count=0 and newly_linked_place_count=0 from pinpop.extraction_job_completions where job_id=:job and outcome='AUTO_SAVED'")
        .param("job",job).query(Boolean.class).optional().orElse(false);}

	@Override
	public List<Lease> claim(int limit) {
		if (limit < 1 || limit > 50) throw new IllegalArgumentException("push claim limit must be 1..50");
		return Objects.requireNonNull(this.transactions.execute(ignored -> {
			Instant now = databaseNow();
			List<UUID> ids = this.jdbc.sql("""
					select j.id from pinpop.extraction_jobs j where exists (
					 select 1 from pinpop.extraction_job_push_deliveries p where p.job_id = j.id
					 and p.status in ('PENDING', 'RETRYABLE') and p.due_at <= :now)
					and not exists (select 1 from pinpop.extraction_job_push_deliveries active
					 where active.job_id = j.id and active.lease_until > :now)
					order by j.id for update of j skip locked limit :limit
					""").param("now", timestamp(now)).param("limit", limit)
					.query(UUID.class).list();
			List<Lease> result = new ArrayList<>();
			for (UUID jobId : ids) {
				var id = this.jdbc.sql("""
						select id from pinpop.extraction_job_push_deliveries where job_id = :job
						and status in ('PENDING', 'RETRYABLE') and due_at <= :now
						and (lease_until is null or lease_until <= :now)
						order by notification_revision, due_at, id for update skip locked limit 1
						""").param("job", jobId).param("now", timestamp(now)).query(UUID.class).optional();
				if (id.isEmpty()) continue;
				Lease lease = claimOne(id.orElseThrow(), databaseNow());
				if (lease != null) result.add(lease);
			}
			return List.copyOf(result);
		}));
	}

	@Override
	public boolean dispatchable(Lease lease) {
		return Boolean.TRUE.equals(this.transactions.execute(ignored -> {
			if (this.jdbc.sql("select id from pinpop.extraction_jobs where id = :job for update")
					.param("job", lease.jobId()).query(UUID.class).optional().isEmpty()) return false;
            if("EXTRACTION_SAVED".equals(lease.eventType())&&!savedEligible(lease.jobId(),lease.ownerId(),lease.deviceId(),lease.deviceGeneration()))return false;
            if ("EXTRACTION_FAILED".equals(lease.eventType()) && (!ExtractionFailurePushReadiness.ready(this.jdbc)
                    || !ExtractionFailurePushReadiness.currentEpoch(this.jdbc,lease.jobId()))) return false;
			return this.jdbc.sql("""
					select count(*) from pinpop.extraction_job_push_deliveries p
					join pinpop.extraction_jobs j on j.id = p.job_id and j.owner_id = p.owner_id
					join pinpop.native_notification_devices d on d.id = p.device_id and d.owner_id = p.owner_id
					join pinpop.auth_sessions s on s.id = d.session_id and s.user_id = d.owner_id
                    join pinpop.auth_users u on u.id=j.owner_id and u.status='ACTIVE'
					where p.id = :id and p.lease_token = :lease and p.owner_id = :owner
					and p.status in ('PENDING', 'RETRYABLE') and p.lease_until > clock_timestamp()
					and p.expires_at > clock_timestamp() and j.retention_revoked_at is null
					and ((p.notification_revision = 1 and j.status in ('QUEUED', 'PROCESSING'))
					 or (p.notification_revision = 2 and p.event_type in ('EXTRACTION_READY','EXTRACTION_SAVED') and j.status = 'READY')
                     or (p.notification_revision=2 and p.event_type='EXTRACTION_FAILED' and j.expires_at>clock_timestamp()
                         and (j.status='NO_CANDIDATE' or (j.status='FAILED' and j.failure_code<>'RETENTION_NOT_AUTHORIZED'))))
					and d.client_generation = :generation and p.device_generation = d.client_generation
					and d.status = 'ACTIVE' and d.token_ciphertext is not null
					and d.expires_at > clock_timestamp() and d.session_id = :session
					and s.status = 'ACTIVE' and s.client_kind = 'NATIVE'
					and s.idle_expires_at > clock_timestamp() and s.absolute_expires_at > clock_timestamp()
					""").param("id", lease.deliveryId()).param("lease", lease.leaseToken())
					.param("owner", lease.ownerId()).param("generation", lease.deviceGeneration())
					.param("session", lease.sessionId()).query(Long.class).single() == 1;
		}));
	}

	private Lease claimOne(UUID deliveryId, Instant now) {
		Delivery row = this.jdbc.sql("""
				select p.id, p.owner_id, p.job_id, p.notification_revision,
				       p.device_id, p.device_generation, p.event_type,
				       p.resume_key_id, p.resume_nonce, p.resume_ciphertext,
				       p.apns_id, p.collapse_id, p.attempt_count, p.expires_at,
				       j.status as job_status, j.retention_revoked_at,
				       d.session_id, d.client_generation, d.status as device_status,
				       d.expires_at as device_expires_at, d.environment, d.bundle_id,
				       d.installation_id, d.installation_generation,
				       d.token_key_id, d.token_nonce, d.token_ciphertext,
				       s.status as session_status, s.client_kind as session_client_kind,
				       s.idle_expires_at as session_idle_expires_at,
				       s.absolute_expires_at as session_absolute_expires_at
				from pinpop.extraction_job_push_deliveries p
				join pinpop.extraction_jobs j on j.id = p.job_id and j.owner_id = p.owner_id
				join pinpop.native_notification_devices d
				  on d.id = p.device_id and d.owner_id = p.owner_id
				left join pinpop.auth_sessions s
				  on s.id = d.session_id and s.user_id = d.owner_id
				where p.id = :id
				""").param("id", deliveryId).query(this::delivery).single();
		if (!now.isBefore(row.expiresAt()) || row.attemptCount() >= 3) {
			setWithoutLease(deliveryId, "FAILED", now);
			return null;
		}
		if (row.notificationRevision() == 1
				&& !("QUEUED".equals(row.jobStatus()) || "PROCESSING".equals(row.jobStatus()))) {
			setWithoutLease(deliveryId, "SUPERSEDED_TERMINAL", now);
			return null;
		}
        boolean saved="EXTRACTION_SAVED".equals(row.eventType());
        if(saved&&!savedEligible(row.jobId(),row.ownerId(),row.deviceId(),row.deviceGeneration())){setWithoutLease(deliveryId,"CANCELLED",now);return null;}
        boolean failure = "EXTRACTION_FAILED".equals(row.eventType());
        boolean terminalEligible = failure ? ("FAILED".equals(row.jobStatus()) || "NO_CANDIDATE".equals(row.jobStatus()))
            && ExtractionFailurePushReadiness.ready(this.jdbc) && ExtractionFailurePushReadiness.currentEpoch(this.jdbc,row.jobId())
            : "READY".equals(row.jobStatus());
		if (row.notificationRevision() == 2
				&& (!terminalEligible || row.retentionRevokedAt() != null)) {
			setWithoutLease(deliveryId, "CANCELLED", now);
			return null;
		}
		if (!"ACTIVE".equals(row.deviceStatus())
				|| row.deviceGeneration() != row.currentDeviceGeneration()
				|| !now.isBefore(row.deviceExpiresAt()) || row.tokenEnvelope() == null
				|| !"ACTIVE".equals(row.sessionStatus())
				|| !"NATIVE".equals(row.sessionClientKind())
				|| row.sessionIdleExpiresAt() == null || !now.isBefore(row.sessionIdleExpiresAt())
				|| row.sessionAbsoluteExpiresAt() == null
				|| !now.isBefore(row.sessionAbsoluteExpiresAt())) {
			setWithoutLease(deliveryId, "CANCELLED", now);
			return null;
		}
		byte[] tokenBytes = null;
		byte[] resumeBytes = null;
		try {
			tokenBytes = this.cipher.decrypt(row.tokenEnvelope(), ExtractionEnvelopeAad.deviceToken(
					row.ownerId(), row.deviceId(), row.installationId(),
					row.installationGeneration(), row.deviceGeneration(), row.environment(), row.bundleId()));
			resumeBytes = this.cipher.decrypt(row.resumeEnvelope(), ExtractionEnvelopeAad.pushResume(
					row.ownerId(), row.id(), row.jobId(), row.notificationRevision(),
					row.deviceId(), row.deviceGeneration()));
			String token = new String(tokenBytes, StandardCharsets.US_ASCII);
			String resume = new String(resumeBytes, StandardCharsets.US_ASCII);
			if (!token.matches("[0-9a-f]{2,512}") || token.length() % 2 != 0
					|| !resume.matches("[A-Za-z0-9_-]{43}")) {
				throw new IllegalStateException("decrypted APNs material is malformed");
			}
			UUID leaseToken = UUID.randomUUID();
			int updated = this.jdbc.sql("""
					update pinpop.extraction_job_push_deliveries
					set attempt_count = attempt_count + 1, lease_token = :lease,
					    lease_until = :until, updated_at = :now
					where id = :id and status in ('PENDING', 'RETRYABLE')
					  and attempt_count = :attempt
					""").param("lease", leaseToken).param("until", timestamp(now.plusSeconds(30)))
					.param("now", timestamp(now)).param("id", row.id())
					.param("attempt", row.attemptCount()).update();
			if (updated != 1) return null;
			return new Lease(row.id(), leaseToken, row.ownerId(), row.sessionId(), row.jobId(),
					row.notificationRevision(), row.deviceId(), row.deviceGeneration(), row.eventType(),
					token, resume, row.environment(), row.bundleId(), row.apnsId(), row.collapseId(),
					row.attemptCount() + 1, row.expiresAt(),saved&&existingOnly(row.jobId()));
		}
		catch (RuntimeException rejectedEnvelope) {
			setWithoutLease(deliveryId, "FAILED", now);
			return null;
		}
		finally {
			if (tokenBytes != null) Arrays.fill(tokenBytes, (byte) 0);
			if (resumeBytes != null) Arrays.fill(resumeBytes, (byte) 0);
		}
	}

	@Override public void accepted(Lease lease) {
		finish(lease, "APNS_ACCEPTED", true, false);
	}

	@Override public void retry(Lease lease, Instant dueAt) {
		this.transactions.executeWithoutResult(ignored -> this.jdbc.sql("""
				update pinpop.extraction_job_push_deliveries
				set status = case when status in ('PENDING', 'RETRYABLE') then 'RETRYABLE' else status end,
				    due_at = case when status in ('PENDING', 'RETRYABLE') then :due else due_at end, lease_token = null,
				    lease_until = null, updated_at = transaction_timestamp()
				where id = :id and lease_token = :lease
				""").param("due", timestamp(dueAt)).param("id", lease.deliveryId())
				.param("lease", lease.leaseToken()).update());
	}

	@Override public void failed(Lease lease) {
		finish(lease, "FAILED", false, false);
	}

	@Override
	public void invalidateDevice(Lease lease) {
		this.transactions.executeWithoutResult(ignored -> {
			NativeExtractionCoordinationLocks.device(this.jdbc);
			// The same device -> delivery order used by DELETE and takeover.
			this.jdbc.sql("select id from pinpop.native_notification_devices where id = :id and owner_id = :owner for update")
					.param("id", lease.deviceId()).param("owner", lease.ownerId()).query(UUID.class).optional();
			Instant now = databaseNow();
			int fenced = this.jdbc.sql("""
					update pinpop.extraction_job_push_deliveries
					set status = 'FAILED', lease_token = null, lease_until = null, updated_at = :now
					where id = :id and lease_token = :lease
					  and status in ('PENDING', 'RETRYABLE')
					""").param("now", timestamp(now)).param("id", lease.deliveryId())
					.param("lease", lease.leaseToken()).update();
			if (fenced != 1) return;
			invalidateRegistration(this.jdbc, lease.deviceId(), lease.ownerId(), lease.deviceGeneration(), now);
        });
    }

    static void invalidateRegistration(JdbcClient jdbc, UUID device, UUID owner, long generation, Instant now) {
		int invalidated = jdbc.sql("""
				update pinpop.native_notification_devices
				set token_digest_key_id = null, token_digest = null, token_key_id = null,
				    token_nonce = null, token_ciphertext = null, environment = null,
				    bundle_id = null, permission = 'DENIED', status = 'PERMANENTLY_INACTIVE',
				    revoked_at = coalesce(revoked_at, :now), updated_at = :now
				where id = :device and owner_id = :owner and client_generation = :generation
				  and status = 'ACTIVE'
				""").param("now", timestamp(now)).param("device", device)
				.param("owner", owner).param("generation", generation)
				.update();
		if (invalidated == 1) {
			jdbc.sql("""
					update pinpop.extraction_job_push_deliveries
					set status = 'CANCELLED', cancelled_at = :now,
					    updated_at = :now
					where device_id = :device and device_generation = :generation
					  and status in ('PENDING', 'RETRYABLE')
					""").param("now", timestamp(now)).param("device", device)
					.param("generation", generation).update();
		}
    }

	private void finish(Lease lease, String status, boolean accepted, boolean cancelled) {
		this.transactions.executeWithoutResult(ignored -> this.jdbc.sql("""
				update pinpop.extraction_job_push_deliveries
				set status = case when status in ('PENDING', 'RETRYABLE') then :status else status end,
				    apns_accepted_at = case when :accepted and status in ('PENDING', 'RETRYABLE') then transaction_timestamp() else apns_accepted_at end,
				    cancelled_at = case when :cancelled then transaction_timestamp() else cancelled_at end,
				    lease_token = null, lease_until = null, updated_at = transaction_timestamp()
				where id = :id and lease_token = :lease
				""").param("status", status).param("accepted", accepted).param("cancelled", cancelled)
				.param("id", lease.deliveryId()).param("lease", lease.leaseToken()).update());
	}

	private void setWithoutLease(UUID id, String status, Instant now) {
		this.jdbc.sql("""
				update pinpop.extraction_job_push_deliveries
				set status = :status, cancelled_at = case when :status = 'CANCELLED' then :now else cancelled_at end,
				    lease_token = null, lease_until = null, updated_at = :now
				where id = :id and status in ('PENDING', 'RETRYABLE')
				""").param("status", status).param("now", timestamp(now)).param("id", id).update();
	}

	private Delivery delivery(ResultSet row, int ignored) throws SQLException {
		String tokenKey = row.getString("token_key_id");
		return new Delivery(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("job_id", UUID.class), row.getLong("notification_revision"),
				row.getObject("device_id", UUID.class), row.getLong("device_generation"),
				row.getString("event_type"), new ExtractionDataCipher.Envelope(
						row.getString("resume_key_id"), row.getBytes("resume_nonce"),
						row.getBytes("resume_ciphertext")), row.getObject("apns_id", UUID.class),
				row.getString("collapse_id"), row.getInt("attempt_count"), instant(row, "expires_at"),
				row.getString("job_status"), instant(row, "retention_revoked_at"),
				row.getObject("session_id", UUID.class), row.getLong("client_generation"),
				row.getString("device_status"), instant(row, "device_expires_at"),
				row.getString("environment"), row.getString("bundle_id"),
				row.getObject("installation_id", UUID.class),
				row.getObject("installation_generation", UUID.class),
				tokenKey == null ? null : new ExtractionDataCipher.Envelope(tokenKey,
						row.getBytes("token_nonce"), row.getBytes("token_ciphertext")),
				row.getString("session_status"), row.getString("session_client_kind"),
				instant(row, "session_idle_expires_at"),
				instant(row, "session_absolute_expires_at"));
	}

	private Instant databaseNow() {
		return this.jdbc.sql("select transaction_timestamp()")
				.query((row, ignored) -> instant(row, 1)).single().truncatedTo(ChronoUnit.MICROS);
	}
	private static Instant instant(ResultSet row, String column) throws SQLException {
		OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}
	private static Instant instant(ResultSet row, int column) throws SQLException {
		return row.getObject(column, OffsetDateTime.class).toInstant();
	}
	private static OffsetDateTime timestamp(Instant value) { return value.atOffset(ZoneOffset.UTC); }

	private record Delivery(UUID id, UUID ownerId, UUID jobId, long notificationRevision,
			UUID deviceId, long deviceGeneration, String eventType,
			ExtractionDataCipher.Envelope resumeEnvelope, UUID apnsId, String collapseId,
			int attemptCount, Instant expiresAt, String jobStatus, Instant retentionRevokedAt,
			UUID sessionId, long currentDeviceGeneration, String deviceStatus,
			Instant deviceExpiresAt, String environment, String bundleId, UUID installationId,
			UUID installationGeneration, ExtractionDataCipher.Envelope tokenEnvelope,
			String sessionStatus, String sessionClientKind, Instant sessionIdleExpiresAt,
			Instant sessionAbsoluteExpiresAt) { }
}
