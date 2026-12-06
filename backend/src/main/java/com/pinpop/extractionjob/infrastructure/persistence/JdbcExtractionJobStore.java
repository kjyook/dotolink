package com.pinpop.extractionjob.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.Base64;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.port.in.TikTokPostUrl;
import com.pinpop.extraction.application.port.in.YoutubeVideoUrl;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Reason;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRecord;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionJobStatus;
import com.pinpop.extractionjob.domain.ExtractionPurposeDigests;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Single-JDBC-runtime transactional admission/query adapter for V11. */
public final class JdbcExtractionJobStore implements ExtractionJobStore {

	private static final int LOCK_FIRST = 0x50494e50;
	private static final int LOCK_SECOND = 0x45584a42;
	private static final int OWNER_NONTERMINAL_LIMIT = 3;
	private static final int OWNER_HOURLY_LIMIT = 20;
	private static final int OWNER_DAILY_LIMIT = 100;
	private static final int GLOBAL_NONTERMINAL_LIMIT = 100;
	private static final int GLOBAL_DAILY_LIMIT = 500;

	private final JdbcClient jdbc;
    private final com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext traces;
	private final TransactionTemplate transactions;
	private final ExtractionDataCipher cipher;
	private final ExtractionDigestKeys digestKeys;
	private final com.pinpop.extractionjob.domain.ExtractionBacklogPolicy backlog;
	private final SecureRandom random = new SecureRandom();

	public JdbcExtractionJobStore(JdbcClient jdbc, TransactionTemplate transactions,
			ExtractionDataCipher cipher, ExtractionDigestKeys digestKeys) {
		this(jdbc, transactions, cipher, digestKeys, com.pinpop.extractionjob.domain.ExtractionBacklogPolicy.off());
    }

    public JdbcExtractionJobStore(JdbcClient jdbc, TransactionTemplate transactions,
            ExtractionDataCipher cipher, ExtractionDigestKeys digestKeys,
            com.pinpop.extractionjob.domain.ExtractionBacklogPolicy backlog) {
        this(jdbc, transactions, cipher, digestKeys, backlog, com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext.none());
    }

    public JdbcExtractionJobStore(JdbcClient jdbc, TransactionTemplate transactions, ExtractionDataCipher cipher,
            ExtractionDigestKeys digestKeys, com.pinpop.extractionjob.domain.ExtractionBacklogPolicy backlog, com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext traces) {
        this.traces = Objects.requireNonNull(traces);
        this.backlog = Objects.requireNonNull(backlog);
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.cipher = Objects.requireNonNull(cipher, "cipher");
		this.digestKeys = Objects.requireNonNull(digestKeys, "digestKeys");
	}

    private com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverAuthority=com.pinpop.extractionjob.application.port.out.NaverResultAuthority.unavailable();
    public JdbcExtractionJobStore withNaverAuthority(com.pinpop.extractionjob.application.port.out.NaverResultAuthority value){naverAuthority=Objects.requireNonNull(value);return this;}
    private java.util.function.Supplier<YoutubeAdmissionPolicy> youtubePolicy = () -> null;

    public JdbcExtractionJobStore withYoutubeAdmission(java.util.function.Supplier<YoutubeAdmissionPolicy> policy) {
        youtubePolicy = Objects.requireNonNull(policy);
        return this;
    }

    private java.util.function.BooleanSupplier automaticSaveAvailable = () -> false;
    public JdbcExtractionJobStore withAutomaticSaveAvailable(java.util.function.BooleanSupplier value) {
        automaticSaveAvailable = Objects.requireNonNull(value); return this;
    }

	@Override
	public Admission admit(AdmissionCommand command) {
		Objects.requireNonNull(command, "command");
		try {
            return this.transactions.execute(status -> admitTransaction(command));
        } catch (TikTokAdmissionUnavailable unavailable) {
            return new Rejected(Reason.TIKTOK_ADMISSION_DISABLED);
        } catch (YoutubeAdmissionUnavailable unavailable) {
            return new Rejected(Reason.FEATURE_UNAVAILABLE);
        }
    }

	private Admission admitTransaction(AdmissionCommand command) {
        if(command.caller().resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1)NaverJobEpochFence.shared(jdbc);
		Optional<StoredJob> replayCandidate = storedByRequest(
				command.ownerId(), command.clientRequestId(), false);
		if (replayCandidate.isPresent()) return replay(command, replayCandidate.orElseThrow());

		acquireAdmissionLock();
		purgeExpiredRequestKey(command.ownerId(), command.clientRequestId());
		replayCandidate = storedByRequest(command.ownerId(), command.clientRequestId(), true);
		if (replayCandidate.isPresent()) return replay(command, replayCandidate.orElseThrow());
        String sourcePlatform = sourcePlatform(command);
        boolean tiktok = "TIKTOK".equals(sourcePlatform);
        boolean youtube = "YOUTUBE".equals(sourcePlatform);
        if (!command.sourceContract().jobPlatforms().contains(sourcePlatform))
            return new Rejected(command.operation() == ExtractionJobOperation.RETRY ? Reason.NOT_FOUND : Reason.REQUEST_INVALID);
        if (!tiktok && !command.acceptingNew()) return new Rejected(Reason.FEATURE_UNAVAILABLE);

		acquireEffectiveBindingLocks(command);
		Instant now = databaseNow();
		Effective effective = resolveEffective(command, now);
		if (effective.rejection() != null) return new Rejected(effective.rejection());
        var resultProfile = effective.resultProfile() == null ? command.caller().resultProfile() : effective.resultProfile();
        if (resultProfile == com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2 && !command.acceptingQualityNew())
            return new Rejected(Reason.FEATURE_UNAVAILABLE);
        if (tiktok && (!command.acceptingNew() || !command.acceptingNaverNew() || !tiktokAdmissionEnabled())) {
            return new Rejected(Reason.TIKTOK_ADMISSION_DISABLED);
        }
        if (youtube && (!command.acceptingNaverNew() || !youtubeAdmissionEnabled(command.ownerId(), now))) {
            return new Rejected(Reason.FEATURE_UNAVAILABLE);
        }
		UUID dataEpoch=null;
        if(resultProfile==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1){
            if((!tiktok && !command.acceptingNaverNew())||command.caller().resultProfile()!=resultProfile)return new Rejected(Reason.FEATURE_UNAVAILABLE);
            dataEpoch=naverAuthority.currentEpoch(command.ownerId(),true);
            if(command.parentJobId()!=null&&storedById(command.ownerId(),command.parentJobId(),false).filter(p->dataEpochEquals(p.record(),naverAuthority.currentEpoch(command.ownerId(),true))).isEmpty())return new Rejected(Reason.RETRY_NOT_ALLOWED);
        }
        boolean hybrid = command.operation()==ExtractionJobOperation.RETRY
            ? hybridJob(command.ownerId(),command.parentJobId()) : command.caller().hybridCompletion();
        if(hybrid && (resultProfile!=com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1
                || !automaticSaveAvailable.getAsBoolean() || !ExtractionCompletionReadiness.ready(jdbc)))
            return new Rejected(Reason.FEATURE_UNAVAILABLE);
        var quota = quota(command.ownerId(), now);
        if (quota != Quota.AVAILABLE) return new Rejected(Reason.RATE_LIMITED, quota == Quota.USER);

		UUID jobId = UUID.randomUUID();
		UUID outboxId = UUID.randomUUID();
		String callerKeyId = this.digestKeys.activeKeyId();
		byte[] callerHmac = ExtractionJobRequestDigests.caller(
				this.digestKeys.key(callerKeyId), command.caller().withHybrid(hybrid), command.sourceContract());
		String effectiveKeyId = this.digestKeys.activeKeyId();
		var effectiveTuple = new ExtractionJobRequestDigests.EffectiveInput(
				command.ownerId(), command.clientRequestId(), command.operation(),
				command.parentJobId(), effective.normalizedUrl(), effective.deviceId(),
				effective.deviceGeneration(), effective.grantId(), effective.grantGeneration(), resultProfile, hybrid);
		byte[] effectiveHmac = ExtractionJobRequestDigests.effective(
				this.digestKeys.key(effectiveKeyId), effectiveTuple, youtube ? SocialSourceContract.SOCIAL_V2 : SocialSourceContract.tiktok(tiktok));
		ExtractionDataCipher.Envelope url = this.cipher.encrypt(
				effective.normalizedUrl().getBytes(StandardCharsets.UTF_8),
				ExtractionEnvelopeAad.jobUrl(command.ownerId(), jobId,
						command.operation(), command.clientRequestId(), resultProfile));
		Instant deadline = now.plus(15, ChronoUnit.MINUTES);
		Instant expiresAt = now.plus(24, ChronoUnit.HOURS);
		Instant tombstone = now.plus(48, ChronoUnit.HOURS);

		String originTraceparent = persistableOrigin(com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext.capture(traces));
        int inserted = this.jdbc.sql("""
				insert into pinpop.extraction_jobs (
				  id, owner_id, client_request_id, operation, parent_job_id,
				  caller_hmac_key_id, caller_hmac, effective_hmac_key_id, effective_hmac,
				  frozen_device_id, frozen_device_generation,
				  frozen_grant_id, frozen_grant_generation,
				  status, failure_code, retryable, candidate_count, revision, notification_revision,
				  url_key_id, url_nonce, url_ciphertext,
				  accepted_at, processing_deadline_at, expires_at, tombstone_expires_at,
				  completed_at, dismissed_at, retention_revoked_at,
				  attempt_count, processing_fence, lease_token, lease_until,
				  provider_dispatch_started_at, created_at, updated_at, result_profile, data_epoch, origin_traceparent%s
				) values (
				  :id, :owner_id, :client_request_id, :operation, :parent_job_id,
				  :caller_key_id, :caller_hmac, :effective_key_id, :effective_hmac,
				  :device_id, :device_generation, :grant_id, :grant_generation,
				  'QUEUED', null, false, null, 1, 1,
				  :url_key_id, :url_nonce, :url_ciphertext,
				  :accepted_at, :deadline_at, :expires_at, :tombstone_expires_at,
				  null, null, null, 0, 0, null, null, null, :created_at, :updated_at, :result_profile, :data_epoch, :origin_traceparent%s
				)
				""".formatted("INSTAGRAM".equals(sourcePlatform) ? "" : ", source_platform",
                        "INSTAGRAM".equals(sourcePlatform) ? "" : ", :source_platform")
                .replace(", origin_traceparent", originTraceparent == null ? "" : ", origin_traceparent")
                .replace(", :origin_traceparent", originTraceparent == null ? "" : ", :origin_traceparent")
                .replace(", data_epoch", resultProfile == com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1 ? ", data_epoch" : "")
                .replace(", :data_epoch", resultProfile == com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1 ? ", :data_epoch" : "")
                .replace(", result_profile", resultProfile == com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1 ? "" : ", result_profile")
                .replace(", :result_profile", resultProfile == com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1 ? "" : ", :result_profile"))
				.param("id", jobId)
                .param("result_profile", resultProfile.name()).param("data_epoch",dataEpoch)
                .param("source_platform", sourcePlatform)
                .param("origin_traceparent", originTraceparent, java.sql.Types.VARCHAR)
				.param("owner_id", command.ownerId())
				.param("client_request_id", command.clientRequestId())
				.param("operation", command.operation().name())
				.param("parent_job_id", command.parentJobId())
				.param("caller_key_id", callerKeyId)
				.param("caller_hmac", callerHmac)
				.param("effective_key_id", effectiveKeyId)
				.param("effective_hmac", effectiveHmac)
				.param("device_id", effective.deviceId())
				.param("device_generation", effective.deviceGeneration())
				.param("grant_id", effective.grantId())
				.param("grant_generation", effective.grantGeneration())
				.param("url_key_id", url.keyId())
				.param("url_nonce", url.nonce())
				.param("url_ciphertext", url.ciphertext())
				.param("accepted_at", timestamp(now))
				.param("deadline_at", timestamp(deadline))
				.param("expires_at", timestamp(expiresAt))
				.param("tombstone_expires_at", timestamp(tombstone))
				.param("created_at", timestamp(now))
				.param("updated_at", timestamp(now))
				.update();
		if (inserted != 1) throw new IllegalStateException("extraction job insert failed");
        if(hybrid)jdbc.sql("""
            insert into pinpop.extraction_job_completions(job_id,owner_id,data_epoch,operation_key,hybrid_device,created_at)
            values(:job,:owner,:epoch,:operation,exists(select 1 from pinpop.native_notification_devices
                where id=:device and owner_id=:owner and client_generation=:generation and hybrid_completion),:now)
            """).param("job",jobId).param("owner",command.ownerId()).param("epoch",dataEpoch).param("operation",UUID.randomUUID())
                .param("device",effective.deviceId()).param("generation",effective.deviceGeneration()).param("now",timestamp(now)).update();

		this.jdbc.sql("""
				insert into pinpop.extraction_job_outbox (
				  id, job_id, event_type, due_at, lease_token, lease_until,
				  attempt_count, published_at, cancelled_at, created_at, updated_at
				) values (:id, :job_id, 'RUN', :now, null, null, 0, null, null, :now, :now)
				""")
				.param("id", outboxId).param("job_id", jobId).param("now", timestamp(now))
				.update();
		this.jdbc.sql("""
				insert into pinpop.extraction_job_notifications (
				  job_id, owner_id, notification_revision, kind, read_revision,
				  occurred_at, created_at, expires_at
				) values (:job_id, :owner_id, 1, 'PROCESSING', 0, :now, :now, :expires_at)
				""")
				.param("job_id", jobId).param("owner_id", command.ownerId())
				.param("now", timestamp(now)).param("expires_at", timestamp(expiresAt))
				.update();
		if (!tiktok && effective.deviceId() != null) {
			insertProcessingDelivery(command.ownerId(), jobId, effective.deviceId(),
					effective.deviceGeneration(), now, deadline);
		}
		consumeOwnerQuota(command.ownerId(), now);
		return new Accepted(find(command.ownerId(), jobId).orElseThrow());
	}

	private void insertProcessingDelivery(UUID ownerId, UUID jobId, UUID deviceId,
			long deviceGeneration, Instant now, Instant deadline) {
		UUID deliveryId = UUID.randomUUID();
		byte[] resumeBytes = new byte[32];
		this.random.nextBytes(resumeBytes);
		String resume = Base64.getUrlEncoder().withoutPadding().encodeToString(resumeBytes);
		java.util.Arrays.fill(resumeBytes, (byte) 0);
		String digestKeyId = this.digestKeys.activeKeyId();
		byte[] digest = ExtractionPurposeDigests.hmac(this.digestKeys.key(digestKeyId),
				"pinpop.extraction-push.resume-digest.v1", resume);
		ExtractionDataCipher.Envelope envelope = this.cipher.encrypt(
				resume.getBytes(StandardCharsets.US_ASCII), ExtractionEnvelopeAad.pushResume(
						ownerId, deliveryId, jobId, 1, deviceId, deviceGeneration));
		byte[] collapseBytes = new byte[24];
		this.random.nextBytes(collapseBytes);
		String collapse = Base64.getUrlEncoder().withoutPadding().encodeToString(collapseBytes);
		java.util.Arrays.fill(collapseBytes, (byte) 0);
		this.jdbc.sql("""
				insert into pinpop.extraction_job_push_deliveries (
				 id, job_id, owner_id, notification_revision, device_id, device_generation,
				 event_type, resume_digest_key_id, resume_digest, resume_key_id, resume_nonce,
				 resume_ciphertext, apns_id, collapse_id, status, attempt_count, due_at,
				 lease_token, lease_until, apns_accepted_at, cancelled_at, expires_at,
				 created_at, updated_at
				) values (:id, :job, :owner, 1, :device, :generation,
				 'EXTRACTION_PROCESSING', :digest_key, :digest, :resume_key, :resume_nonce,
				 :resume_ciphertext, :apns_id, :collapse, 'PENDING', 0, :now,
				 null, null, null, null, :expires, :now, :now)
				""").param("id", deliveryId).param("job", jobId).param("owner", ownerId)
				.param("device", deviceId).param("generation", deviceGeneration)
				.param("digest_key", digestKeyId).param("digest", digest)
				.param("resume_key", envelope.keyId()).param("resume_nonce", envelope.nonce())
				.param("resume_ciphertext", envelope.ciphertext()).param("apns_id", UUID.randomUUID())
				.param("collapse", collapse).param("now", timestamp(now))
				.param("expires", timestamp(min(now.plus(5, ChronoUnit.MINUTES), deadline))).update();
	}

	private static Instant min(Instant one, Instant two) { return one.isBefore(two) ? one : two; }

	private Admission replay(AdmissionCommand command, StoredJob stored) {
        if (!command.sourceContract().jobPlatforms().contains(stored.sourcePlatform())
                && command.operation() == ExtractionJobOperation.RETRY)
            return new Rejected(Reason.NOT_FOUND);
        if(command.caller().resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1&&isNaverRetired(command.ownerId(),naverAuthority.currentEpoch(command.ownerId(),false),stored.record().jobId(),command.sourceContract()))return new Rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
		byte[] supplied = ExtractionJobRequestDigests.caller(
				this.digestKeys.key(stored.callerKeyId()), command.operation()==ExtractionJobOperation.RETRY
                    ? command.caller().withHybrid(hybridJob(command.ownerId(),stored.record().jobId())) : command.caller(), command.sourceContract());
		if (!ExtractionJobRequestDigests.constantTimeEquals(stored.callerHmac(), supplied)) {
			return new Rejected(Reason.IDEMPOTENCY_CONFLICT);
		}
		if(stored.resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1&&!stored.record().dataEpoch().equals(naverAuthority.currentEpoch(command.ownerId(),false)))return new Rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
        return new Replay(stored.record());
	}

    private boolean hybridJob(UUID owner,UUID job) {
        return ExtractionCompletionReadiness.installed(jdbc) && Boolean.TRUE.equals(jdbc.sql(
            "select exists(select 1 from pinpop.extraction_job_completions where owner_id=:owner and job_id=:job)")
            .param("owner",owner).param("job",job).query(Boolean.class).single());
    }

	private void acquireEffectiveBindingLocks(AdmissionCommand command) {
		if (command.operation() == ExtractionJobOperation.EXTENSION_CREATE) {
			this.jdbc.sql("""
					select bound_device_id
					from pinpop.native_share_ingestion_grants
					where id = :id and owner_id = :owner
					for update
					""").param("id", command.authenticatedGrantRowId())
					.param("owner", command.ownerId())
					.query((rows, ignored) -> new LockedGrantBinding(
							rows.getObject("bound_device_id", UUID.class)))
					.optional().map(LockedGrantBinding::deviceId)
					.ifPresent(deviceId -> lockDeviceBinding(command.ownerId(), deviceId));
			return;
		}
		if (command.operation() == ExtractionJobOperation.RETRY) {
			storedById(command.ownerId(), command.parentJobId(), true);
		}
		if (command.deviceRegistrationId() != null) {
			lockDeviceBinding(command.ownerId(), command.deviceRegistrationId());
		}
	}

	private void lockDeviceBinding(UUID ownerId, UUID deviceId) {
		this.jdbc.sql("""
				select id from pinpop.native_notification_devices
				where id = :id and owner_id = :owner
				for update
				""").param("id", deviceId).param("owner", ownerId)
				.query((rows, ignored) -> rows.getObject("id", UUID.class)).optional();
	}

	private Effective resolveEffective(AdmissionCommand command, Instant now) {
		com.pinpop.extractionjob.domain.ExtractionResultProfile parentProfile = null;
		String normalized = command.normalizedUrl();
		if (command.operation() == ExtractionJobOperation.EXTENSION_CREATE) {
			Optional<GrantBinding> grant = this.jdbc.sql("""
					select bound_device_id, bound_device_generation
					from pinpop.native_share_ingestion_grants
					where id = :id and owner_id = :owner and issuing_session_id = :session
					  and grant_generation = :generation and scope = 'CREATE_AND_RECEIPT'
					  and revoked_at is null and expires_at > :now
					for update
					""").param("id", command.authenticatedGrantRowId())
					.param("owner", command.ownerId()).param("session", command.sessionId())
					.param("generation", command.authenticatedGrantGeneration())
					.param("now", timestamp(now))
					.query((rows, ignored) -> new GrantBinding(
							rows.getObject("bound_device_id", UUID.class),
							rows.getObject("bound_device_generation", Long.class)))
					.optional();
			if (grant.isEmpty()) return Effective.rejected(Reason.FEATURE_UNAVAILABLE);
			GrantBinding current = grant.orElseThrow();
			if (!Objects.equals(current.deviceId(), command.deviceRegistrationId())
					|| !Objects.equals(current.deviceGeneration(),
							command.authenticatedDeviceGeneration())) {
				return Effective.rejected(Reason.FEATURE_UNAVAILABLE);
			}
			if (current.deviceId() != null && !activeDeviceBinding(command.ownerId(),
					command.sessionId(), current.deviceId(), current.deviceGeneration(), now)) {
				return new Effective(normalized, null, null,
						command.authenticatedGrantRowId(), command.authenticatedGrantGeneration(), null);
			}
			return new Effective(normalized, current.deviceId(), current.deviceGeneration(),
					command.authenticatedGrantRowId(), command.authenticatedGrantGeneration(), null);
		}
		if (command.operation() == ExtractionJobOperation.RETRY) {
            if (command.caller().resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1 && isNaverRetired(command.ownerId(),naverAuthority.currentEpoch(command.ownerId(),false),command.parentJobId(),command.sourceContract())) return Effective.rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
			Optional<StoredJob> parent = storedById(command.ownerId(), command.parentJobId(), true);
			if (parent.isEmpty()) return Effective.rejected(Reason.NOT_FOUND);
			StoredJob value = parent.orElseThrow();
            if (!command.sourceContract().jobPlatforms().contains(value.sourcePlatform())) return Effective.rejected(Reason.NOT_FOUND);
            parentProfile = value.resultProfile();
            if(parentProfile==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1&&!Objects.equals(value.record().dataEpoch(),naverAuthority.currentEpoch(command.ownerId(),false)))return Effective.rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
            if((parentProfile==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1)!=(command.caller().resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1))return Effective.rejected(Reason.NOT_FOUND);
			ExtractionJobRecord projectionSource = value.record();
			if (projectionSource.status() != ExtractionJobStatus.FAILED
					|| projectionSource.failureCode() == null
					|| !(projectionSource.resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1?projectionSource.storedRetryable():projectionSource.failureCode().retryable())) {
				return Effective.rejected(Reason.RETRY_NOT_ALLOWED);
			}
			if (!now.isBefore(projectionSource.expiresAt())) {
				return Effective.rejected(Reason.RETRY_NOT_ALLOWED);
			}
			normalized = decryptUrl(value);
		}
		if (normalized == null || normalized.isEmpty()) {
			return Effective.rejected(Reason.REQUEST_INVALID);
		}
		UUID deviceId = null;
		Long generation = null;
		if (command.deviceRegistrationId() != null) {
			Optional<DeviceBinding> binding = this.jdbc.sql("""
					select id, client_generation, status, expires_at, session_id
					from pinpop.native_notification_devices
					where id = :id and owner_id = :owner_id
					for update
					""")
					.param("id", command.deviceRegistrationId())
					.param("owner_id", command.ownerId())
					.query((rows, rowNumber) -> new DeviceBinding(
							rows.getObject("id", UUID.class), rows.getLong("client_generation"),
							rows.getString("status"), instant(rows, "expires_at"),
							rows.getObject("session_id", UUID.class)))
					.optional();
			if (binding.isEmpty()) return Effective.rejected(Reason.NOT_FOUND);
			DeviceBinding value = binding.orElseThrow();
			if ("ACTIVE".equals(value.status()) && now.isBefore(value.expiresAt())
					&& command.sessionId().equals(value.sessionId())) {
				deviceId = value.id();
				generation = value.generation();
			}
			else if ("ACTIVE".equals(value.status()) && now.isBefore(value.expiresAt())) {
				return Effective.rejected(Reason.NOT_FOUND);
			}
		}
		return new Effective(normalized, deviceId, generation, null, null, null, parentProfile);
	}

	private boolean activeDeviceBinding(UUID ownerId, UUID sessionId, UUID deviceId,
			long generation, Instant now) {
		return this.jdbc.sql("""
				select count(*) from pinpop.native_notification_devices
				where id = :id and owner_id = :owner and session_id = :session
				  and client_generation = :generation and last_operation = 'PUT'
				  and status = 'ACTIVE' and revoked_at is null and expires_at > :now
				""").param("id", deviceId).param("owner", ownerId)
				.param("session", sessionId).param("generation", generation)
				.param("now", timestamp(now)).query(Long.class).single() == 1L;
	}

	private String decryptUrl(StoredJob job) {
		if (job.urlEnvelope() == null) {
			throw new IllegalStateException("job content has expired");
		}
		byte[] bytes = this.cipher.decrypt(job.urlEnvelope(), ExtractionEnvelopeAad.jobUrl(
				job.record().ownerId(), job.record().jobId(), job.operation(), job.clientRequestId(), job.resultProfile()));
		String value = new String(bytes, StandardCharsets.UTF_8);
		java.util.Arrays.fill(bytes, (byte) 0);
		return value;
	}

	private enum Quota { AVAILABLE, USER, CAPACITY }

    private Quota quota(UUID ownerId, Instant now) {
		long ownerActive = count("""
				select count(*) from pinpop.extraction_jobs
				where owner_id = :owner_id and status in ('QUEUED', 'PROCESSING')
				""", ownerId, now);
		long globalActive = this.jdbc.sql("""
				select count(*) from pinpop.extraction_jobs
				where status in ('QUEUED', 'PROCESSING')
				""").query(Long.class).single();
		Instant utcDayStart = now.truncatedTo(java.time.temporal.ChronoUnit.DAYS);
		Instant utcHourStart = now.truncatedTo(java.time.temporal.ChronoUnit.HOURS);
		long ownerHourly = this.jdbc.sql("""
				select count(*) from pinpop.extraction_jobs
				where owner_id = :owner_id
				  and accepted_at >= :utc_hour_start
				  and accepted_at < :utc_hour_end
				""").param("owner_id", ownerId)
				.param("utc_hour_start", timestamp(utcHourStart))
				.param("utc_hour_end", timestamp(utcHourStart.plus(1, ChronoUnit.HOURS)))
				.query(Long.class).single();
		long globalDaily = this.jdbc.sql("""
				select count(*) from pinpop.extraction_jobs
				where accepted_at >= :utc_day_start
				  and accepted_at < :utc_day_end
				""").param("utc_day_start", timestamp(utcDayStart))
				.param("utc_day_end", timestamp(utcDayStart.plus(1, java.time.temporal.ChronoUnit.DAYS)))
				.query(Long.class).single();
		int ownerDaily = this.jdbc.sql("""
				select coalesce((select accepted_count from pinpop.extraction_job_quotas
				where owner_id = :owner_id and utc_date = (:now::timestamptz at time zone 'UTC')::date
				for update), 0)
				""").param("owner_id", ownerId).param("now", timestamp(now))
				.query(Integer.class).single();
		if (!(ownerActive < OWNER_NONTERMINAL_LIMIT && ownerHourly < OWNER_HOURLY_LIMIT
                && ownerDaily < OWNER_DAILY_LIMIT)) return Quota.USER;
        return globalActive < GLOBAL_NONTERMINAL_LIMIT && this.backlog.allows(globalActive)
                && globalDaily < GLOBAL_DAILY_LIMIT ? Quota.AVAILABLE : Quota.CAPACITY;
	}

	private long count(String sql, UUID ownerId, Instant now) {
		return this.jdbc.sql(sql).param("owner_id", ownerId).query(Long.class).single();
	}

	private void consumeOwnerQuota(UUID ownerId, Instant now) {
		this.jdbc.sql("""
				insert into pinpop.extraction_job_quotas (
				  owner_id, utc_date, accepted_count, expires_at, updated_at
				) values (
				  :owner_id, (:now::timestamptz at time zone 'UTC')::date, 1,
				  date_trunc('day', :now::timestamptz) + interval '49 hours', :now
				)
				on conflict (owner_id, utc_date) do update
				set accepted_count = pinpop.extraction_job_quotas.accepted_count + 1,
				    updated_at = excluded.updated_at
				""").param("owner_id", ownerId).param("now", timestamp(now)).update();
	}

	private void acquireAdmissionLock() {
		this.jdbc.sql("select pg_advisory_xact_lock(:first, :second)")
				.param("first", LOCK_FIRST).param("second", LOCK_SECOND)
				.query((rows, rowNumber) -> Boolean.TRUE).single();
	}

	private Instant databaseNow() {
		return this.jdbc.sql("select clock_timestamp()")
				.query((rows, rowNumber) -> instant(rows, 1)).single().truncatedTo(ChronoUnit.MICROS);
	}

	private Optional<StoredJob> storedByRequest(UUID ownerId, UUID requestId, boolean forUpdate) {
		return this.jdbc.sql(selectStored("where owner_id = :owner_id and client_request_id = :request_id"
				+ " and tombstone_expires_at > transaction_timestamp()"
				+ (forUpdate ? " for update" : "")))
				.param("owner_id", ownerId).param("request_id", requestId)
				.query(this::stored).optional();
	}

	private void purgeExpiredRequestKey(UUID ownerId, UUID requestId) {
		this.jdbc.sql("""
				delete from pinpop.extraction_jobs
				where owner_id = :owner_id and client_request_id = :request_id
				  and tombstone_expires_at <= transaction_timestamp()
				""").param("owner_id", ownerId).param("request_id", requestId).update();
	}

	private Optional<StoredJob> storedById(UUID ownerId, UUID jobId, boolean forUpdate) {
		return this.jdbc.sql(selectStored("where id = :id and owner_id = :owner_id"
				+ (forUpdate ? " for update" : "")))
				.param("id", jobId).param("owner_id", ownerId).query(this::stored).optional();
	}

	@Override
	public Optional<ExtractionJobRecord> find(UUID ownerId, UUID jobId) {
		return storedById(ownerId, jobId, false)
				.filter(row -> databaseNow().isBefore(row.record().tombstoneExpiresAt()))
				.map(StoredJob::record);
	}

	@Override
	public Page list(UUID ownerId, int limit, Cursor cursor) {
		String cursorSql = cursor == null ? "" : " and (accepted_at, id) < (:after_at, :after_id)";
		JdbcClient.StatementSpec statement = this.jdbc.sql(selectStored("""
				where owner_id = :owner_id and dismissed_at is null and coalesce(to_jsonb(extraction_jobs)->>'result_profile','LEGACY_V1')<>'NAVER_V1'
				  and tombstone_expires_at > transaction_timestamp()
				""" + cursorSql + " order by accepted_at desc, id desc limit :limit"))
				.param("owner_id", ownerId).param("limit", limit);
		if (cursor != null) statement = statement.param("after_at", timestamp(cursor.createdAt()))
				.param("after_id", cursor.jobId());
		List<ExtractionJobRecord> records = statement.query(this::stored).list().stream()
				.map(StoredJob::record).toList();
		return new Page(records, records.size() == limit);
	}

	@Override
	public Optional<Progress> findProgress(UUID ownerId, UUID jobId) {
		if (!ExtractionProgressReadiness.ready(this.jdbc)) return ExtractionJobStore.super.findProgress(ownerId, jobId);
		// Checkpoint and status come from the same row snapshot; legacy reads never reference V21.
		String sql = selectStored("where id = :id and owner_id = :owner and tombstone_expires_at > clock_timestamp()")
				.replace("select id,", "select progress_stage, id,");
		return this.jdbc.sql(sql).param("id", jobId).param("owner", ownerId).query((rows, number) -> {
			String stage = rows.getString("progress_stage");
			return new Progress(stored(rows, number).record(), stage == null ? null
					: com.pinpop.extractionjob.domain.ExtractionProgressStage.valueOf(stage), true);
		}).optional();
	}

	@Override
	public boolean dismiss(UUID ownerId, UUID jobId, Instant ignored) {
		return this.transactions.execute(status -> this.jdbc.sql("""
				update pinpop.extraction_jobs set dismissed_at = coalesce(dismissed_at, transaction_timestamp())
				where id = :id and owner_id = :owner_id
				  and tombstone_expires_at > transaction_timestamp()
				""").param("id", jobId).param("owner_id", ownerId).update() == 1);
	}

    private boolean tiktokAdmissionEnabled() {
        try {
            return new JdbcTikTokAdmissionState(jdbc).enabledForAdmission();
        } catch (DataAccessException unavailable) {
            throw new TikTokAdmissionUnavailable();
        }
    }

    private static final class TikTokAdmissionUnavailable extends RuntimeException {}

    private static final class YoutubeAdmissionUnavailable extends RuntimeException {}

    private boolean youtubeAdmissionEnabled(UUID owner, Instant now) {
        var policy = youtubePolicy.get();
        if (policy == null || !policy.ready() || !policy.permits(owner, now)) return false;
        try {
            return new JdbcYoutubeAdmissionState(jdbc).enabledForAdmission();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            throw new YoutubeAdmissionUnavailable();
        }
    }

    private String sourcePlatform(AdmissionCommand command) {
        if (command.operation() == ExtractionJobOperation.RETRY) {
            return storedById(command.ownerId(), command.parentJobId(), false)
                    .map(StoredJob::sourcePlatform).orElse("INSTAGRAM");
        }
        if (YoutubeVideoUrl.parseCanonical(command.normalizedUrl()).isPresent()) return "YOUTUBE";
        return TikTokPostUrl.parse(command.normalizedUrl()).isPresent() ? "TIKTOK" : "INSTAGRAM";
    }


    private static final String READER_SOURCES =
            " and coalesce(to_jsonb(extraction_jobs)->>'source_platform', 'INSTAGRAM') in (:source_platforms)";

    private static boolean dataEpochEquals(ExtractionJobRecord record,UUID epoch){return record.resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1&&epoch.equals(record.dataEpoch());}
    @Override public boolean isNaverRetired(UUID owner, UUID epoch, UUID job) { return isNaverRetired(owner,epoch,job,false); }
    @Override public boolean isNaverRetired(UUID owner, UUID epoch, UUID job, boolean includeTikTok) {
        return isNaverRetired(owner, epoch, job, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public boolean isNaverRetired(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        return NaverJobRetirements.contains(jdbc, owner, epoch, job, contract);
    }
    @Override public void requireNaverReader(UUID owner, UUID epoch, UUID job) { requireNaverReader(owner, epoch, job, false); }
    @Override public void requireNaverReader(UUID owner, UUID epoch, UUID job, boolean includeTikTok) {
        requireNaverReader(owner, epoch, job, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public void requireNaverReader(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        NaverStoredResultRights.require(jdbc, naverAuthority, owner, epoch, job, contract);
    }
    @Override public Optional<ExtractionJobRecord> findNaver(UUID owner,UUID epoch,UUID job){ return findNaver(owner, epoch, job, false); }
    @Override
    public boolean hasInstagramAgeRestriction(UUID owner, UUID epoch, UUID jobId, long revision) {
        return InstagramRestrictionSchema.installed(jdbc) && jdbc.sql("""
                select exists(select 1 from pinpop.extraction_job_instagram_age_restrictions m
                    join pinpop.extraction_jobs j on (j.id,j.owner_id,j.data_epoch)=(m.job_id,m.owner_id,m.data_epoch)
                    join pinpop.place_runtime_state s on s.singleton and s.epoch=j.data_epoch
                    where j.id=:job and j.owner_id=:owner and j.data_epoch=:epoch and j.revision=:revision
                      and j.result_profile='NAVER_V1' and j.source_platform='INSTAGRAM'
                      and j.status='FAILED' and j.failure_code='SOURCE_UNAVAILABLE' and not j.retryable
                      and j.expires_at>clock_timestamp() and j.retention_revoked_at is null and j.tombstoned_at is null)
                """).param("job",jobId).param("owner",owner).param("epoch",epoch).param("revision",revision)
                .query(Boolean.class).single();
    }

    @Override public Optional<ExtractionJobRecord> findNaver(UUID owner,UUID epoch,UUID job, boolean includeTikTok) {
        return findNaver(owner, epoch, job, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Optional<ExtractionJobRecord> findNaver(UUID owner,UUID epoch,UUID job, SocialSourceContract contract) {return jdbc.sql(selectStored("where id=:job and owner_id=:owner and result_profile='NAVER_V1' and data_epoch=:epoch and tombstone_expires_at>clock_timestamp()" + READER_SOURCES))
            .param("job",job).param("owner",owner).param("epoch",epoch).param("source_platforms", contract.jobPlatforms()).query(this::stored).optional().map(StoredJob::record);}
    @Override public Optional<Progress> findNaverProgress(UUID owner,UUID epoch,UUID job){ return findNaverProgress(owner, epoch, job, false); }
    @Override public Optional<Progress> findNaverProgress(UUID owner,UUID epoch,UUID job, boolean includeTikTok) {
        return findNaverProgress(owner, epoch, job, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Optional<Progress> findNaverProgress(UUID owner,UUID epoch,UUID job, SocialSourceContract contract) {
        String sql=selectStored("where id=:job and owner_id=:owner and result_profile='NAVER_V1' and data_epoch=:epoch and tombstone_expires_at>clock_timestamp()" + READER_SOURCES).replace("select id,","select progress_stage,id,");
        return jdbc.sql(sql).param("job",job).param("owner",owner).param("epoch",epoch).param("source_platforms", contract.jobPlatforms()).query((row,n)->new Progress(stored(row,n).record(),row.getString("progress_stage")==null?null:com.pinpop.extractionjob.domain.ExtractionProgressStage.valueOf(row.getString("progress_stage")),true)).optional();
    }
    @Override public Page listNaver(UUID owner,UUID epoch,int limit,Cursor cursor){ return listNaver(owner, epoch, limit, cursor, false); }
    @Override public Page listNaver(UUID owner,UUID epoch,int limit,Cursor cursor, boolean includeTikTok) {
        return listNaver(owner, epoch, limit, cursor, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Page listNaver(UUID owner,UUID epoch,int limit,Cursor cursor, SocialSourceContract contract) {
        var query=jdbc.sql(selectStored("where owner_id=:owner and result_profile='NAVER_V1' and data_epoch=:epoch and dismissed_at is null and tombstone_expires_at>clock_timestamp()"+ READER_SOURCES+(cursor==null?"":" and (accepted_at,id)<(:after,:after_id)")+" order by accepted_at desc,id desc limit :limit"))
                .param("owner",owner).param("epoch",epoch).param("source_platforms", contract.jobPlatforms()).param("limit",limit);
        if(cursor!=null)query.param("after",timestamp(cursor.createdAt())).param("after_id",cursor.jobId());
        var rows=query.query(this::stored).list().stream().map(StoredJob::record).toList();return new Page(rows,rows.size()==limit);
    }
    @Override public boolean dismissNaver(UUID owner,UUID epoch,UUID job,Instant ignored){ return dismissNaver(owner, epoch, job, ignored, false); }
    @Override public boolean dismissNaver(UUID owner,UUID epoch,UUID job,Instant ignored, boolean includeTikTok) {
        return dismissNaver(owner, epoch, job, ignored, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public boolean dismissNaver(UUID owner,UUID epoch,UUID job,Instant ignored, SocialSourceContract contract) {return transactions.execute(status->{
        NaverJobEpochFence.shared(jdbc);naverAuthority.requireMetadata(owner,epoch);
        if(NaverJobRetirements.contains(jdbc,owner,epoch,job,contract))return false;
        NaverStoredResultRights.require(jdbc,naverAuthority,owner,epoch,job,contract);
        return jdbc.sql("update pinpop.extraction_jobs set dismissed_at=coalesce(dismissed_at,clock_timestamp()) where id=:job and owner_id=:owner and result_profile='NAVER_V1' and data_epoch=:epoch and tombstone_expires_at>clock_timestamp()" + READER_SOURCES)
            .param("job",job).param("owner",owner).param("epoch",epoch).param("source_platforms", contract.jobPlatforms()).update()==1;
    });}

	private static String selectStored(String tail) {
		return """
				select id, owner_id, client_request_id, operation,
				       caller_hmac_key_id, caller_hmac,
				       status, revision, notification_revision, accepted_at,
				       processing_deadline_at, expires_at, tombstone_expires_at,
				       completed_at, failure_code, retryable, candidate_count,
			       dismissed_at, retention_revoked_at, tombstoned_at,
				       url_key_id, url_nonce, url_ciphertext, coalesce(to_jsonb(extraction_jobs)->>'result_profile', 'LEGACY_V1') as result_profile, nullif(to_jsonb(extraction_jobs)->>'data_epoch','')::uuid as data_epoch,
                    to_jsonb(extraction_jobs)->>'failure_diagnostic_stage' as diagnostic_stage,to_jsonb(extraction_jobs)->>'failure_diagnostic_code' as diagnostic_code,
                    (to_jsonb(extraction_jobs)->>'failure_diagnostic_retryable')::boolean as diagnostic_retryable,
                    coalesce(to_jsonb(extraction_jobs)->>'source_platform', 'INSTAGRAM') as source_platform
				from pinpop.extraction_jobs
				""" + tail;
	}

	private StoredJob stored(ResultSet rows, int rowNumber) throws SQLException {
		String failure = rows.getString("failure_code");
		Integer count = rows.getObject("candidate_count", Integer.class);
		String storedStatus = rows.getString("status");
		// A V11 content-free tombstone has no business status. QUEUED is only an
		// internal constructor placeholder: every tombstone is already past expiresAt,
		// so the public clock projection below is unconditionally EXPIRED.
		ExtractionJobStatus status = storedStatus == null
				? ExtractionJobStatus.QUEUED : ExtractionJobStatus.valueOf(storedStatus);
		ExtractionJobRecord record = new ExtractionJobRecord(
				rows.getObject("id", UUID.class), rows.getObject("owner_id", UUID.class),
				status, rows.getLong("revision"),
				rows.getInt("notification_revision"), instant(rows, "accepted_at"),
				instant(rows, "processing_deadline_at"), instant(rows, "expires_at"),
				instant(rows, "tombstone_expires_at"), instant(rows, "completed_at"),
				failure == null ? null : ExtractionJobFailureCode.valueOf(failure), count,
				instant(rows, "dismissed_at"), instant(rows, "retention_revoked_at"),
				instant(rows, "tombstoned_at") != null,com.pinpop.extractionjob.domain.ExtractionResultProfile.valueOf(rows.getString("result_profile")),rows.getObject("data_epoch",UUID.class),rows.getBoolean("retryable"),
                com.pinpop.extractionjob.domain.NaverFailureDiagnostic.stored(rows.getString("diagnostic_stage"),rows.getString("diagnostic_code"),rows.getObject("diagnostic_retryable",Boolean.class)));
		String urlKeyId = rows.getString("url_key_id");
		String operation = rows.getString("operation");
		return new StoredJob(record, rows.getObject("client_request_id", UUID.class),
				operation == null ? null : ExtractionJobOperation.valueOf(operation),
				rows.getString("caller_hmac_key_id"), rows.getBytes("caller_hmac"),
				urlKeyId == null ? null : new ExtractionDataCipher.Envelope(urlKeyId,
						rows.getBytes("url_nonce"), rows.getBytes("url_ciphertext")),
                com.pinpop.extractionjob.domain.ExtractionResultProfile.valueOf(rows.getString("result_profile")),
                rows.getString("source_platform"));
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static Instant instant(ResultSet rows, int column) throws SQLException {
		return rows.getObject(column, OffsetDateTime.class).toInstant();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value == null ? null : value.atOffset(ZoneOffset.UTC);
	}

	private record StoredJob(ExtractionJobRecord record, UUID clientRequestId,
			ExtractionJobOperation operation, String callerKeyId, byte[] callerHmac,
			ExtractionDataCipher.Envelope urlEnvelope, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile, String sourcePlatform) {
	}

	private record Effective(String normalizedUrl, UUID deviceId, Long deviceGeneration,
			UUID grantId, Long grantGeneration, Reason rejection, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile) {
        Effective(String normalizedUrl, UUID deviceId, Long deviceGeneration, UUID grantId, Long grantGeneration, Reason rejection) { this(normalizedUrl, deviceId, deviceGeneration, grantId, grantGeneration, rejection, null); }
		static Effective rejected(Reason reason) {
			return new Effective(null, null, null, null, null, reason);
		}
	}

	private record DeviceBinding(UUID id, long generation, String status,
			Instant expiresAt, UUID sessionId) {
	}

	private record GrantBinding(UUID deviceId, Long deviceGeneration) {
	}

	private record LockedGrantBinding(UUID deviceId) {
	}
    // Older supported local schemas have no telemetry column. Never attempt a failing INSERT
    // and retry inside the business transaction. Deployments still migrate before app rollout.
    private Boolean traceOriginColumn;
    private synchronized String persistableOrigin(String captured) {
        if (captured == null) return null;
        if (traceOriginColumn == null) {
            traceOriginColumn = jdbc.sql("""
                select exists(select 1 from pg_catalog.pg_attribute
                  where attrelid = 'pinpop.extraction_jobs'::regclass
                    and attname = 'origin_traceparent' and attnum > 0 and not attisdropped)
                """).query(Boolean.class).single();
        }
        return traceOriginColumn ? captured : null;
    }
}
