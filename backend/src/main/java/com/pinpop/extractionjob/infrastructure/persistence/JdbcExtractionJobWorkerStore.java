package com.pinpop.extractionjob.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOutboxStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.domain.CanonicalSlotFrame;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionPurposeDigests;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** V11 lease/fence/result/notification implementation; provider calls never run in its transactions. */
public final class JdbcExtractionJobWorkerStore
		implements ExtractionJobWorkerStore, ExtractionJobOutboxStore {

	private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
	private static final int MAX_RESULT_BYTES = 131_072;
	private static final int SWEEP_LIMIT = 100;

    private com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort autoSave=com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort.unavailable();
    public JdbcExtractionJobWorkerStore withAutoSave(com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort port){autoSave=Objects.requireNonNull(port);return this;}

	private final JdbcClient jdbc;
	private final TransactionTemplate transactions;
	private final ExtractionDataCipher cipher;
	private final ExtractionDigestKeys digestKeys;
	private final ObjectMapper mapper;
	private final boolean retentionAuthorized;
	private final BooleanSupplier providerBudget;
    private boolean tiktokSupported;
    private boolean youtubeSupported;

    public JdbcExtractionJobWorkerStore withYoutubeSupport(boolean supported) {
        this.youtubeSupported = supported;
        return this;
    }

    private List<String> workerPlatforms() {
        var platforms = new java.util.ArrayList<String>(3);
        platforms.add("INSTAGRAM");
        if (tiktokSupported) platforms.add("TIKTOK");
        if (youtubeSupported) platforms.add("YOUTUBE");
        return platforms;
    }

    public JdbcExtractionJobWorkerStore withTikTokSupport(boolean supported) {
        this.tiktokSupported = supported;
        return this;
    }

    private BooleanSupplier naverBudget=()->false;
    public JdbcExtractionJobWorkerStore withNaverBudget(BooleanSupplier value){naverBudget=Objects.requireNonNull(value);return this;}
    private BooleanSupplier youtubeBudget = () -> false;
    public JdbcExtractionJobWorkerStore withYoutubeBudget(BooleanSupplier value) {
        youtubeBudget = Objects.requireNonNull(value);
        return this;
    }
	private final SecureRandom random = new SecureRandom();
	private com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverAuthority=com.pinpop.extractionjob.application.port.out.NaverResultAuthority.unavailable();
    public JdbcExtractionJobWorkerStore withNaverAuthority(com.pinpop.extractionjob.application.port.out.NaverResultAuthority value){naverAuthority=Objects.requireNonNull(value);return this;}

    private ExtractionJobObservation observation = ExtractionJobObservation.noOp();

	public JdbcExtractionJobWorkerStore withObservation(ExtractionJobObservation observation) {
		this.observation = Objects.requireNonNull(observation);
		return this;
	}

	public JdbcExtractionJobWorkerStore(
			JdbcClient jdbc,
			TransactionTemplate transactions,
			ExtractionDataCipher cipher,
			ExtractionDigestKeys digestKeys,
			ObjectMapper mapper,
			boolean retentionAuthorized) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.cipher = Objects.requireNonNull(cipher, "cipher");
		this.digestKeys = Objects.requireNonNull(digestKeys, "digestKeys");
		this.mapper = Objects.requireNonNull(mapper, "mapper");
		this.retentionAuthorized = retentionAuthorized;
		this.providerBudget = null;
	}

	public JdbcExtractionJobWorkerStore(JdbcClient jdbc, TransactionTemplate transactions,
			ExtractionDataCipher cipher, ExtractionDigestKeys digestKeys, ObjectMapper mapper,
			boolean retentionAuthorized, BooleanSupplier providerBudget) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.cipher = Objects.requireNonNull(cipher, "cipher");
		this.digestKeys = Objects.requireNonNull(digestKeys, "digestKeys");
		this.mapper = Objects.requireNonNull(mapper, "mapper");
		this.retentionAuthorized = retentionAuthorized;
		this.providerBudget = Objects.requireNonNull(providerBudget, "providerBudget");
	}

    @Override
    public Eligibility eligibility(UUID jobId) {
        return this.jdbc.sql("""
            select status, processing_deadline_at, provider_dispatch_started_at, lease_until, attempt_count,
                coalesce(to_jsonb(extraction_jobs)->>'result_profile', 'LEGACY_V1') as result_profile,
                coalesce(to_jsonb(extraction_jobs)->>'source_platform', 'INSTAGRAM') as source_platform,
                clock_timestamp() as checked_at from pinpop.extraction_jobs where id=:id
              and coalesce(to_jsonb(extraction_jobs)->>'source_platform', 'INSTAGRAM') in (:platforms)
            """).param("id",jobId).param("platforms", workerPlatforms()).query((rs,n) -> {
                Instant now=rs.getTimestamp("checked_at").toInstant();
                Instant deadline=rs.getTimestamp("processing_deadline_at").toInstant();
                String state=rs.getString("status");
                String platform = rs.getString("source_platform");
                var profile=com.pinpop.extractionjob.domain.ExtractionResultProfile.valueOf(rs.getString("result_profile"));
                if (!("QUEUED".equals(state) || "PROCESSING".equals(state)))
                    return new Eligibility(EligibilityKind.IGNORE,deadline,profile,platform);
                var lease=rs.getTimestamp("lease_until");
                if ("PROCESSING".equals(state) && lease!=null && lease.toInstant().isAfter(now))
                    return new Eligibility(EligibilityKind.DEFER,deadline,profile,platform);
                if (!this.retentionAuthorized || !deadline.isAfter(now.plusSeconds(120))
                        || rs.getTimestamp("provider_dispatch_started_at")!=null || rs.getInt("attempt_count")>=3)
                    return new Eligibility(EligibilityKind.RECONCILE,deadline,profile,platform);
                return new Eligibility(EligibilityKind.ELIGIBLE,deadline,profile,platform);
            }).optional().orElse(new Eligibility(EligibilityKind.IGNORE,null));
    }

	@Override
	public Claim claim(UUID jobId) {
		Objects.requireNonNull(jobId, "jobId");
		return Objects.requireNonNull(this.transactions.execute(ignored -> claimTransaction(jobId)));
	}

	@Override
	public boolean recordProgress(ExtractionJobWorkerStore.Lease lease,
			com.pinpop.extractionjob.domain.ExtractionProgressStage stage) {
		if (!this.retentionAuthorized) return false;
		var observation = new TransactionTemplate(this.transactions.getTransactionManager());
		observation.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		observation.setTimeout(1);
		try {
			return Boolean.TRUE.equals(observation.execute(ignored -> {
				this.jdbc.sql("select set_config('statement_timeout', '250ms', true), set_config('lock_timeout', '200ms', true)")
						.query((row, number) -> true).single();
				if (!ExtractionProgressReadiness.ready(this.jdbc)) return false;
				return this.jdbc.sql("""
						update pinpop.extraction_jobs set progress_stage = :stage
						where id = :id and owner_id = :owner and status = 'PROCESSING'
						  and processing_fence = :fence and lease_token = :token
						  and lease_until > clock_timestamp() and processing_deadline_at > clock_timestamp()
						  and expires_at > clock_timestamp() and retention_revoked_at is null and tombstoned_at is null
						  and provider_dispatch_started_at is not null
						  and coalesce(array_position(array['COLLECTING_SOURCE','ORGANIZING_PLACES','CHECKING_LOCATIONS'], progress_stage), 0) < :rank
						""").param("stage", stage.name()).param("rank", stage.ordinal() + 1)
						.param("id", lease.jobId()).param("owner", lease.ownerId())
						.param("fence", lease.processingFence()).param("token", lease.leaseToken()).update() == 1;
			}));
		} catch (RuntimeException failed) {
			org.slf4j.LoggerFactory.getLogger(JdbcExtractionJobWorkerStore.class)
					.warn("extraction_progress_observation outcome=FAILED");
			return false;
		}
	}

	@Override
	public List<ExtractionJobOutboxStore.Lease> claim(int limit) {
		if (limit < 1 || limit > 50) throw new IllegalArgumentException("outbox limit must be 1..50");
		return Objects.requireNonNull(this.transactions.execute(status -> {
			Instant now = databaseNow();
			List<UUID> ids = this.jdbc.sql("""
					select o.id from pinpop.extraction_job_outbox o
					join pinpop.extraction_jobs j on j.id = o.job_id
					where o.published_at is null and o.cancelled_at is null and o.due_at <= :now
					  and (o.lease_until is null or o.lease_until <= :now)
					  and j.status in ('QUEUED', 'PROCESSING')
                      and coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') in (:platforms)
					  and j.processing_deadline_at > :now
					order by o.due_at, o.id for update of o skip locked limit :limit
					""").param("now", timestamp(now)).param("limit", limit).param("platforms", workerPlatforms())
					.query(UUID.class).list();
			return ids.stream().map(id -> {
				UUID token = UUID.randomUUID();
				return this.jdbc.sql("""
						update pinpop.extraction_job_outbox o
						set lease_token = :token, lease_until = :until,
						    attempt_count = o.attempt_count + 1, updated_at = :now
                        from pinpop.extraction_jobs j where o.id = :id and j.id = o.job_id
                        returning o.job_id, o.attempt_count, to_jsonb(j)->>'origin_traceparent' as origin_traceparent
						""").param("token", token)
						.param("until", timestamp(now.plusSeconds(30)))
						.param("now", timestamp(now)).param("id", id)
						.query((rows, number) -> new ExtractionJobOutboxStore.Lease(
								id, rows.getObject("job_id", UUID.class), token,
								rows.getInt("attempt_count"), rows.getString("origin_traceparent"))).single();
			}).toList();
		}));
	}

	@Override
	public void published(ExtractionJobOutboxStore.Lease lease) {
		this.transactions.executeWithoutResult(ignored -> this.jdbc.sql("""
				update pinpop.extraction_job_outbox
				set published_at = transaction_timestamp(), lease_token = null,
				    lease_until = null, updated_at = transaction_timestamp()
				where id = :id and lease_token = :token and published_at is null
				  and cancelled_at is null
				""").param("id", lease.eventId()).param("token", lease.leaseToken()).update());
	}

	@Override
	public boolean canPublish(ExtractionJobOutboxStore.Lease lease,
			java.time.Duration requiredRemaining) {
		if (requiredRemaining == null || requiredRemaining.isNegative()) {
			throw new IllegalArgumentException("requiredRemaining must be non-negative");
		}
		return Boolean.TRUE.equals(this.transactions.execute(ignored -> this.jdbc.sql("""
				select count(*) = 1
				from pinpop.extraction_job_outbox o
				join pinpop.extraction_jobs j on j.id = o.job_id
				where o.id = :id and o.job_id = :job and o.lease_token = :token
				  and o.published_at is null and o.cancelled_at is null
				  and o.lease_until > clock_timestamp() + (:millis * interval '1 millisecond')
				  and j.status in ('QUEUED', 'PROCESSING')
                      and coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') in (:platforms)
				  and j.processing_deadline_at >
				      clock_timestamp() + (:millis * interval '1 millisecond')
				""").param("id", lease.eventId()).param("job", lease.jobId())
				.param("token", lease.leaseToken())
				.param("millis", requiredRemaining.toMillis()).param("platforms", workerPlatforms())
				.query(Boolean.class).single()));
	}

	@Override
	public void retry(ExtractionJobOutboxStore.Lease lease, Instant dueAt) {
		this.transactions.executeWithoutResult(ignored -> this.jdbc.sql("""
				update pinpop.extraction_job_outbox set due_at = :due, lease_token = null,
				    lease_until = null, updated_at = transaction_timestamp()
				where id = :id and lease_token = :token and published_at is null
				  and cancelled_at is null
				""").param("due", timestamp(dueAt)).param("id", lease.eventId())
				.param("token", lease.leaseToken()).update());
	}

	private Claim claimTransaction(UUID jobId) {
        NaverJobEpochFence.shared(this.jdbc);
        NativeExtractionCoordinationLocks.device(this.jdbc);
        var owner=this.jdbc.sql("select owner_id from pinpop.extraction_jobs where id=:job"
                + " and coalesce(to_jsonb(extraction_jobs)->>'source_platform', 'INSTAGRAM') in (:platforms)")
            .param("platforms", workerPlatforms()).param("job",jobId).query(UUID.class).optional();
        if(owner.isEmpty() || !lockFailureOwner(owner.orElseThrow()))return new Ignore();
		Optional<JobRow> selected = this.jdbc.sql("""
				select id, owner_id, client_request_id, operation, parent_job_id,
				       effective_hmac_key_id, effective_hmac,
				       frozen_device_id, frozen_device_generation,
				       frozen_grant_id, frozen_grant_generation,
				       status, attempt_count, accepted_at,
				       processing_fence, processing_deadline_at, expires_at,
				       provider_dispatch_started_at, lease_until,
				       url_key_id, url_nonce, url_ciphertext, coalesce(to_jsonb(extraction_jobs)->>'result_profile', 'LEGACY_V1') as result_profile, nullif(to_jsonb(extraction_jobs)->>'data_epoch','')::uuid as data_epoch,
                       coalesce(to_jsonb(extraction_jobs)->>'source_platform', 'INSTAGRAM') as source_platform
                from pinpop.extraction_jobs where id = :id for update
				""").param("id", jobId).query(this::job).optional();
		if (selected.isEmpty()) return new Ignore();
		JobRow row = selected.orElseThrow();
        if(row.resultProfile()==ExtractionResultProfile.NAVER_V1&&!Objects.equals(row.dataEpoch(),naverAuthority.currentEpoch(row.ownerId(),true)))return new Ignore();
		Instant now = databaseNow();
		if (!this.retentionAuthorized) {
			terminalFailure(row.id(), ExtractionJobFailureCode.RETENTION_NOT_AUTHORIZED, false, now);
			return new Ignore();
		}
		if (!("QUEUED".equals(row.status()) || "PROCESSING".equals(row.status()))) {
			return new Ignore();
		}
		if (!now.isBefore(row.processingDeadlineAt())) {
			terminalFailure(row.id(), ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED,
					!row.youtube() || row.providerDispatchStartedAt() == null, now);
			return new Ignore();
		}
		if ("PROCESSING".equals(row.status()) && row.leaseUntil() != null
				&& now.isBefore(row.leaseUntil())) {
			return new Defer();
		}
		if (row.providerDispatchStartedAt() != null) {
			terminalFailure(row.id(), ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, !row.youtube(), now);
			return new Ignore();
		}
		if (row.attemptCount() >= 3) {
			terminalFailure(row.id(), ExtractionJobFailureCode.INFRASTRUCTURE_UNAVAILABLE, true, now);
			return new Ignore();
		}
        if (row.youtube() && this.jdbc.sql("""
                select exists(select 1 from pinpop.extraction_jobs
                  where source_platform = 'YOUTUBE' and status = 'PROCESSING'
                    and provider_dispatch_started_at is not null and lease_until > :now)
                """).param("now", timestamp(now)).query(Boolean.class).single()) {
            // A prior replica's server session may disappear before its provider request finishes.
            return new Defer();
        }
		long fence = Math.addExact(row.processingFence(), 1);
		if (fence > MAX_SAFE_INTEGER) {
			terminalFailure(row.id(), ExtractionJobFailureCode.RESULT_INVALID, false, now);
			return new Ignore();
		}
		UUID lease = UUID.randomUUID();
		Instant leaseUntil = min(now.plus(150, ChronoUnit.SECONDS), row.processingDeadlineAt());
		int updated = this.jdbc.sql("""
				update pinpop.extraction_jobs
				set status = 'PROCESSING', revision = revision + 1,
				    attempt_count = attempt_count + 1, processing_fence = :fence,
				    lease_token = :lease, lease_until = :lease_until, updated_at = :now
				where id = :id and processing_fence = :old_fence
				  and status in ('QUEUED', 'PROCESSING')
				""").param("fence", fence).param("lease", lease)
				.param("lease_until", timestamp(leaseUntil)).param("now", timestamp(now))
				.param("id", row.id()).param("old_fence", row.processingFence()).update();
		if (updated != 1) return new Ignore();
		String normalizedUrl;
		try {
			normalizedUrl = decryptUrl(row);
			byte[] expected = ExtractionJobRequestDigests.effective(
					this.digestKeys.key(row.effectiveHmacKeyId()),
					new ExtractionJobRequestDigests.EffectiveInput(
							row.ownerId(), row.clientRequestId(), row.operation(), row.parentJobId(),
							normalizedUrl, row.frozenDeviceId(), row.frozenDeviceGeneration(),
							row.frozenGrantId(), row.frozenGrantGeneration(), row.resultProfile(),
                            row.resultProfile()==ExtractionResultProfile.NAVER_V1 && ExtractionCompletionReadiness.installed(jdbc)
                                && jdbc.sql("select exists(select 1 from pinpop.extraction_job_completions where job_id=:job and owner_id=:owner)")
                                    .param("job",row.id()).param("owner",row.ownerId()).query(Boolean.class).single()), row.youtube() ? SocialSourceContract.SOCIAL_V2 : SocialSourceContract.tiktok(row.tiktok()));
			if (!ExtractionJobRequestDigests.constantTimeEquals(row.effectiveHmac(), expected)) {
				throw new IllegalStateException("effective input digest mismatch");
			}
		}
		catch (RuntimeException rejectedEnvelope) {
			terminalFailure(row.id(), ExtractionJobFailureCode.RESULT_INVALID, false, now);
			return new Ignore();
		}
		return new Execute(new ExtractionJobWorkerStore.Lease(
				row.id(), row.ownerId(), normalizedUrl, fence, lease,
				row.processingDeadlineAt(), row.expiresAt(), row.resultProfile(), row.acceptedAt(), now,
                row.dataEpoch(), row.operation(), leaseUntil, row.sourcePlatform()));
	}

    @Override
    public boolean currentForInstagramOcr(ExtractionJobWorkerStore.Lease lease) {
        return "INSTAGRAM".equals(lease.sourcePlatform()) && (lease.operation() == ExtractionJobOperation.EXTENSION_CREATE
                || lease.operation() == ExtractionJobOperation.HOST_CREATE) && currentNaverLease(lease);
    }

    @Override
    public boolean currentForTikTok(ExtractionJobWorkerStore.Lease lease) {
        return tiktokSupported && lease.tiktok() && currentNaverLease(lease);
    }

    @Override
    public boolean currentForYoutube(ExtractionJobWorkerStore.Lease lease) {
        return youtubeSupported && lease.youtube() && currentNaverLease(lease);
    }

    private boolean currentNaverLease(ExtractionJobWorkerStore.Lease lease) {
        if (!this.retentionAuthorized || lease.dataEpoch() == null || lease.operation() == null
                || lease.resultProfile() != ExtractionResultProfile.NAVER_V1) return false;
        Instant limit = lease.processingDeadlineAt();
        if (lease.leaseUntil() != null && lease.leaseUntil().isBefore(limit)) limit = lease.leaseUntil();
        final Instant deadline = limit;
        if (java.time.Duration.between(Instant.now(), deadline).toMillis() < 1) return false;
        var probe = new TransactionTemplate(this.transactions.getTransactionManager());
        probe.setReadOnly(true);
        probe.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        probe.setTimeout(1);
        try {
            return Boolean.TRUE.equals(probe.execute(ignored -> {
                long millis = Math.min(250, java.time.Duration.between(Instant.now(), deadline).toMillis());
                if (millis < 1) return false; // PostgreSQL timeout 0 disables the bound.
                this.jdbc.sql("select set_config('statement_timeout',:bound,true),set_config('lock_timeout',:bound,true)")
                        .param("bound", millis + "ms").query().singleRow();
                if (!lease.dataEpoch().equals(naverAuthority.currentEpoch(lease.ownerId(), true))) return false;
                return this.jdbc.sql("""
                        select exists(select 1 from pinpop.extraction_jobs
                        where id = :id and owner_id = :owner and status = 'PROCESSING'
                          and exists(select 1 from pinpop.auth_users u where u.id=:owner and u.status='ACTIVE')
                          and exists(select 1 from pinpop.place_runtime_state s where s.singleton
                            and s.epoch=:epoch and s.contract_profile='NAVER_V1' and s.producer_enabled)
                          and result_profile = 'NAVER_V1' and data_epoch = :epoch and operation = :operation
                          and coalesce(to_jsonb(extraction_jobs)->>'source_platform','INSTAGRAM') = :platform
                          and processing_fence = :fence and lease_token = :token
                          and lease_until > clock_timestamp() and processing_deadline_at > clock_timestamp()
                          and expires_at > clock_timestamp() and retention_revoked_at is null and tombstoned_at is null
                          and provider_dispatch_started_at is not null)
                        """).param("id", lease.jobId()).param("owner", lease.ownerId())
                        .param("epoch", lease.dataEpoch()).param("operation", lease.operation().name())
                        .param("platform", lease.sourcePlatform())
                        .param("fence", lease.processingFence()).param("token", lease.leaseToken())
                        .query(Boolean.class).single();
            }));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

	@Override
	public boolean markProviderDispatchStarted(ExtractionJobWorkerStore.Lease lease) {
		return admitProviderDispatch(lease) == DispatchAdmission.STARTED;
	}

	@Override
	public DispatchAdmission admitProviderDispatch(ExtractionJobWorkerStore.Lease lease) {
		return Objects.requireNonNull(this.transactions.execute(status -> {
            if(lease.resultProfile()==ExtractionResultProfile.NAVER_V1)NaverJobEpochFence.shared(jdbc);
            NativeExtractionCoordinationLocks.device(this.jdbc);
			if (!this.retentionAuthorized) {
				return DispatchAdmission.STALE;
			}
            if(!lockFailureOwner(lease.ownerId()))return DispatchAdmission.STALE;
			boolean current = this.jdbc.sql("""
					select id from pinpop.extraction_jobs
					where id = :id and owner_id = :owner and status = 'PROCESSING'
					  and processing_fence = :fence and lease_token = :lease
					  and provider_dispatch_started_at is null
					  and retention_revoked_at is null
					  and lease_until >= clock_timestamp() + interval '120 seconds'
					  and processing_deadline_at >= clock_timestamp() + interval '120 seconds'
					for update
					""").param("id", lease.jobId()).param("owner", lease.ownerId())
					.param("fence", lease.processingFence()).param("lease", lease.leaseToken())
					.query(UUID.class).optional().isPresent();
			if (!current) return DispatchAdmission.STALE;
            // After epoch/device/owner coordination, the Job serializes dispatch.
            // Read the clock after that lock so a wait cannot age admission.
			Instant now = databaseNow();
			if (now.plus(120, ChronoUnit.SECONDS).isAfter(lease.processingDeadlineAt())) {
				return DispatchAdmission.STALE;
			}
			if(lease.resultProfile()==ExtractionResultProfile.NAVER_V1&&!Objects.equals(lease.dataEpoch(),naverAuthority.currentEpoch(lease.ownerId(),true)))return DispatchAdmission.STALE;
            BooleanSupplier selectedBudget = lease.youtube() ? youtubeBudget
                    : lease.resultProfile() == ExtractionResultProfile.NAVER_V1 ? naverBudget : providerBudget;
            if (selectedBudget != null) {
				if (!selectedBudget.getAsBoolean()) {
					terminalFailure(lease.jobId(),
							ExtractionJobFailureCode.PROVIDER_BUDGET_EXHAUSTED, true, now);
					return DispatchAdmission.BUDGET_EXHAUSTED;
				}
			}
			boolean started = this.jdbc.sql("""
					update pinpop.extraction_jobs
					set provider_dispatch_started_at = :now, updated_at = :now
					where id = :id and owner_id = :owner and status = 'PROCESSING'
					  and processing_fence = :fence and lease_token = :lease
					  and provider_dispatch_started_at is null
					  and retention_revoked_at is null
					  and lease_until >= clock_timestamp() + interval '120 seconds'
					  and processing_deadline_at >= clock_timestamp() + interval '120 seconds'
					""").param("now", timestamp(now)).param("id", lease.jobId())
					.param("owner", lease.ownerId()).param("fence", lease.processingFence())
					.param("lease", lease.leaseToken()).update() == 1;
			if (!started && selectedBudget != null) {
				status.setRollbackOnly();
			}
			return started ? DispatchAdmission.STARTED : DispatchAdmission.STALE;
		}));
	}

	@Override
	public boolean complete(ExtractionJobWorkerStore.Lease lease,
			ExtractionJobWorkerStore.Completion result) {
        return completeWithPermission(lease, result, () -> true);
    }

    @Override
    public boolean completeYoutube(ExtractionJobWorkerStore.Lease lease, Completion result, BooleanSupplier permitted) {
        return lease.youtube() && completeWithPermission(lease, result, Objects.requireNonNull(permitted));
    }

    private boolean completeWithPermission(ExtractionJobWorkerStore.Lease lease, Completion result, BooleanSupplier permitted) {
		Objects.requireNonNull(result, "result");
		try { return Boolean.TRUE.equals(this.transactions.execute(ignored -> completeTransaction(lease, result, false, permitted))); }
        catch(RuntimeException unknown) {
            if(lease.resultProfile()!=ExtractionResultProfile.NAVER_V1 || !ExtractionCompletionReadiness.installed(jdbc)
                || !jdbc.sql("select exists(select 1 from pinpop.extraction_job_completions where job_id=:job and owner_id=:owner)")
                    .param("job",lease.jobId()).param("owner",lease.ownerId()).query(Boolean.class).single())throw unknown;
            // A fresh transaction first reads the committed receipt. Only a still-PENDING row with
            // the original live lease may attempt the same immutable projection once more.
            return Boolean.TRUE.equals(this.transactions.execute(ignored -> completeTransaction(lease, result, false, permitted)));
        }
	}

    @Override
    public boolean completeInstagramAgeRestriction(ExtractionJobWorkerStore.Lease lease) {
        if (!"INSTAGRAM".equals(lease.sourcePlatform()) || lease.resultProfile() != ExtractionResultProfile.NAVER_V1) return false;
        var failure = new Completion(Outcome.SOURCE_UNAVAILABLE, false, null, null);
        return Boolean.TRUE.equals(transactions.execute(ignored -> completeTransaction(lease, failure, true, () -> true)));
    }

	private boolean completeTransaction(
			ExtractionJobWorkerStore.Lease lease,
			ExtractionJobWorkerStore.Completion prepared, boolean ageRestricted, BooleanSupplier permitted) {
        if(lease.resultProfile()==ExtractionResultProfile.NAVER_V1)NaverJobEpochFence.shared(jdbc);
		// Serialize publication with watchdog/rights withdrawal, then read time
		// AFTER lock acquisition (transaction_timestamp may predate a long wait).
		// READY insertion takes a device FK KEY SHARE lock. Coordinate before the
		// Job/delivery locks so rotation/DELETE/410 cannot form the reverse cycle.
		NativeExtractionCoordinationLocks.device(this.jdbc);
		if (this.jdbc.sql("select id from pinpop.auth_users where id = :owner and status='ACTIVE' for no key update")
				.param("owner", lease.ownerId()).query(UUID.class).optional().isEmpty()) return false;
		if (this.jdbc.sql("select id from pinpop.extraction_jobs where id = :id and owner_id = :owner for update")
				.param("id", lease.jobId()).param("owner", lease.ownerId()).query(UUID.class).optional().isEmpty()) return false;
        if(lease.resultProfile()==ExtractionResultProfile.NAVER_V1 && ExtractionCompletionReadiness.installed(jdbc)
                && jdbc.sql("""
                    select exists(select 1 from pinpop.extraction_job_completions c join pinpop.extraction_jobs j on j.id=c.job_id
                        where c.job_id=:job and c.owner_id=:owner and c.data_epoch=:epoch and c.outcome<>'PENDING'
                        and j.status in ('READY','NO_CANDIDATE','FAILED') and j.processing_fence=:fence)
                    """).param("job",lease.jobId()).param("owner",lease.ownerId()).param("epoch",lease.dataEpoch())
                    .param("fence",lease.processingFence()).query(Boolean.class).single())return true;
		Instant now = databaseNow();
		if (!this.retentionAuthorized || !now.isBefore(lease.expiresAt())) return false;
		if (!fenceCurrent(lease)) return false;
        if (!permitted.getAsBoolean()) return false;
		if (this.jdbc.sql("""
				select count(*) from pinpop.extraction_jobs where id = :id
				and lease_until > clock_timestamp() and processing_deadline_at > clock_timestamp()
				""").param("id", lease.jobId()).query(Long.class).single() != 1) return false;
		Instant publicationDeadline = this.jdbc.sql("""
				select least(lease_until, processing_deadline_at, expires_at)
				from pinpop.extraction_jobs where id = :id
				""").param("id", lease.jobId()).query((row, number) -> instant(row, 1)).single();
		org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
				new org.springframework.transaction.support.TransactionSynchronization() {
					@Override public void beforeCommit(boolean readOnly) {
						if (!databaseNow().isBefore(publicationDeadline)) {
							throw new IllegalStateException("result publication deadline elapsed");
						}
                        if (!permitted.getAsBoolean()) {
                            throw new IllegalStateException("result publication authorization ended");
                        }
					}
				});
        if(lease.resultProfile()==ExtractionResultProfile.NAVER_V1) {
            if(lease.dataEpoch()==null||!lease.dataEpoch().equals(naverAuthority.currentEpoch(lease.ownerId(),true)))return false;
            boolean published = completeNaver(lease,prepared,now,publicationDeadline);
            if (ageRestricted && published && InstagramRestrictionSchema.installed(jdbc)) {
                int inserted = jdbc.sql("""
                        insert into pinpop.extraction_job_instagram_age_restrictions (job_id,owner_id,data_epoch)
                        select id,owner_id,data_epoch from pinpop.extraction_jobs
                        where id=:job and owner_id=:owner and data_epoch=:epoch and source_platform='INSTAGRAM'
                          and processing_fence=:fence and status='FAILED' and failure_code='SOURCE_UNAVAILABLE'
                          and not retryable and retention_revoked_at is null and tombstoned_at is null
                        """).param("job",lease.jobId()).param("owner",lease.ownerId()).param("epoch",lease.dataEpoch())
                        .param("fence",lease.processingFence()).update();
                if (inserted != 1) throw new IllegalStateException("Instagram restriction lost its job fence");
            }
            return published;
        }
        if(prepared.naver()!=null||prepared.failureDiagnostic()!=null)throw new IllegalArgumentException("Naver completion on legacy lease");
        if (prepared.quality() != null) {
            if (lease.resultProfile() != com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2)
                throw new IllegalArgumentException("result profile mismatch");
            return completeQuality(lease, prepared, now);
        }

		if (prepared.outcome() != ExtractionJobWorkerStore.Outcome.READY) {
			if (prepared.outcome() == ExtractionJobWorkerStore.Outcome.NO_CANDIDATE) {
				return terminal(lease, "NO_CANDIDATE", null, false, null, now);
			}
			ExtractionJobFailureCode failure = switch (prepared.outcome()) {
				case SOURCE_UNAVAILABLE -> ExtractionJobFailureCode.SOURCE_UNAVAILABLE;
				case EXTRACTION_UNAVAILABLE -> ExtractionJobFailureCode.EXTRACTION_UNAVAILABLE;
				case PLACE_PROVIDER_UNAVAILABLE -> ExtractionJobFailureCode.PLACE_PROVIDER_UNAVAILABLE;
				case RESULT_INVALID -> ExtractionJobFailureCode.RESULT_INVALID;
				case READY, NO_CANDIDATE, PROCESSING_DEADLINE_EXCEEDED -> throw new IllegalStateException();
			};
			return terminal(lease, "FAILED", failure,
					prepared.retryable() && failure.retryable(), null, now);
		}

		var reference = prepared.snapshotIdentity();
		// PostgreSQL timestamptz stores microseconds. Canonicalize before both the
		// encrypted envelope and the relational projection so Linux nanosecond clocks
		// cannot create a durable value that fails its own equality check on read.
		Instant observedAt = reference.providerSnapshotObservedAt()
				.truncatedTo(ChronoUnit.MICROS);
		byte[] plaintext = encode(prepared, observedAt);
		try {
			if (plaintext.length > MAX_RESULT_BYTES) {
				return terminal(lease, "FAILED", ExtractionJobFailureCode.RESULT_TOO_LARGE,
						false, null, now);
			}
			long resultRevision = 1;
			byte[] digest = sha256(CanonicalSlotFrame.encodeNonNull(
					"pinpop.extraction-job.selection-result.v1",
					new String(plaintext, StandardCharsets.UTF_8),
					reference.snapshotId().toString(),
					HexFormat.of().formatHex(reference.extractionOutputSha256()),
					observedAt.toString()));
			ExtractionDataCipher.Envelope envelope = this.cipher.encrypt(plaintext,
					ExtractionEnvelopeAad.result(lease.ownerId(), lease.jobId(), resultRevision,
							digest, reference.snapshotId()));
			int inserted = this.jdbc.sql("""
					insert into pinpop.extraction_job_results (
					 job_id, owner_id, result_revision, result_digest,
					 source_context_snapshot_id, source_context_digest,
					 result_key_id, result_nonce, result_ciphertext,
					 original_observed_at, expires_at, created_at
					) values (:job, :owner, :revision, :digest, :snapshot, :source_digest,
					 :key, :nonce, :ciphertext, :observed, :expires, :now)
					""").param("job", lease.jobId()).param("owner", lease.ownerId())
					.param("revision", resultRevision).param("digest", digest)
					.param("snapshot", reference.snapshotId())
					.param("source_digest", reference.extractionOutputSha256())
					.param("key", envelope.keyId()).param("nonce", envelope.nonce())
					.param("ciphertext", envelope.ciphertext())
					.param("observed", timestamp(observedAt))
					.param("expires", timestamp(lease.expiresAt())).param("now", timestamp(now))
					.update();
			if (inserted != 1) throw new IllegalStateException("result insert failed");
			boolean terminal = terminal(lease, "READY", null, false,
					prepared.selection().candidateCount(), now);
			if (!terminal) throw new IllegalStateException("result lost completion fence");
			insertReadyDelivery(lease, now);
			// beforeCommit also fences time spent waiting for child-row/FK locks.
			return true;
		}
		finally {
			java.util.Arrays.fill(plaintext, (byte) 0);
		}
	}

    private boolean completeNaver(ExtractionJobWorkerStore.Lease lease,ExtractionJobWorkerStore.Completion prepared,Instant now,Instant publicationDeadline) {
        var data=prepared.naver();var diagnostic=prepared.failureDiagnostic();
        var hybrid=hybridAdmission(lease);byte[] resultDigest=null;
        if(data!=null) {
            if(!data.dataEpoch().equals(lease.dataEpoch()))throw new IllegalArgumentException("Naver epoch mismatch");
            naverAuthority.require(lease.ownerId(),data.dataEpoch(),data.rightsBindings(),true);
            var reference=prepared.snapshotIdentity();Instant observed=reference==null?now:reference.providerSnapshotObservedAt().truncatedTo(ChronoUnit.MICROS);
            Instant published=naverPublicationTime(now,observed,publicationDeadline,lease.expiresAt(),data.rightsBindings());
            if(published==null)return false;
            byte[] plaintext;
            String platform = lease.sourcePlatform();
            try{plaintext=NaverResultEnvelopeCodec.encode(prepared,observed,platform);}catch(NaverResultEnvelopeCodec.TooLarge tooLarge){
                if (prepared.captionFallback() != null) {
                    // No result state has been written. The same fenced transaction can keep the caption.
                    return completeNaver(lease, prepared.captionFallback(), now, publicationDeadline);
                }
                boolean completed=terminalNaver(lease,"FAILED",ExtractionJobFailureCode.RESULT_TOO_LARGE,false,null,now,false,null);
                if(completed&&hybrid!=null)unavailableCompletion(lease.jobId(),now);
                return completed;
            }
            try {
                byte[] digest=NaverResultEnvelopeCodec.digest(plaintext);resultDigest=digest;UUID snapshot=reference==null?null:reference.snapshotId(),rightsId=UUID.randomUUID();
                String rightsJson=mapper.writeValueAsString(data.rightsBindings());
                var identityBindings=data.rightsBindings().stream().map(JdbcExtractionJobWorkerStore::identityBinding).toList();
                Instant valid=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.storageDeadline(identityBindings,false),retention=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.storageDeadline(identityBindings,true);
                jdbc.sql("""
                    insert into pinpop.place_observation_rights(id,owner_id,data_epoch,binding_digest,bindings,valid_until,retention_deadline,created_at)
                    values(:id,:owner,:epoch,:digest,cast(:bindings as jsonb),:valid,:retention,:now)
                    """).param("id",rightsId).param("owner",lease.ownerId()).param("epoch",lease.dataEpoch()).param("digest",sha256(rightsJson.getBytes(StandardCharsets.UTF_8)))
                    .param("bindings",rightsJson).param("valid",timestamp(valid)).param("retention",timestamp(retention)).param("now",timestamp(now)).update();
                var envelope=cipher.encrypt(plaintext,ExtractionEnvelopeAad.naverResult(lease.ownerId(),lease.jobId(),1,digest,snapshot,lease.dataEpoch(),platform,lease.expiresAt()));
                jdbc.sql("""
                    insert into pinpop.extraction_job_results(job_id,owner_id,result_revision,result_digest,source_context_snapshot_id,source_context_digest,
                        result_key_id,result_nonce,result_ciphertext,original_observed_at,expires_at,created_at,result_profile,data_epoch,neutral_rights_id)
                    values(:job,:owner,1,:digest,:snapshot,:source_digest,:key,:nonce,:body,:observed,:expiry,:published,'NAVER_V1',:epoch,:rights)
                    """).param("job",lease.jobId()).param("owner",lease.ownerId()).param("digest",digest).param("snapshot",snapshot).param("source_digest",reference==null?null:reference.extractionOutputSha256())
                    .param("key",envelope.keyId()).param("nonce",envelope.nonce()).param("body",envelope.ciphertext()).param("observed",timestamp(observed))
                    .param("expiry",timestamp(lease.expiresAt())).param("published",timestamp(published)).param("epoch",lease.dataEpoch()).param("rights",rightsId).update();
            } finally {java.util.Arrays.fill(plaintext,(byte)0);}
        }
        int count=data==null?0:data.candidateCount();boolean failed=prepared.outcome()!=ExtractionJobWorkerStore.Outcome.READY&&prepared.outcome()!=ExtractionJobWorkerStore.Outcome.NO_CANDIDATE;
        ExtractionJobFailureCode failure=failed?ExtractionJobFailureCode.valueOf(prepared.outcome().name()):null;
        if(!terminalNaver(lease,failed?"FAILED":count>0?"READY":"NO_CANDIDATE",failure,failed&&prepared.retryable(),count>0?count:null,now,data!=null&&data.partial(),diagnostic))throw new IllegalStateException("Naver completion lost fence");
        if(hybrid!=null){
            String eligibility=prepared.autoSaveDecision();
            boolean youtubeEmpty = lease.youtube() && !failed && "NO_CANDIDATE".equals(eligibility);
            com.pinpop.extractionjob.domain.ExtractionCompletion completion;
            String selectionDigest=null;
            if("ELIGIBLE".equals(eligibility)&&!failed&&count>0&&resultDigest!=null){
                long remaining=Math.max(0,java.time.Duration.between(databaseNow(),publicationDeadline).toNanos());
                var result=autoSave.save(new com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort.Command(
                    lease.ownerId(),lease.dataEpoch(),lease.jobId(),1,HexFormat.of().formatHex(resultDigest),lease.expiresAt(),hybrid.operation(),System.nanoTime()+Math.min(remaining,8_000_000_000L)));
                completion=result.completion();selectionDigest=result.selectionDigest();
            }else if((data==null && !youtubeEmpty) || "RESULT_UNAVAILABLE".equals(eligibility))
                completion=com.pinpop.extractionjob.domain.ExtractionCompletion.unavailable(com.pinpop.extractionjob.domain.ExtractionCompletion.Mode.HYBRID);
            else completion=com.pinpop.extractionjob.domain.ExtractionCompletion.action(com.pinpop.extractionjob.domain.ExtractionCompletion.Mode.HYBRID,
                com.pinpop.extractionjob.domain.ExtractionCompletion.Reason.valueOf(eligibility));
            recordCompletion(lease,hybrid,completion,eligibility,resultDigest,selectionDigest,now);
            if(completion.outcome()==com.pinpop.extractionjob.domain.ExtractionCompletion.Outcome.AUTO_SAVED){
                if(hybrid.device())insertDelivery(lease.ownerId(),lease.jobId(),lease.expiresAt(),"EXTRACTION_SAVED",now);
            }else if(count>0)insertReadyDelivery(lease,now);
        }else if(count>0)insertReadyDelivery(lease,now);
        return true;
    }

    private record HybridAdmission(UUID operation,boolean device) { }
    private HybridAdmission hybridAdmission(ExtractionJobWorkerStore.Lease lease){
        if(!ExtractionCompletionReadiness.installed(jdbc))return null;
        return jdbc.sql("select operation_key,hybrid_device from pinpop.extraction_job_completions where job_id=:job and owner_id=:owner and data_epoch=:epoch and outcome='PENDING'")
            .param("job",lease.jobId()).param("owner",lease.ownerId()).param("epoch",lease.dataEpoch())
            .query((row,n)->new HybridAdmission(row.getObject(1,UUID.class),row.getBoolean(2))).optional().orElse(null);
    }
    private void recordCompletion(ExtractionJobWorkerStore.Lease lease,HybridAdmission admitted,com.pinpop.extractionjob.domain.ExtractionCompletion result,
            String eligibility,byte[] digest,String selectionDigest,Instant now){
        int changed=jdbc.sql("""
            update pinpop.extraction_job_completions set outcome=:outcome,reason=:reason,saved_place_count=:saved,
                created_place_count=:created,newly_linked_place_count=:linked,result_revision=:revision,result_digest=:digest,
                eligibility=:eligibility,selection_digest=:selection,receipt_key=:receipt,completed_at=:now
            where job_id=:job and owner_id=:owner and data_epoch=:epoch and operation_key=:operation and outcome='PENDING'
            """).param("outcome",result.outcome().name()).param("reason",result.reason()==null?null:result.reason().name())
            .param("saved",result.savedPlaceCount()).param("created",result.createdPlaceCount()).param("linked",result.newlyLinkedPlaceCount())
            .param("revision",digest==null?null:1L).param("digest",digest).param("eligibility",eligibility).param("selection",selectionDigest)
            .param("receipt",selectionDigest==null?null:admitted.operation()).param("now",timestamp(now)).param("job",lease.jobId())
            .param("owner",lease.ownerId()).param("epoch",lease.dataEpoch()).param("operation",admitted.operation()).update();
        if(changed!=1)throw new IllegalStateException("completion decision lost");
    }
    private void unavailableCompletion(UUID job,Instant now){
        if(ExtractionCompletionReadiness.installed(jdbc))jdbc.sql("""
            update pinpop.extraction_job_completions set outcome='UNAVAILABLE',reason='RESULT_UNAVAILABLE',
                eligibility='RESULT_UNAVAILABLE',completed_at=:now where job_id=:job and outcome='PENDING'
            """).param("now",timestamp(now)).param("job",job).update();
    }

    private static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding identityBinding(ExtractionJobWorkerStore.Right r) {
        return new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding(
            com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.valueOf(r.source()),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline());
    }
    /** Logical result publication only; actual completion and beforeCommit keep the DB clock. */
    static Instant naverPublicationTime(Instant databaseNow,Instant observed,Instant publicationDeadline,
            Instant expiresAt,java.util.List<ExtractionJobWorkerStore.Right> rights) {
        Instant published=databaseNow.isAfter(observed)?databaseNow:observed;
        if(!published.isBefore(publicationDeadline)||!published.isBefore(expiresAt))return null;
        for(var right:rights) {
            if(!identityBinding(right).activeAt(published))return null;
        }
        return published;
    }
    private boolean terminalNaver(ExtractionJobWorkerStore.Lease lease,String status,ExtractionJobFailureCode failure,boolean retryable,Integer count,Instant now,boolean partial,com.pinpop.extractionjob.domain.NaverFailureDiagnostic diagnostic) {
        boolean updated=terminal(lease,status,failure,retryable,count,now,partial);
        if(!updated)return false;
        int diagnosed=jdbc.sql("""
            update pinpop.extraction_jobs set failure_diagnostic_stage=:stage,failure_diagnostic_code=:code,failure_diagnostic_retryable=:retryable
            where id=:job and owner_id=:owner and result_profile='NAVER_V1' and data_epoch=:epoch and processing_fence=:fence
            """).param("stage",diagnostic==null?null:diagnostic.stage().name()).param("code",diagnostic==null?null:diagnostic.code().name())
            .param("retryable",diagnostic==null?null:diagnostic.retryable()).param("job",lease.jobId()).param("owner",lease.ownerId()).param("epoch",lease.dataEpoch()).param("fence",lease.processingFence()).update();
        if(diagnosed!=1)throw new IllegalStateException("Naver diagnosis lost fence");return true;
    }

    private boolean completeQuality(ExtractionJobWorkerStore.Lease lease, ExtractionJobWorkerStore.Completion prepared, Instant now) {
        var reference = prepared.snapshotIdentity();
        Instant observed = reference == null ? now : reference.providerSnapshotObservedAt().truncatedTo(ChronoUnit.MICROS);
        byte[] plaintext;
        try { plaintext = QualityResultEnvelopeCodec.encode(prepared, observed); }
        catch (QualityResultEnvelopeCodec.TooLarge overflow) { return terminal(lease, "FAILED", ExtractionJobFailureCode.RESULT_TOO_LARGE, false, null, now); }
        try {
            byte[] digest = QualityResultEnvelopeCodec.digest(plaintext);
            UUID snapshot = reference == null ? null : reference.snapshotId();
            var envelope = cipher.encrypt(plaintext, ExtractionEnvelopeAad.qualityResult(lease.ownerId(), lease.jobId(), 1, digest, snapshot));
            int inserted = jdbc.sql("""
                    insert into pinpop.extraction_job_results (job_id, owner_id, result_revision, result_digest,
                     source_context_snapshot_id, source_context_digest, result_key_id, result_nonce, result_ciphertext,
                     original_observed_at, expires_at, created_at, result_profile)
                    values (:job, :owner, 1, :digest, :snapshot, :source_digest, :key, :nonce, :ciphertext, :observed, :expires, :now, 'QUALITY_V2')
                    """).param("job", lease.jobId()).param("owner", lease.ownerId()).param("digest", digest)
                    .param("snapshot", snapshot).param("source_digest", reference == null ? null : reference.extractionOutputSha256())
                    .param("key", envelope.keyId()).param("nonce", envelope.nonce()).param("ciphertext", envelope.ciphertext())
                    .param("observed", timestamp(observed)).param("expires", timestamp(lease.expiresAt())).param("now", timestamp(now)).update();
            if (inserted != 1) throw new IllegalStateException("quality result insert failed");
            int count = prepared.quality().selection().candidateCount();
            boolean failed = prepared.outcome() == ExtractionJobWorkerStore.Outcome.PLACE_PROVIDER_UNAVAILABLE;
            if (!terminal(lease, failed ? "FAILED" : count > 0 ? "READY" : "NO_CANDIDATE",
                    failed ? ExtractionJobFailureCode.PLACE_PROVIDER_UNAVAILABLE : null,
                    failed && prepared.retryable(), count > 0 ? count : null, now,
                    count > 0 && prepared.quality().selection().places().stream()
                        .anyMatch(place -> place.lookup().candidates().isEmpty())))
                throw new IllegalStateException("quality result lost completion fence");
            if (count > 0) insertReadyDelivery(lease, now);
            return true;
        } finally { java.util.Arrays.fill(plaintext, (byte) 0); }
    }

	@Override
	public void failAfterDispatch(ExtractionJobWorkerStore.Lease lease,
			ExtractionJobFailureCode code, boolean retryable) {
		this.transactions.executeWithoutResult(ignored -> {
            if(lease.resultProfile()==ExtractionResultProfile.NAVER_V1)NaverJobEpochFence.shared(this.jdbc);
            NativeExtractionCoordinationLocks.device(this.jdbc);
            if(!lockFailureOwner(lease.ownerId()))return;
			if (fenceCurrent(lease)) {
				Instant now=databaseNow();
                if(terminal(lease, "FAILED", code, retryable && code.retryable(), null, now))unavailableCompletion(lease.jobId(),now);
			}
		});
	}

	private boolean terminal(ExtractionJobWorkerStore.Lease lease, String status,
			ExtractionJobFailureCode failure,
			boolean retryable, Integer candidates, Instant now) {
		return terminal(lease, status, failure, retryable, candidates, now, false);
	}

	private boolean terminal(ExtractionJobWorkerStore.Lease lease, String status,
			ExtractionJobFailureCode failure, boolean retryable, Integer candidates,
			Instant now, boolean partial) {
		int updated = this.jdbc.sql("""
				update pinpop.extraction_jobs
				set status = :status, failure_code = :failure, retryable = :retryable,
				    candidate_count = :candidates, revision = revision + 1,
				    notification_revision = 2, completed_at = :now,
				    lease_token = null, lease_until = null, updated_at = :now
				where id = :id and owner_id = :owner and status = 'PROCESSING'
				  and processing_fence = :fence and lease_token = :lease
				  and (:status <> 'READY' or (retention_revoked_at is null
				       and lease_until > clock_timestamp() and processing_deadline_at > clock_timestamp()
				       and expires_at > clock_timestamp()))
				""").param("status", status)
				.param("failure", failure == null ? null : failure.name())
				.param("retryable", retryable).param("candidates", candidates)
				.param("now", timestamp(now)).param("id", lease.jobId())
				.param("owner", lease.ownerId()).param("fence", lease.processingFence())
				.param("lease", lease.leaseToken()).update();
		if (updated != 1) return false;
		observeAfterCommit(lease.jobId(), lease.acceptedAt(), lease.resultProfile(), status, failure, partial);
		String kind = "READY".equals(status) ? "READY"
				: "NO_CANDIDATE".equals(status) ? "NO_CANDIDATE" : "FAILED";
		this.jdbc.sql("""
				update pinpop.extraction_job_notifications
				set notification_revision = 2, kind = :kind, occurred_at = :now
				where job_id = :job and owner_id = :owner
				""").param("kind", kind).param("now", timestamp(now))
				.param("job", lease.jobId()).param("owner", lease.ownerId()).update();
		this.jdbc.sql("""
				update pinpop.extraction_job_push_deliveries
				set status = 'SUPERSEDED_TERMINAL', cancelled_at = :now,
				    updated_at = :now
				where job_id = :job and notification_revision = 1
				  and status in ('PENDING', 'RETRYABLE')
				""").param("now", timestamp(now)).param("job", lease.jobId()).update();
            if (!"READY".equals(status)) insertFailureDelivery(lease.jobId(), now);
		return true;
	}

	private void terminalFailure(UUID jobId, ExtractionJobFailureCode failure,
			boolean retryable, Instant now) {
		var updated = this.jdbc.sql("""
				update pinpop.extraction_jobs
				set status = 'FAILED', failure_code = :failure, retryable = :retryable,
				    candidate_count = null, revision = revision + 1,
				    notification_revision = 2, completed_at = :now,
				    processing_fence = processing_fence + 1,
				    lease_token = null, lease_until = null, updated_at = :now
				where id = :id and status in ('QUEUED', 'PROCESSING')
				returning accepted_at, coalesce(to_jsonb(extraction_jobs)->>'result_profile', 'LEGACY_V1') as result_profile
				""").param("failure", failure.name()).param("retryable", retryable)
				.param("now", timestamp(now)).param("id", jobId)
				.query((row, number) -> new TerminalTiming(instant(row, 1),
						ExtractionResultProfile.valueOf(row.getString(2)))).optional();
		if (updated.isPresent()) {
			unavailableCompletion(jobId,now);
            observeAfterCommit(jobId, updated.get().acceptedAt(), updated.get().profile(), "FAILED", failure, false);
			this.jdbc.sql("""
					update pinpop.extraction_job_notifications
					set notification_revision = 2, kind = 'FAILED', occurred_at = :now
					where job_id = :job
					""").param("now", timestamp(now)).param("job", jobId).update();
			cancelPending(jobId, now);
                insertFailureDelivery(jobId, now);
		}
	}

	private record TerminalTiming(Instant acceptedAt, ExtractionResultProfile profile) { }

	private void observeAfterCommit(UUID jobId, Instant acceptedAt, ExtractionResultProfile profile,
			String status, ExtractionJobFailureCode failure, boolean partial) {
		if (acceptedAt == null || observation == ExtractionJobObservation.NO_OP) return;
		ExtractionJobObservation.Outcome outcome = "READY".equals(status)
				? partial ? ExtractionJobObservation.Outcome.PARTIAL_READY : ExtractionJobObservation.Outcome.READY
				: "NO_CANDIDATE".equals(status) ? ExtractionJobObservation.Outcome.NO_CANDIDATE
				: failure == ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN
						? ExtractionJobObservation.Outcome.UNKNOWN : ExtractionJobObservation.Outcome.FAILED;
		org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
				new org.springframework.transaction.support.TransactionSynchronization() {
					@Override public void afterCommit() {
						try {
							// Use the database clock on both sides, after the commit actually succeeded.
							// completed_at is written before commit and is not the commit timestamp.
							long elapsed = Math.max(0, java.time.Duration.between(acceptedAt, databaseNow()).toNanos());
							observation.committed(jobId, profile, outcome, elapsed);
						} catch (RuntimeException ignored) { /* Metrics cannot change a committed result. */ }
					}
				});
	}

    // Same owner fence as READY publication: DELETE auth_users cascades through
    // devices/jobs and must never wait on a Job held by an unfenced FK writer.
    private boolean lockFailureOwner(UUID owner) {
        return this.jdbc.sql("select id from pinpop.auth_users where id=:owner for key share")
            .param("owner",owner).query(UUID.class).optional().isPresent();
    }

        private void insertFailureDelivery(UUID jobId, Instant now) {
            if (!this.retentionAuthorized || !ExtractionFailurePushReadiness.ready(this.jdbc)) return;
            var target = this.jdbc.sql("""
                select j.owner_id,j.expires_at from pinpop.extraction_jobs j
                join pinpop.auth_users u on u.id=j.owner_id and u.status='ACTIVE'
                join pinpop.native_notification_devices d on d.id=j.frozen_device_id and d.owner_id=j.owner_id
                join pinpop.auth_sessions s on s.id=d.session_id and s.user_id=d.owner_id
                where j.id=:job and j.retention_revoked_at is null and j.expires_at>clock_timestamp()
                    and (j.status='NO_CANDIDATE' or (j.status='FAILED' and j.failure_code<>'RETENTION_NOT_AUTHORIZED'))
                    and d.status='ACTIVE' and d.client_generation=j.frozen_device_generation
                    and d.expires_at>clock_timestamp() and d.token_ciphertext is not null
                    and s.status='ACTIVE' and s.client_kind='NATIVE'
                    and s.idle_expires_at>clock_timestamp() and s.absolute_expires_at>clock_timestamp()
                    and (j.result_profile<>'NAVER_V1' or j.data_epoch=(select epoch from pinpop.place_runtime_state))
                """).param("job",jobId).query((row,n)->new FailureTarget(row.getObject(1,UUID.class),instant(row,2))).optional();
            if (target.isPresent()) insertDelivery(target.get().owner(),jobId,target.get().expires(),"EXTRACTION_FAILED",now);
        }
        private record FailureTarget(UUID owner, Instant expires) { }
        private void insertReadyDelivery(ExtractionJobWorkerStore.Lease lease, Instant now) {
            insertDelivery(lease.ownerId(),lease.jobId(),lease.expiresAt(),"EXTRACTION_READY",now);
        }
        private void insertDelivery(UUID ownerId, UUID jobId, Instant expiresAt, String eventType, Instant now) {
		Optional<Device> device = this.jdbc.sql("""
				select d.id, d.client_generation
				from pinpop.extraction_jobs j
				join pinpop.native_notification_devices d
				  on d.id = j.frozen_device_id and d.owner_id = j.owner_id
				where j.id = :job and d.status = 'ACTIVE'
                  and coalesce(to_jsonb(j)->>'source_platform','INSTAGRAM')='INSTAGRAM'
				  and d.client_generation = j.frozen_device_generation
				  and d.expires_at > :now
                """ + ("EXTRACTION_SAVED".equals(eventType)?" and d.hybrid_completion and exists(select 1 from pinpop.extraction_job_completions c where c.job_id=j.id and c.hybrid_device and c.outcome='AUTO_SAVED')":""))
                .param("job", jobId).param("now", timestamp(now))
				.query((rows, number) -> new Device(
						rows.getObject(1, UUID.class), rows.getLong(2))).optional();
		if (device.isEmpty()) return;
		Device target = device.orElseThrow();
		UUID deliveryId = UUID.randomUUID();
		String resume = randomBase64Url(32);
		String digestKeyId = this.digestKeys.activeKeyId();
		byte[] resumeDigest = ExtractionPurposeDigests.hmac(
				this.digestKeys.key(digestKeyId),
				"pinpop.extraction-push.resume-digest.v1", resume);
		var envelope = this.cipher.encrypt(resume.getBytes(StandardCharsets.US_ASCII),
				ExtractionEnvelopeAad.pushResume(ownerId, deliveryId, jobId,
						2, target.id(), target.generation()));
		String collapse = this.jdbc.sql("""
				select collapse_id from pinpop.extraction_job_push_deliveries
				where job_id = :job order by notification_revision limit 1
				""").param("job", jobId).query(String.class).optional()
				.orElseGet(() -> randomBase64Url(24));
		this.jdbc.sql("""
				insert into pinpop.extraction_job_push_deliveries (
				 id, job_id, owner_id, notification_revision, device_id, device_generation,
				 event_type, resume_digest_key_id, resume_digest, resume_key_id, resume_nonce,
				 resume_ciphertext, apns_id, collapse_id, status, attempt_count, due_at,
				 lease_token, lease_until, apns_accepted_at, cancelled_at, expires_at,
				 created_at, updated_at
				) values (:id, :job, :owner, 2, :device, :generation,
				 :event_type, :digest_key, :digest, :key, :nonce, :ciphertext,
				 :apns, :collapse, 'PENDING', 0, :now, null, null, null, null,
				 :expires, :now, :now)
				""").param("event_type", eventType).param("id", deliveryId).param("job", jobId)
				.param("owner", ownerId).param("device", target.id())
				.param("generation", target.generation()).param("digest_key", digestKeyId)
				.param("digest", resumeDigest).param("key", envelope.keyId())
				.param("nonce", envelope.nonce()).param("ciphertext", envelope.ciphertext())
				.param("apns", UUID.randomUUID()).param("collapse", collapse)
				.param("now", timestamp(now)).param("expires", timestamp(expiresAt)).update();
	}

	@Override
	public int failOverdue() {
		return Objects.requireNonNull(this.transactions.execute(ignored -> {
            NaverJobEpochFence.shared(this.jdbc);
            NativeExtractionCoordinationLocks.device(this.jdbc);
            var candidates=this.jdbc.sql("""
                select id,owner_id from pinpop.extraction_jobs
                where status in ('QUEUED','PROCESSING')
                    and (processing_deadline_at<=clock_timestamp() or
                        (status='PROCESSING' and provider_dispatch_started_at is not null and lease_until<=clock_timestamp()))
                order by processing_deadline_at,id limit 100
                """).query((row,n)->java.util.Map.entry(row.getObject(1,UUID.class),row.getObject(2,UUID.class))).list();
            var owners=new java.util.HashSet<UUID>();
            for(var owner:candidates.stream().map(java.util.Map.Entry::getValue).distinct().sorted().toList())
                if(lockFailureOwner(owner))owners.add(owner);
            var lockedCandidates=candidates.stream().filter(candidate->owners.contains(candidate.getValue()))
                .map(java.util.Map.Entry::getKey).toList();
            if(lockedCandidates.isEmpty())return 0;
			List<UUID> ids = this.jdbc.sql("""
					select id from pinpop.extraction_jobs
					where id in (:candidates) and status in ('QUEUED', 'PROCESSING')
					  and (processing_deadline_at <= clock_timestamp()
					    or (status = 'PROCESSING' and provider_dispatch_started_at is not null
					      and lease_until <= clock_timestamp()))
					order by processing_deadline_at, id for update skip locked limit 100
					""").param("candidates",lockedCandidates).query(UUID.class).list();
			Instant now = databaseNow();
			for (var id : ids) {
                record Overdue(boolean deadline, boolean requeueSafe) { }
				var overdue = this.jdbc.sql("""
                        select processing_deadline_at <= :now,
                            coalesce(to_jsonb(extraction_jobs)->>'source_platform', 'INSTAGRAM') <> 'YOUTUBE'
                                or provider_dispatch_started_at is null
                        from pinpop.extraction_jobs where id = :id
                        """).param("now", timestamp(now)).param("id", id)
                        .query((row, index) -> new Overdue(row.getBoolean(1), row.getBoolean(2))).single();
				terminalFailure(id, overdue.deadline() ? ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED
						: ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, overdue.requeueSafe(), now);
			}
			return ids.size();
		}));
	}

	@Override
	public int reconcileRetentionWithdrawal() {
		if (this.retentionAuthorized) return 0;
		return Objects.requireNonNull(this.transactions.execute(ignored -> {
			Instant now = databaseNow();
			List<UUID> nonterminal = this.jdbc.sql("""
					select id from pinpop.extraction_jobs
					where status in ('QUEUED', 'PROCESSING')
					order by id for update skip locked limit 100
					""").query(UUID.class).list();
			nonterminal.forEach(id -> terminalFailure(id,
					ExtractionJobFailureCode.RETENTION_NOT_AUTHORIZED, false, now));
			List<UUID> ready = this.jdbc.sql("""
					select id from pinpop.extraction_jobs
					where status in ('READY', 'NO_CANDIDATE') and retention_revoked_at is null
					order by id for update skip locked limit 100
					""").query(UUID.class).list();
			for (UUID id : ready) {
				this.jdbc.sql("""
						update pinpop.extraction_jobs
						set retention_revoked_at = :now, revision = revision + 1,
						    notification_revision = 3, updated_at = :now
						where id = :id and status in ('READY', 'NO_CANDIDATE') and retention_revoked_at is null
						""").param("now", timestamp(now)).param("id", id).update();
				this.jdbc.sql("delete from pinpop.extraction_job_results where job_id = :id")
						.param("id", id).update();
				this.jdbc.sql("""
						update pinpop.extraction_job_notifications
						set notification_revision = 3, kind = 'FAILED', occurred_at = :now
						where job_id = :id
						""").param("now", timestamp(now)).param("id", id).update();
				cancelPending(id, now);
			}
            // FAILED keeps its original notification/status. Withdrawal still erases
            // its bounded quality recovery payload without changing the V13 revocation check.
            var failed = jdbc.sql("""
                select j.id from pinpop.extraction_jobs j
                where j.status='FAILED' and coalesce(to_jsonb(j)->>'result_profile','LEGACY_V1')='QUALITY_V2'
                  and exists(select 1 from pinpop.extraction_job_results r where r.job_id=j.id)
                order by j.id for update of j skip locked limit 100
                """).query(UUID.class).list();
            for (UUID id : failed) jdbc.sql("delete from pinpop.extraction_job_results where job_id=:id").param("id",id).update();
			int restrictions = InstagramRestrictionSchema.installed(jdbc) ? jdbc.sql("""
                delete from pinpop.extraction_job_instagram_age_restrictions where job_id in (
                    select j.id from pinpop.extraction_job_instagram_age_restrictions m
                    join pinpop.extraction_jobs j on j.id=m.job_id
                    order by j.id for update of j skip locked limit 100)
                """).update() : 0;
			return nonterminal.size() + ready.size() + failed.size() + restrictions;
		}));
	}

	@Override
	public int sweepExpired() {
		// Separate lock families: never hold grant/device coordination while taking
		// Job locks. Content-free CAS state outlives its short-lived credentials.
		int credentials = sweepGrants() + sweepDevices();
		return Objects.requireNonNull(this.transactions.execute(ignored -> {
			Instant now = databaseNow();
			List<UUID> content = this.jdbc.sql("""
					select id from pinpop.extraction_jobs where expires_at <= :now
					  and tombstoned_at is null order by expires_at, id
					  for update skip locked limit :limit
					""").param("now", timestamp(now)).param("limit", SWEEP_LIMIT)
					.query(UUID.class).list();
			for (UUID id : content) tombstone(id, now);
			int remaining = SWEEP_LIMIT - content.size();
			int purged = remaining == 0 ? 0 : this.jdbc.sql("""
					with expired as (
					 select id from pinpop.extraction_jobs where tombstone_expires_at <= :now
					 order by tombstone_expires_at, id for update skip locked limit :limit
					), removed_notifications as (
					 delete from pinpop.extraction_job_notifications
					 where job_id in (select id from expired)
					)
					delete from pinpop.extraction_jobs where id in (select id from expired)
					""").param("now", timestamp(now)).param("limit", remaining).update();
			this.jdbc.sql("delete from pinpop.extraction_job_quotas where expires_at <= :now")
					.param("now", timestamp(now)).update();
			return credentials + content.size() + purged;
		}));
	}

	private int sweepGrants() {
		return Objects.requireNonNull(this.transactions.execute(ignored -> {
			NativeExtractionCoordinationLocks.grant(this.jdbc);
			Instant now = databaseNow();
			int secrets = this.jdbc.sql("""
					update pinpop.native_share_ingestion_grants
					set replay_key_id = null, replay_nonce = null, replay_ciphertext = null,
					    replay_expires_at = null,
					    grant_verifier_key_id = case when expires_at <= :now then null else grant_verifier_key_id end,
					    grant_verifier = case when expires_at <= :now then null else grant_verifier end,
					    revoked_at = case when expires_at <= :now then coalesce(revoked_at, expires_at) else revoked_at end,
					    updated_at = :now
					where replay_expires_at <= :now or (expires_at <= :now and grant_verifier is not null)
					""").param("now", timestamp(now)).update();
			// Drop old request history after 24h; only the latest generation is a
			// content-free high-water tombstone for the maximum Native session horizon.
			int removed = this.jdbc.sql("""
					delete from pinpop.native_share_ingestion_grants g
					where coalesce(g.revoked_at, g.expires_at) + interval '1 day' <= :now and (exists (
					 select 1 from pinpop.native_share_ingestion_grants newer
					 where newer.owner_id = g.owner_id and newer.installation_id = g.installation_id
					 and newer.grant_generation > g.grant_generation)
					 or greatest(g.created_at, g.revoked_at) + interval '30 days' <= :now)
					""").param("now", timestamp(now)).update();
			return secrets + removed;
		}));
	}

	private int sweepDevices() {
		return Objects.requireNonNull(this.transactions.execute(ignored -> {
			NativeExtractionCoordinationLocks.device(this.jdbc);
			Instant now = databaseNow();
			int secrets = this.jdbc.sql("""
					update pinpop.native_notification_devices set token_digest_key_id = null,
					 token_digest = null, token_key_id = null, token_nonce = null, token_ciphertext = null,
					 environment = null, bundle_id = null, permission = 'DENIED',
					 status = 'PERMANENTLY_INACTIVE', revoked_at = coalesce(revoked_at, :now), updated_at = :now
					where expires_at <= :now and status = 'ACTIVE'
					""").param("now", timestamp(now)).update();
			this.jdbc.sql("""
					update pinpop.extraction_job_push_deliveries p set status = 'CANCELLED',
					 cancelled_at = :now, updated_at = :now
					where status in ('PENDING', 'RETRYABLE') and exists (
					 select 1 from pinpop.native_notification_devices d
					 where d.id = p.device_id and d.expires_at <= :now)
					""").param("now", timestamp(now)).update();
			int removed = this.jdbc.sql("""
					delete from pinpop.native_notification_devices
					where expires_at <= :now and last_seen_at + interval '30 days' <= :now
					""").param("now", timestamp(now)).update();
			return secrets + removed;
		}));
	}

	private void tombstone(UUID jobId, Instant now) {
        if(jdbc.sql("select coalesce(to_jsonb(j)->>'result_profile','LEGACY_V1') from pinpop.extraction_jobs j where id=:id").param("id",jobId).query(String.class).optional().filter("NAVER_V1"::equals).isPresent())
            jdbc.sql("update pinpop.extraction_jobs set failure_diagnostic_stage=null,failure_diagnostic_code=null,failure_diagnostic_retryable=null where id=:id").param("id",jobId).update();
		if (ExtractionProgressReadiness.writableColumn(this.jdbc)) {
			this.jdbc.sql("update pinpop.extraction_jobs set progress_stage = null where id = :id")
					.param("id", jobId).update();
		}
		this.jdbc.sql("delete from pinpop.extraction_job_results where job_id = :id")
				.param("id", jobId).update();
		this.jdbc.sql("delete from pinpop.extraction_job_outbox where job_id = :id")
				.param("id", jobId).update();
		this.jdbc.sql("delete from pinpop.extraction_job_push_deliveries where job_id = :id")
				.param("id", jobId).update();
		this.jdbc.sql("""
				update pinpop.extraction_jobs set operation = null, parent_job_id = null,
				 frozen_device_id = null, frozen_device_generation = null,
				 frozen_grant_id = null, frozen_grant_generation = null, status = null,
				 failure_code = null, retryable = false, candidate_count = null,
				 url_key_id = null, url_nonce = null, url_ciphertext = null,
				 completed_at = null, retention_revoked_at = null, attempt_count = 0,
				 processing_fence = 0,
				 lease_token = null, lease_until = null, provider_dispatch_started_at = null,
				 tombstoned_at = :now, updated_at = :now where id = :id
				""").param("now", timestamp(now)).param("id", jobId).update();
	}

	private void cancelPending(UUID jobId, Instant now) {
		this.jdbc.sql("""
				update pinpop.extraction_job_outbox set cancelled_at = :now,
				 lease_token = null, lease_until = null, updated_at = :now
				where job_id = :job and published_at is null and cancelled_at is null
				""").param("now", timestamp(now)).param("job", jobId).update();
		this.jdbc.sql("""
				update pinpop.extraction_job_push_deliveries set status = 'CANCELLED',
				 cancelled_at = :now, updated_at = :now
				where job_id = :job and status in ('PENDING', 'RETRYABLE')
				""").param("now", timestamp(now)).param("job", jobId).update();
	}

	private boolean fenceCurrent(ExtractionJobWorkerStore.Lease lease) {
		return this.jdbc.sql("""
				select count(*) from pinpop.extraction_jobs
				where id = :id and owner_id = :owner and status = 'PROCESSING'
				  and processing_fence = :fence and lease_token = :lease
				  and retention_revoked_at is null
				""").param("id", lease.jobId()).param("owner", lease.ownerId())
				.param("fence", lease.processingFence()).param("lease", lease.leaseToken())
				.query(Long.class).single() == 1;
	}

	private String decryptUrl(JobRow row) {
		byte[] bytes = this.cipher.decrypt(row.urlEnvelope(), ExtractionEnvelopeAad.jobUrl(
				row.ownerId(), row.id(), row.operation(), row.clientRequestId(), row.resultProfile()));
		try {
			return new String(bytes, StandardCharsets.UTF_8);
		}
		finally {
			java.util.Arrays.fill(bytes, (byte) 0);
		}
	}

	private byte[] encode(ExtractionJobWorkerStore.Completion prepared, Instant observedAt) {
		try {
			var reference = prepared.snapshotIdentity();
			return this.mapper.writeValueAsBytes(new StoredEnvelope(
					"extraction-job-result-envelope.v1", prepared.selection(),
					HexFormat.of().formatHex(reference.sourceContentSha256()),
					HexFormat.of().formatHex(reference.extractionContractSha256()),
					HexFormat.of().formatHex(reference.extractionOutputSha256()),
					observedAt.toString()));
		}
		catch (RuntimeException failure) {
			throw failure;
		}
		catch (Exception failure) {
			throw new IllegalArgumentException("async result encoding failed", failure);
		}
	}

	private JobRow job(ResultSet rows, int ignored) throws SQLException {
		return new JobRow(rows.getObject("id", UUID.class),
				rows.getObject("owner_id", UUID.class),
				rows.getObject("client_request_id", UUID.class),
				ExtractionJobOperation.valueOf(rows.getString("operation")),
				rows.getObject("parent_job_id", UUID.class),
				rows.getString("effective_hmac_key_id"), rows.getBytes("effective_hmac"),
				rows.getObject("frozen_device_id", UUID.class),
				rows.getObject("frozen_device_generation", Long.class),
				rows.getObject("frozen_grant_id", UUID.class),
				rows.getObject("frozen_grant_generation", Long.class),
				rows.getString("status"), rows.getInt("attempt_count"), instant(rows, "accepted_at"),
				rows.getLong("processing_fence"), instant(rows, "processing_deadline_at"),
				instant(rows, "expires_at"), instant(rows, "provider_dispatch_started_at"),
				instant(rows, "lease_until"), new ExtractionDataCipher.Envelope(
						rows.getString("url_key_id"), rows.getBytes("url_nonce"),
						rows.getBytes("url_ciphertext")), com.pinpop.extractionjob.domain.ExtractionResultProfile.valueOf(rows.getString("result_profile")),rows.getObject("data_epoch",UUID.class),
                        rows.getString("source_platform"));
	}

	private Instant databaseNow() {
		return this.jdbc.sql("select clock_timestamp()")
				.query((rows, ignored) -> instant(rows, 1)).single()
				.truncatedTo(ChronoUnit.MICROS);
	}

	private String randomBase64Url(int bytes) {
		byte[] value = new byte[bytes];
		this.random.nextBytes(value);
		try {
			return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
		}
		finally {
			java.util.Arrays.fill(value, (byte) 0);
		}
	}

	private static byte[] sha256(byte[] value) {
		try { return MessageDigest.getInstance("SHA-256").digest(value); }
		catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
	}

	private static Instant min(Instant one, Instant two) { return one.isBefore(two) ? one : two; }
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

	private record JobRow(UUID id, UUID ownerId, UUID clientRequestId,
			ExtractionJobOperation operation, UUID parentJobId,
			String effectiveHmacKeyId, byte[] effectiveHmac,
			UUID frozenDeviceId, Long frozenDeviceGeneration,
			UUID frozenGrantId, Long frozenGrantGeneration,
			String status, int attemptCount, Instant acceptedAt,
			long processingFence, Instant processingDeadlineAt, Instant expiresAt,
			Instant providerDispatchStartedAt, Instant leaseUntil,
			ExtractionDataCipher.Envelope urlEnvelope, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile,UUID dataEpoch,String sourcePlatform) {
        boolean tiktok() { return "TIKTOK".equals(sourcePlatform); }
        boolean youtube() { return "YOUTUBE".equals(sourcePlatform); }
    }
	private record Device(UUID id, long generation) { }
	public record StoredEnvelope(String schemaVersion,
			ExtractionJobWorkerStore.Selection selection,
			String sourceContentSha256, String extractionContractSha256,
			String extractionOutputSha256,
			String providerSnapshotObservedAt) { }
}
