package com.pinpop.placeenrichment.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.EnumMap;
import java.util.Map;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.OutboxStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import com.pinpop.placeenrichment.domain.persistence.CanonicalJson;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SourceKind;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.RetrievalMethod;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Plain JDBC implementation over the single existing runtime. It creates neither a transaction nor
 * a connection pool; every multi-statement operation must be called inside the owning Work's primary
 * transaction.
 */
public final class JdbcPlaceEnrichmentPersistenceAdapter implements
		PlaceEnrichmentSchedulingPersistencePort,
		PlaceEnrichmentOutboxPersistencePort,
		PlaceEnrichmentJobPersistencePort,
		PlaceEnrichmentResultPersistencePort {

	private static final int OUTBOX_BATCH_SIZE = 32;

	private static final int OUTBOX_LEASE_SECONDS = 30;

	private static final int PROCESSING_LEASE_SECONDS = 240;

	private static final int MAX_PUBLISH_ATTEMPT_COUNT = Integer.MAX_VALUE;

	private static final ObjectMapper CALL_JSON = new ObjectMapper();

	private final JdbcClient jdbc;
    private final com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext traces;

	public JdbcPlaceEnrichmentPersistenceAdapter(JdbcClient jdbc) {
		this(jdbc, com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.none());
    }

    public JdbcPlaceEnrichmentPersistenceAdapter(JdbcClient jdbc, com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext traces) {
        this.traces=Objects.requireNonNull(traces);
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public Instant databaseNow() {
		return this.jdbc.sql("select date_trunc('second', transaction_timestamp())")
				.query((rows, rowNumber) -> instant(rows, 1))
				.single();
	}

	private Instant databaseClockNow() {
		return this.jdbc.sql("select date_trunc('second', clock_timestamp())")
				.query((rows, rowNumber) -> instant(rows, 1))
				.single();
	}

	@Override
	public boolean hasMapFirstLease(UUID jobId, long fence, UUID token) {
		return this.jdbc.sql("""
				select exists(select 1 from pinpop.place_enrichment_jobs
				where id = :job and enrichment_version = 2 and status = 'PROCESSING'
				  and processing_fence = :fence and processing_token = :token
				  and processing_until > clock_timestamp() + interval '6 seconds')
				""").param("job", jobId).param("fence", fence).param("token", token)
				.query(Boolean.class).single();
	}

	@Override
	public CallReservation reserveMapFirstCall(UUID jobId, long fence, UUID token,
			MapFirstCallObservation.Stage stage) {
		Objects.requireNonNull(stage, "stage");
		Optional<Integer> ordinal = this.jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set provider_call_count = provider_call_count + 1,
				    provider_call_observations = provider_call_observations || jsonb_build_array(
				      jsonb_build_object('stage', cast(:stage as text), 'outcome', 'UNKNOWN',
				        'durationMillis', 0, 'actualCallCount', null, 'tavilyCredits', null,
				        'promptTokens', null, 'outputTokens', null, 'totalTokens', null,
				        'thinkingTokens', null)),
				    updated_at = date_trunc('second', clock_timestamp())
				where id = :job and enrichment_version = 2 and status = 'PROCESSING'
				  and processing_fence = :fence and processing_token = :token
				  and processing_until > clock_timestamp() + interval '6 seconds'
				  and provider_call_count < case
                    when to_jsonb(place_enrichment_jobs)->>'description_policy_version' = 'map-first-description.v1' then 16 else 15 end
                  and (
                    (cast(:stage as text) = 'MODEL_DESCRIPTION'
                      and to_jsonb(place_enrichment_jobs)->>'description_policy_version' = 'map-first-description.v1'
                      and jsonb_array_length(jsonb_path_query_array(provider_call_observations,
                        '$[*] ? (@.stage == "MODEL_DESCRIPTION")')) = 0)
                    or (cast(:stage as text) <> 'MODEL_DESCRIPTION'
                      and provider_call_count - jsonb_array_length(jsonb_path_query_array(provider_call_observations,
                        '$[*] ? (@.stage == "MODEL_DESCRIPTION")')) < 15
                      and (coalesce(to_jsonb(place_enrichment_jobs)->>'description_policy_version', '') <> 'map-first-description.v1'
                        or case when cast(:stage as text) like 'TAVILY_%'
                        then jsonb_array_length(jsonb_path_query_array(provider_call_observations,
                          '$[*] ? (@.stage like_regex "^TAVILY_")')) < 6
                        else jsonb_array_length(jsonb_path_query_array(provider_call_observations,
                          '$[*] ? (@.stage like_regex "^MODEL_" && @.stage != "MODEL_DESCRIPTION")')) < 9 end)))
				returning provider_call_count - 1
				""").param("stage", stage.name()).param("job", jobId)
				.param("fence", fence).param("token", token).query(Integer.class).optional();
		if (ordinal.isPresent()) {
			return new CallReservation(CallReservationStatus.RESERVED, ordinal.get());
		}
		return new CallReservation(hasMapFirstLease(jobId, fence, token)
				? CallReservationStatus.CALL_LIMIT : CallReservationStatus.FENCE_LOST, -1);
	}

	@Override
	public boolean completeMapFirstCall(UUID jobId, long fence, UUID token, int ordinal,
			MapFirstCallObservation observation) {
		Objects.requireNonNull(observation, "observation");
		if (ordinal < 0 || ordinal >= 16) {
			throw new IllegalArgumentException("call ordinal outside the job cap");
		}
		String json;
		try {
			json = CALL_JSON.writeValueAsString(observation);
		}
		catch (JacksonException failure) {
			throw failure();
		}
		return this.jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set provider_call_observations = jsonb_set(provider_call_observations,
				      array[cast(:ordinal as text)], cast(:observation as jsonb), false),
				    updated_at = date_trunc('second', clock_timestamp())
				where id = :job and enrichment_version = 2 and status = 'PROCESSING'
				  and processing_fence = :fence and processing_token = :token
				  and processing_until > clock_timestamp()
				  and provider_call_count > :ordinal
				  and provider_call_observations -> :ordinal ->> 'stage' = :stage
				  and provider_call_observations -> :ordinal ->> 'outcome' = 'UNKNOWN'
				""").param("job", jobId).param("fence", fence).param("token", token)
				.param("ordinal", ordinal).param("stage", observation.stage().name())
				.param("observation", json).update() == 1;
	}

	@Override
	public Optional<ProviderObservation> findCurrentProviderObservation(UUID jobId) {
		Objects.requireNonNull(jobId, "jobId");
		return this.jdbc.sql("""
				select job.id as job_id, place.id as provider_place_fk,
				       snapshot.id as provider_snapshot_id, place.provider_place_id,
				       snapshot.place_name, snapshot.road_address_name,
				       snapshot.address_name, snapshot.category_name, snapshot.place_url
				from pinpop.place_enrichment_jobs job
				join pinpop.provider_places place
				  on place.id = job.provider_place_fk and place.provider = 'KAKAO'
				join pinpop.provider_place_snapshots snapshot
				  on snapshot.provider_place_fk = place.id
				 and snapshot.id = place.current_snapshot_id
				where job.id = :job_id
				  and coalesce(snapshot.road_address_name, snapshot.address_name) is not null
				  and snapshot.place_url = 'https://place.map.kakao.com/' || place.provider_place_id
				""")
				.param("job_id", jobId)
				.query((rows, rowNumber) -> new ProviderObservation(
						rows.getObject("job_id", UUID.class),
						rows.getObject("provider_place_fk", UUID.class),
						rows.getObject("provider_snapshot_id", UUID.class),
						rows.getString("provider_place_id"),
						rows.getString("place_name"),
						rows.getString("road_address_name"),
						rows.getString("address_name"),
						rows.getString("category_name"),
						rows.getString("place_url")))
				.optional();
	}

	@Override
	public ScheduleResult schedule(ScheduleCommand command) {
		Objects.requireNonNull(command, "command");
		Instant now = databaseNow();
        // Legacy constructors deliberately omit the new column, including on pre-V28 runtimes.
        boolean description = command.descriptionPolicyVersion() != null;
        String originTraceparent = persistableOrigin(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.capture(traces));
        var insert = this.jdbc.sql("""
				insert into pinpop.place_enrichment_jobs (
				  id, provider_place_fk, enrichment_version, %s status, requested_at,
				  attempt_count, processing_fence, created_at, updated_at%s
				)
				select :job_id, place.id, :enrichment_version, %s 'PENDING', :requested_at,
				  0, 0, :created_at, :updated_at%s
				from pinpop.provider_places place
				where place.id = :provider_place_fk and place.provider = 'KAKAO'
				on conflict (provider_place_fk, enrichment_version) do nothing
				returning id
				""".formatted(description ? "description_policy_version," : "", originTraceparent == null ? "" : ", origin_traceparent",
                    description ? ":description_policy," : "", originTraceparent == null ? "" : ", :origin_traceparent"))
				.param("origin_traceparent", originTraceparent, java.sql.Types.VARCHAR)
                .param("job_id", command.jobId())
				.param("provider_place_fk", command.providerPlaceId())
				.param("enrichment_version", command.enrichmentVersion())
				.param("requested_at", timestamp(now))
				.param("created_at", timestamp(now))
				.param("updated_at", timestamp(now));
        if (description) insert.param("description_policy", command.descriptionPolicyVersion());
        Optional<UUID> inserted = insert.query(UUID.class).optional();
		if (inserted.isPresent()) {
			int outbox = this.jdbc.sql("""
					insert into pinpop.place_enrichment_outbox (
					  id, job_id, event_type, status, publish_attempt_count,
					  requested_at, created_at, updated_at
					) values (
					  :id, :job_id, 'PLACE_ENRICHMENT_REQUESTED_V1', 'PENDING', 0,
					  :requested_at, :created_at, :updated_at
					)
					""")
					.param("id", command.outboxId())
					.param("job_id", command.jobId())
					.param("requested_at", timestamp(now))
					.param("created_at", timestamp(now))
					.param("updated_at", timestamp(now))
					.update();
			if (outbox != 1) {
				throw failure();
			}
			return new ScheduleResult(
					Admission.WINNER, command.jobId(), command.outboxId(), now);
		}

		return this.jdbc.sql("""
				select job.id as job_id, outbox.id as outbox_id, job.requested_at
				from pinpop.place_enrichment_jobs job
				join pinpop.place_enrichment_outbox outbox on outbox.job_id = job.id
				where job.provider_place_fk = :provider_place_fk
				  and job.enrichment_version = :enrichment_version
				  and outbox.event_type = 'PLACE_ENRICHMENT_REQUESTED_V1'
				  and outbox.requested_at = job.requested_at
				""")
				.param("provider_place_fk", command.providerPlaceId())
				.param("enrichment_version", command.enrichmentVersion())
				.query((rows, rowNumber) -> new ScheduleResult(
						Admission.EXISTING,
						rows.getObject("job_id", UUID.class),
						rows.getObject("outbox_id", UUID.class),
						instant(rows, "requested_at")))
				.optional()
				.orElseThrow(JdbcPlaceEnrichmentPersistenceAdapter::failure);
	}

	@Override
	public List<ClaimedOutbox> claimBatch(UUID claimToken) {
		Objects.requireNonNull(claimToken, "claimToken");
		return this.jdbc.sql("""
				with clock as (
				  select date_trunc('second', transaction_timestamp()) as now
				), candidates as (
				  select outbox.id
				  from pinpop.place_enrichment_outbox outbox, clock
				  where outbox.status = 'PENDING'
				     or (outbox.status = 'CLAIMED' and outbox.claim_until <= clock.now)
				  order by outbox.created_at, outbox.id
				  for update of outbox skip locked
				  limit :batch_size
				), claimed as (
				  update pinpop.place_enrichment_outbox outbox
				  set status = 'CLAIMED', claim_token = :claim_token,
				      claim_until = clock.now + make_interval(secs => :lease_seconds),
				      published_at = null, updated_at = clock.now
				  from candidates, clock
				  where outbox.id = candidates.id
				  returning outbox.*
				)
				select claimed.id as outbox_id, claimed.job_id,
				  job.provider_place_fk, place.provider_place_id,
				  claimed.requested_at, claimed.claim_token, claimed.claim_until,
				  claimed.publish_attempt_count, to_jsonb(job)->>'origin_traceparent' as origin_traceparent
				from claimed
				join pinpop.place_enrichment_jobs job on job.id = claimed.job_id
				join pinpop.provider_places place on place.id = job.provider_place_fk
				order by claimed.created_at, claimed.id
				""")
				.param("batch_size", OUTBOX_BATCH_SIZE)
				.param("claim_token", claimToken)
				.param("lease_seconds", OUTBOX_LEASE_SECONDS)
				.query(JdbcPlaceEnrichmentPersistenceAdapter::claimedOutbox)
				.list();
	}

	@Override
	public Renewal renewForPublish(UUID outboxId, UUID claimToken) {
		Objects.requireNonNull(outboxId, "outboxId");
		Objects.requireNonNull(claimToken, "claimToken");
		Optional<Boolean> requestedAtMatches = this.jdbc.sql("""
				select outbox.requested_at = job.requested_at
				from pinpop.place_enrichment_outbox outbox
				join pinpop.place_enrichment_jobs job on job.id = outbox.job_id
				where outbox.id = :outbox_id and outbox.status = 'CLAIMED'
				  and outbox.claim_token = :claim_token
				for update of outbox
				""")
				.param("outbox_id", outboxId)
				.param("claim_token", claimToken)
				.query(Boolean.class)
				.optional();
		if (requestedAtMatches.isEmpty()) {
			return new Renewal(RenewalStatus.STALE_OR_EXPIRED, null);
		}
		if (!requestedAtMatches.get()) {
			return new Renewal(RenewalStatus.REQUESTED_AT_MISMATCH, null);
		}
		Optional<ClaimedOutbox> renewed = this.jdbc.sql("""
				with clock as (
				  select date_trunc('second', transaction_timestamp()) as now
				), renewed as (
				  update pinpop.place_enrichment_outbox outbox
				  set claim_until = clock.now + make_interval(secs => :lease_seconds),
				      publish_attempt_count = case
				        when outbox.publish_attempt_count < :max_count
				          then outbox.publish_attempt_count + 1
				        else :max_count end,
				      updated_at = clock.now
				  from clock
				  where outbox.id = :outbox_id and outbox.status = 'CLAIMED'
				    and outbox.claim_token = :claim_token and outbox.claim_until > clock.now
				  returning outbox.*
				)
				select renewed.id as outbox_id, renewed.job_id,
				  job.provider_place_fk, place.provider_place_id,
				  renewed.requested_at, renewed.claim_token, renewed.claim_until,
				  renewed.publish_attempt_count, to_jsonb(job)->>'origin_traceparent' as origin_traceparent
				from renewed
				join pinpop.place_enrichment_jobs job on job.id = renewed.job_id
				join pinpop.provider_places place on place.id = job.provider_place_fk
				""")
				.param("lease_seconds", OUTBOX_LEASE_SECONDS)
				.param("max_count", MAX_PUBLISH_ATTEMPT_COUNT)
				.param("outbox_id", outboxId)
				.param("claim_token", claimToken)
				.query(JdbcPlaceEnrichmentPersistenceAdapter::claimedOutbox)
				.optional();
		return renewed.map(claim -> new Renewal(RenewalStatus.RENEWED, claim))
				.orElseGet(() -> new Renewal(RenewalStatus.STALE_OR_EXPIRED, null));
	}

	@Override
	public boolean markPublished(UUID outboxId, UUID claimToken) {
		Objects.requireNonNull(outboxId, "outboxId");
		Objects.requireNonNull(claimToken, "claimToken");
		return this.jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set status = 'PUBLISHED', claim_token = null, claim_until = null,
				    published_at = date_trunc('second', transaction_timestamp()),
				    updated_at = date_trunc('second', transaction_timestamp())
				where id = :outbox_id and status = 'CLAIMED' and claim_token = :claim_token
				""")
				.param("outbox_id", outboxId)
				.param("claim_token", claimToken)
				.update() == 1;
	}

	@Override
	public Optional<Job> find(UUID jobId, boolean forUpdate) {
		Objects.requireNonNull(jobId, "jobId");
		String lock = forUpdate ? " for update of job" : "";
		return this.jdbc.sql("""
				select job.*, place.provider_place_id
				from pinpop.place_enrichment_jobs job
				join pinpop.provider_places place on place.id = job.provider_place_fk
				where job.id = :job_id
				""" + lock)
				.param("job_id", jobId)
				.query(JdbcPlaceEnrichmentPersistenceAdapter::job)
				.optional();
	}

	@Override
	public List<Attempt> attempts(UUID jobId, boolean forUpdate) {
		Objects.requireNonNull(jobId, "jobId");
		String lock = forUpdate ? " for update" : "";
		return this.jdbc.sql("""
				select * from pinpop.place_enrichment_attempts
				where job_id = :job_id order by attempt_no
				""" + lock)
				.param("job_id", jobId)
				.query(JdbcPlaceEnrichmentPersistenceAdapter::attempt)
				.list();
	}

	@Override
	public Optional<AttemptLease> claimDue(
			UUID jobId, UUID attemptId, UUID processingToken) {
		Objects.requireNonNull(attemptId, "attemptId");
		Objects.requireNonNull(processingToken, "processingToken");
		Job current = find(jobId, true).orElse(null);
		Instant now = databaseClockNow();
		if (current == null || !isClaimable(current, now)) {
			return Optional.empty();
		}
		List<Attempt> history = attempts(jobId, true);
		if (!historicalSequenceMatches(current, history)) {
			throw failure();
		}
		if (current.status() == JobStatus.RETRY_WAIT) {
			Attempt last = history.getLast();
			if (last.retryNotBefore() == null
					|| !last.retryNotBefore().equals(current.nextAttemptAt())
					|| (last.status() != AttemptStatus.RETRY_PENDING
							&& last.status() != AttemptStatus.RETRY_PUBLISHED
							&& last.status() != AttemptStatus.ABANDONED)) {
				throw failure();
			}
			if (last.status() == AttemptStatus.RETRY_PENDING) {
				return Optional.empty();
			}
		}
		if (!claimHistoryMatches(current, history)) {
			throw failure();
		}
		int attemptNumber = current.attemptCount() + 1;
		long fence = current.processingFence() + 1;
		Instant until = now.plusSeconds(PROCESSING_LEASE_SECONDS);
		int updated = this.jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set status = 'PROCESSING', next_attempt_at = null,
				    attempt_count = :attempt_count, processing_fence = :processing_fence,
				    processing_token = :processing_token, processing_until = :processing_until,
				    terminal_reason = null, terminal_at = null, updated_at = :updated_at
				where id = :job_id and status = :current_status
				  and attempt_count = :current_attempt_count
				  and processing_fence = :current_fence
				""")
				.param("attempt_count", attemptNumber)
				.param("processing_fence", fence)
				.param("processing_token", processingToken)
				.param("processing_until", timestamp(until))
				.param("updated_at", timestamp(now))
				.param("job_id", jobId)
				.param("current_status", current.status().name())
				.param("current_attempt_count", current.attemptCount())
				.param("current_fence", current.processingFence())
				.update();
		if (updated == 0) {
			return Optional.empty();
		}
		int inserted = this.jdbc.sql("""
				insert into pinpop.place_enrichment_attempts (
				  id, job_id, attempt_no, processing_fence, processing_token,
				  status, started_at
				) values (
				  :id, :job_id, :attempt_no, :processing_fence, :processing_token,
				  'PROCESSING', :started_at
				)
				""")
				.param("id", attemptId)
				.param("job_id", jobId)
				.param("attempt_no", attemptNumber)
				.param("processing_fence", fence)
				.param("processing_token", processingToken)
				.param("started_at", timestamp(now))
				.update();
		if (inserted != 1) {
			throw failure();
		}
		Job claimed = find(jobId, false).orElseThrow(
				JdbcPlaceEnrichmentPersistenceAdapter::failure);
		Attempt attempt = attempts(jobId, false).getLast();
		return Optional.of(new AttemptLease(claimed, attempt, now));
	}

	@Override
	public ExpiredRecovery recoverExpired(UUID jobId) {
		Job current = find(jobId, true).orElse(null);
		Instant now = databaseClockNow();
		if (current == null || current.status() != JobStatus.PROCESSING
				|| current.processingUntil().isAfter(now)) {
			return new ExpiredRecovery(RecoveryStatus.NOT_EXPIRED, current, null);
		}
		List<Attempt> history = attempts(jobId, true);
		if (!processingHistoryMatches(current, history)) {
			throw failure();
		}
		Attempt last = history.getLast();
		Instant retryAt = last.attemptNumber() < 3 ? now.plusSeconds(60) : null;
		int attemptUpdated = this.jdbc.sql("""
				update pinpop.place_enrichment_attempts
				set status = 'ABANDONED', finished_at = :finished_at,
				    retry_not_before = :retry_not_before,
				    reason = 'PROCESSING_LEASE_EXPIRED'
				where id = :attempt_id and status = 'PROCESSING'
				  and processing_fence = :processing_fence
				  and processing_token = :processing_token
				""")
				.param("finished_at", timestamp(now))
				.param("retry_not_before", retryAt == null ? null : timestamp(retryAt))
				.param("attempt_id", last.id())
				.param("processing_fence", current.processingFence())
				.param("processing_token", current.processingToken())
				.update();
		if (attemptUpdated != 1) {
			throw failure();
		}
		RecoveryStatus outcome;
		if (last.attemptNumber() < 3) {
			updateJobAfterProcessing(
					current, JobStatus.RETRY_WAIT, retryAt, null, null, now);
			outcome = RecoveryStatus.RETRY_WAIT;
		}
		else {
			updateJobAfterProcessing(
					current, JobStatus.FAILED, null,
					JobTerminalReason.ATTEMPT_EXHAUSTED, now, now);
			outcome = RecoveryStatus.FAILED_EXHAUSTED;
		}
		Job recovered = find(jobId, false).orElseThrow(
				JdbcPlaceEnrichmentPersistenceAdapter::failure);
		Attempt abandoned = attempts(jobId, false).getLast();
		return new ExpiredRecovery(outcome, recovered, abandoned);
	}

	@Override
	public boolean markRetryPending(RetryPending transition) {
		Objects.requireNonNull(transition, "transition");
		if (!isRetryable(transition.reason())) {
			throw new IllegalArgumentException("retry pending requires a retryable reason");
		}
		Job current = find(transition.jobId(), true).orElse(null);
		Instant now = databaseClockNow();
		if (!matchesProcessing(current, transition.processingFence(), transition.processingToken(), now)
				|| current.attemptCount() >= 3) {
			return false;
		}
		if (!processingHistoryMatches(current, attempts(transition.jobId(), true))) {
			throw failure();
		}
		Instant retryAt = now.plusSeconds(transition.retryDelaySeconds());
		int attemptUpdated = this.jdbc.sql("""
				update pinpop.place_enrichment_attempts
				set status = 'RETRY_PENDING', finished_at = :finished_at,
				    retry_not_before = :retry_not_before, reason = :reason
				where job_id = :job_id and processing_fence = :processing_fence
				  and processing_token = :processing_token and status = 'PROCESSING'
				""")
				.param("finished_at", timestamp(now))
				.param("retry_not_before", timestamp(retryAt))
				.param("reason", transition.reason().name())
				.param("job_id", transition.jobId())
				.param("processing_fence", transition.processingFence())
				.param("processing_token", transition.processingToken())
				.update();
		if (attemptUpdated != 1) {
			throw failure();
		}
		updateJobAfterProcessing(current, JobStatus.RETRY_WAIT, retryAt, null, null, now);
		return true;
	}

	@Override
	public boolean markRetryPublished(UUID jobId, long processingFence) {
		return this.jdbc.sql("""
				update pinpop.place_enrichment_attempts
				set status = 'RETRY_PUBLISHED'
				where job_id = :job_id and processing_fence = :processing_fence
				  and status = 'RETRY_PENDING'
				""")
				.param("job_id", jobId)
				.param("processing_fence", processingFence)
				.update() == 1;
	}

	@Override
	public boolean markFailed(FailedTransition transition) {
		Objects.requireNonNull(transition, "transition");
		Job current = find(transition.jobId(), true).orElse(null);
		Instant now = databaseClockNow();
		if (!matchesProcessing(current, transition.processingFence(), transition.processingToken(), now)) {
			return false;
		}
		if (!processingHistoryMatches(current, attempts(transition.jobId(), true))) {
			throw failure();
		}
		int attemptUpdated = this.jdbc.sql("""
				update pinpop.place_enrichment_attempts
				set status = :status, finished_at = :finished_at,
				    retry_not_before = null, reason = :reason
				where job_id = :job_id and processing_fence = :processing_fence
				  and processing_token = :processing_token and status = 'PROCESSING'
				""")
				.param("status", transition.attemptStatus().name())
				.param("finished_at", timestamp(now))
				.param("reason", transition.attemptReason().name())
				.param("job_id", transition.jobId())
				.param("processing_fence", transition.processingFence())
				.param("processing_token", transition.processingToken())
				.update();
		if (attemptUpdated != 1) {
			throw failure();
		}
		updateJobAfterProcessing(
				current, JobStatus.FAILED, null, transition.jobReason(), now, now);
		return true;
	}

	@Override
	public boolean persist(TerminalResult result) {
		Objects.requireNonNull(result, "result");
		Job current = find(result.jobId(), true).orElse(null);
		Instant now = databaseClockNow();
		if (!matchesProcessing(current, result.processingFence(), result.processingToken(), now)) {
			return false;
		}
		if (!processingHistoryMatches(current, attempts(result.jobId(), true))) {
			throw failure();
		}
		if (result.mapFirst() != null) {
			MapFirstSnapshot snapshot = result.mapFirst();
			if (current.enrichmentVersion() != 2 || !current.providerPlaceId().equals(snapshot.providerPlaceId())
					|| now.isBefore(snapshot.researchedAt())) throw failure();
			insertMapFirst(snapshot, now);
		}
		else {
			PlaceEnrichmentAggregate aggregate = result.aggregate();
			if (current.enrichmentVersion() != 1 || !current.providerPlaceId().equals(aggregate.providerPlaceId())
					|| now.isBefore(aggregate.researchedAt())) throw failure();
			insertSnapshot(aggregate, now);
			insertFacts(aggregate, now);
			insertCitations(aggregate, now);
			insertFactSources(aggregate);
			insertSummaryItems(aggregate, now);
			insertSummaryFactLinks(aggregate);
			insertSummaryCitationLinks(aggregate);
		}

		int attemptUpdated = this.jdbc.sql("""
				update pinpop.place_enrichment_attempts
				set status = :status, finished_at = :finished_at,
				    retry_not_before = null, reason = :reason
				where job_id = :job_id and processing_fence = :processing_fence
				  and processing_token = :processing_token and status = 'PROCESSING'
				""")
				.param("status", result.attemptStatus().name())
				.param("finished_at", timestamp(now))
				.param("reason", result.attemptReason() == null
						? null : result.attemptReason().name())
				.param("job_id", result.jobId())
				.param("processing_fence", result.processingFence())
				.param("processing_token", result.processingToken())
				.update();
		if (attemptUpdated != 1) {
			throw failure();
		}
		JobStatus terminal = result.attemptStatus() == AttemptStatus.SUCCEEDED
				? JobStatus.READY : JobStatus.PARTIAL;
		updateJobAfterProcessing(
				current, terminal, null, terminal == JobStatus.READY ? null
						: JobTerminalReason.valueOf(result.attemptReason().name()), now, now);
		return true;
	}

	private void insertMapFirst(MapFirstSnapshot snapshot, Instant now) {
		boolean ready = snapshot.status().equals("READY");
		boolean general = snapshot.facts().stream().anyMatch(f -> f.field() != Field.BUSINESS_HOURS)
				|| !snapshot.keywords().isEmpty();
		boolean hours = snapshot.facts().stream().anyMatch(f -> f.field() == Field.BUSINESS_HOURS);
		this.jdbc.sql("""
				insert into pinpop.place_enrichment_snapshots
				(id, job_id, provider_place_fk, enrichment_version, status, general_facts_status,
				 business_hours_status, researched_at, partial_reason, created_at, schema_version,
				 summary_policy_version, provider_adapter_version, map_first_metadata)
				values (:id, :job, :place, 2, :status, :general, :hours, :observed, :reason,
				 :created, 'place-enrichment-map-first-snapshot.v1', 'map-first-completion.v1',
				 'map-first-worker.v1', cast(:metadata as jsonb))
				""").param("id", snapshot.id()).param("job", snapshot.jobId())
				.param("place", snapshot.providerPlaceId()).param("status", snapshot.status())
				.param("general", general ? "AVAILABLE" : "NOT_FOUND")
				.param("hours", hours ? "AVAILABLE" : "NOT_FOUND")
				.param("observed", timestamp(snapshot.researchedAt())).param("created", timestamp(now))
				.param("reason", ready ? null : "VALID_SUBSET_ONLY")
				.param("metadata", mapFirstMetadata(snapshot))
				.update();
		int citationOrdinal = 0;
		for (MapFirstSnapshot.Citation citation : snapshot.citations()) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_citations
					(id, snapshot_id, enrichment_version, citation_ordinal, source_kind, retrieval_method,
					 source_url, source_title, published_at, observed_at, citation_digest, created_at)
					values (:id, :snapshot, 2, :ordinal, :kind, :method, :url, :title,
					 :published, :observed, :digest, :created)
					""").param("id", citation.id()).param("snapshot", snapshot.id())
					.param("ordinal", citationOrdinal++).param("kind", citation.sourceKind())
					.param("method", citation.retrievalMethod()).param("url", citation.sourceUrl())
					.param("title", citation.sourceTitle()).param("published", citation.publishedAt() == null ? null : timestamp(citation.publishedAt()))
					.param("observed", timestamp(citation.observedAt())).param("created", timestamp(now))
					.param("digest", CanonicalJson.citationDigest(SourceKind.valueOf(citation.sourceKind()),
							RetrievalMethod.valueOf(citation.retrievalMethod()), citation.sourceUrl(), citation.sourceTitle(),
							citation.publishedAt(), citation.observedAt())).update();
		}
		Map<FactType, Integer> ordinals = new EnumMap<>(FactType.class);
		for (MapFirstSnapshot.Fact fact : snapshot.facts()) {
			FactType type = switch (fact.field()) {
				case MENU -> FactType.REPRESENTATIVE_MENU;
				case PRICE -> FactType.PRICE_RANGE;
				case PARKING -> FactType.PARKING;
				case BUSINESS_HOURS -> FactType.BUSINESS_HOURS;
				case FEATURE_REVIEW -> throw failure();
			};
			insertMapFirstFact(snapshot.id(), fact.id(), type, ordinals.merge(type, 1, Integer::sum) - 1,
					fact.value(), fact.citationIds(), now);
		}
		int ordinal = 0;
		for (MapFirstSnapshot.Keyword keyword : snapshot.keywords()) {
			insertMapFirstFact(snapshot.id(), keyword.id(), FactType.SIGNATURE_FEATURE, ordinal,
					keyword.text(), keyword.citationIds(), now);
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_summary_items
					(id, snapshot_id, enrichment_version, item_ordinal, topic, template_key, summary_text, keyword_values, created_at)
					values (:id, :snapshot, 2, :ordinal, 'SIGNATURE_FEATURE', 'map-first.keyword.v1', :text, :keywords, :created)
					""").param("id", keyword.id()).param("snapshot", snapshot.id()).param("ordinal", ordinal++)
					.param("text", keyword.text()).param("keywords", new String[] {keyword.text()})
					.param("created", timestamp(now)).update();
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_summary_item_facts (snapshot_id, summary_item_id, fact_id, fact_ordinal)
					values (:snapshot, :id, :id, 0)
					""").param("snapshot", snapshot.id()).param("id", keyword.id()).update();
			for (int i = 0; i < keyword.citationIds().size(); i++) {
				this.jdbc.sql("""
						insert into pinpop.place_enrichment_summary_item_citations (snapshot_id, summary_item_id, citation_id, citation_ordinal)
						values (:snapshot, :id, :citation, :ordinal)
						""").param("snapshot", snapshot.id()).param("id", keyword.id())
						.param("citation", keyword.citationIds().get(i)).param("ordinal", i).update();
			}
		}
	}

	private void insertMapFirstFact(UUID snapshot, UUID id, FactType type, int ordinal,
			String text, List<UUID> citations, Instant now) {
		String value = json(Map.of("text", text));
		this.jdbc.sql("""
				insert into pinpop.place_enrichment_facts
				(id, snapshot_id, enrichment_version, fact_type, fact_ordinal, fact_value, fact_digest, created_at)
				values (:id, :snapshot, 2, :type, :ordinal, cast(:value as jsonb), :digest, :created)
				""").param("id", id).param("snapshot", snapshot).param("type", type.name())
				.param("ordinal", ordinal).param("value", value).param("digest", CanonicalJson.factDigest(type, value))
				.param("created", timestamp(now)).update();
		for (int i = 0; i < citations.size(); i++) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_fact_sources (snapshot_id, fact_id, citation_id, citation_ordinal)
					values (:snapshot, :fact, :citation, :ordinal)
					""").param("snapshot", snapshot).param("fact", id).param("citation", citations.get(i)).param("ordinal", i).update();
		}
	}

	private static String json(Object value) {
		try { return CALL_JSON.writeValueAsString(value); }
		catch (JacksonException invalid) { throw failure(); }
	}

    private static String mapFirstMetadata(MapFirstSnapshot snapshot) {
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        metadata.put("conflicts", snapshot.conflicts()); metadata.put("warnings", snapshot.warnings());
        if (snapshot.descriptionGeneration() != null) metadata.put("descriptionGeneration", snapshot.descriptionGeneration());
        return json(metadata);
    }

	private void insertSnapshot(PlaceEnrichmentAggregate aggregate, Instant createdAt) {
		this.jdbc.sql("""
				insert into pinpop.place_enrichment_snapshots (
				  id, job_id, provider_place_fk, enrichment_version, status,
				  general_facts_status, business_hours_status, researched_at,
				  partial_reason, created_at
				) values (
				  :id, :job_id, :provider_place_fk, 1, :status,
				  :general_status, :hours_status, :researched_at,
				  :partial_reason, :created_at
				)
				""")
				.param("id", aggregate.snapshotId())
				.param("job_id", aggregate.jobId())
				.param("provider_place_fk", aggregate.providerPlaceId())
				.param("status", aggregate.status().name())
				.param("general_status", aggregate.generalFactsStatus().name())
				.param("hours_status", aggregate.businessHoursStatus().name())
				.param("researched_at", timestamp(aggregate.researchedAt()))
				.param("partial_reason", aggregate.partialReason() == null
						? null : aggregate.partialReason().name())
				.param("created_at", timestamp(createdAt))
				.update();
	}

	private void insertFacts(PlaceEnrichmentAggregate aggregate, Instant createdAt) {
		for (PlaceEnrichmentAggregate.Fact fact : aggregate.facts()) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_facts (
					  id, snapshot_id, fact_type, fact_ordinal,
					  fact_value, fact_digest, created_at
					) values (
					  :id, :snapshot_id, :fact_type, :fact_ordinal,
					  cast(:fact_value as jsonb), :fact_digest, :created_at
					)
					""")
					.param("id", fact.id())
					.param("snapshot_id", aggregate.snapshotId())
					.param("fact_type", fact.type().name())
					.param("fact_ordinal", fact.ordinal())
					.param("fact_value", fact.canonicalValueJson())
					.param("fact_digest", fact.digest())
					.param("created_at", timestamp(createdAt))
					.update();
		}
	}

	private void insertCitations(PlaceEnrichmentAggregate aggregate, Instant createdAt) {
		for (PlaceEnrichmentAggregate.Citation citation : aggregate.citations()) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_citations (
					  id, snapshot_id, citation_ordinal, source_kind, retrieval_method,
					  source_url, source_title, published_at, observed_at,
					  citation_digest, created_at
					) values (
					  :id, :snapshot_id, :citation_ordinal, :source_kind, :retrieval_method,
					  :source_url, :source_title, :published_at, :observed_at,
					  :citation_digest, :created_at
					)
					""")
					.param("id", citation.id())
					.param("snapshot_id", aggregate.snapshotId())
					.param("citation_ordinal", citation.ordinal())
					.param("source_kind", citation.sourceKind().name())
					.param("retrieval_method", citation.retrievalMethod().name())
					.param("source_url", citation.sourceUrl())
					.param("source_title", citation.sourceTitle())
					.param("published_at", citation.publishedAt() == null
							? null : timestamp(citation.publishedAt()))
					.param("observed_at", timestamp(citation.observedAt()))
					.param("citation_digest", citation.digest())
					.param("created_at", timestamp(createdAt))
					.update();
		}
	}

	private void insertFactSources(PlaceEnrichmentAggregate aggregate) {
		for (PlaceEnrichmentAggregate.FactSource link : aggregate.factSources()) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_fact_sources (
					  snapshot_id, fact_id, citation_id, citation_ordinal
					) values (:snapshot_id, :fact_id, :citation_id, :citation_ordinal)
					""")
					.param("snapshot_id", aggregate.snapshotId())
					.param("fact_id", link.factId())
					.param("citation_id", link.citationId())
					.param("citation_ordinal", link.ordinal())
					.update();
		}
	}

	private void insertSummaryItems(PlaceEnrichmentAggregate aggregate, Instant createdAt) {
		for (PlaceEnrichmentAggregate.SummaryItem item : aggregate.summaryItems()) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_summary_items (
					  id, snapshot_id, item_ordinal, topic, template_key,
					  summary_text, keyword_values, created_at
					) values (
					  :id, :snapshot_id, :item_ordinal, :topic, :template_key,
					  :summary_text, :keyword_values, :created_at
					)
					""")
					.param("id", item.id())
					.param("snapshot_id", aggregate.snapshotId())
					.param("item_ordinal", item.ordinal())
					.param("topic", item.topic().name())
					.param("template_key", item.templateKey())
					.param("summary_text", item.summaryText())
					.param("keyword_values", item.keywordValues().toArray(String[]::new))
					.param("created_at", timestamp(createdAt))
					.update();
		}
	}

	private void insertSummaryFactLinks(PlaceEnrichmentAggregate aggregate) {
		for (PlaceEnrichmentAggregate.SummaryItemFact link : aggregate.summaryItemFacts()) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_summary_item_facts (
					  snapshot_id, summary_item_id, fact_id, fact_ordinal
					) values (:snapshot_id, :summary_item_id, :fact_id, :fact_ordinal)
					""")
					.param("snapshot_id", aggregate.snapshotId())
					.param("summary_item_id", link.summaryItemId())
					.param("fact_id", link.factId())
					.param("fact_ordinal", link.ordinal())
					.update();
		}
	}

	private void insertSummaryCitationLinks(PlaceEnrichmentAggregate aggregate) {
		for (PlaceEnrichmentAggregate.SummaryItemCitation link
				: aggregate.summaryItemCitations()) {
			this.jdbc.sql("""
					insert into pinpop.place_enrichment_summary_item_citations (
					  snapshot_id, summary_item_id, citation_id, citation_ordinal
					) values (:snapshot_id, :summary_item_id, :citation_id, :citation_ordinal)
					""")
					.param("snapshot_id", aggregate.snapshotId())
					.param("summary_item_id", link.summaryItemId())
					.param("citation_id", link.citationId())
					.param("citation_ordinal", link.ordinal())
					.update();
		}
	}

	private void updateJobAfterProcessing(
			Job current,
			JobStatus status,
			Instant nextAttemptAt,
			JobTerminalReason terminalReason,
			Instant terminalAt,
			Instant updatedAt) {
		int updated = this.jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set status = :status, next_attempt_at = :next_attempt_at,
				    processing_token = null, processing_until = null,
				    terminal_reason = :terminal_reason, terminal_at = :terminal_at,
				    updated_at = :updated_at
				where id = :job_id and status = 'PROCESSING'
				  and processing_fence = :processing_fence
				  and processing_token = :processing_token
				""")
				.param("status", status.name())
				.param("next_attempt_at", nextAttemptAt == null ? null : timestamp(nextAttemptAt))
				.param("terminal_reason", terminalReason == null ? null : terminalReason.name())
				.param("terminal_at", terminalAt == null ? null : timestamp(terminalAt))
				.param("updated_at", timestamp(updatedAt))
				.param("job_id", current.id())
				.param("processing_fence", current.processingFence())
				.param("processing_token", current.processingToken())
				.update();
		if (updated != 1) {
			throw failure();
		}
		if (terminalAt != null) {
			this.jdbc.sql("""
				update pinpop.place_enrichment_research_requests
				set state = 'TERMINAL', request_id = null,
				    updated_at = date_trunc('second', transaction_timestamp())
				where job_id = :job
				""").param("job", current.id()).update();
		}
	}

	private boolean isClaimable(Job job, Instant now) {
		return job.attemptCount() < 3 && (job.status() == JobStatus.PENDING
				|| (job.status() == JobStatus.RETRY_WAIT
						&& !job.nextAttemptAt().isAfter(now)));
	}

	private boolean claimHistoryMatches(Job job, List<Attempt> history) {
		if (job.status() == JobStatus.PENDING) {
			return history.isEmpty();
		}
		if (history.isEmpty()) {
			return false;
		}
		Attempt last = history.getLast();
		return (last.status() == AttemptStatus.RETRY_PUBLISHED
				|| last.status() == AttemptStatus.ABANDONED)
				&& last.retryNotBefore() != null
				&& last.retryNotBefore().equals(job.nextAttemptAt());
	}

	private boolean processingHistoryMatches(Job job, List<Attempt> history) {
		if (!historicalSequenceMatches(job, history) || history.isEmpty()) {
			return false;
		}
		Attempt last = history.getLast();
		return last.status() == AttemptStatus.PROCESSING
				&& last.processingFence() == job.processingFence()
				&& last.processingToken().equals(job.processingToken());
	}

	private boolean historicalSequenceMatches(Job job, List<Attempt> history) {
		if (history.size() != job.attemptCount()) {
			return false;
		}
		for (int index = 0; index < history.size(); index++) {
			Attempt attempt = history.get(index);
			if (attempt.attemptNumber() != index + 1
					|| attempt.processingFence() != index + 1L
					|| (index < history.size() - 1
							&& attempt.status() != AttemptStatus.RETRY_PUBLISHED
							&& attempt.status() != AttemptStatus.ABANDONED)) {
				return false;
			}
		}
		return history.isEmpty() ? job.processingFence() == 0
				: history.getLast().processingFence() == job.processingFence();
	}

	private static boolean matchesProcessing(Job job, long fence, UUID token, Instant now) {
		return job != null && job.status() == JobStatus.PROCESSING
				&& job.processingFence() == fence && token.equals(job.processingToken())
				&& now.isBefore(job.processingUntil());
	}

	private static boolean isRetryable(AttemptReason reason) {
		return reason == AttemptReason.PROVIDER_TIMEOUT
				|| reason == AttemptReason.PROVIDER_RATE_LIMITED
				|| reason == AttemptReason.PROVIDER_SERVER_ERROR
				|| reason == AttemptReason.PROVIDER_TRANSPORT_UNAVAILABLE;
	}

	private static ClaimedOutbox claimedOutbox(ResultSet rows, int rowNumber)
			throws SQLException {
		return new ClaimedOutbox(
				rows.getObject("outbox_id", UUID.class),
				rows.getObject("job_id", UUID.class),
				rows.getObject("provider_place_fk", UUID.class),
				rows.getString("provider_place_id"),
				instant(rows, "requested_at"),
				rows.getObject("claim_token", UUID.class),
				instant(rows, "claim_until"),
				rows.getInt("publish_attempt_count"), rows.getString("origin_traceparent"));
	}

	private static Job job(ResultSet rows, int rowNumber) throws SQLException {
		return new Job(
				rows.getObject("id", UUID.class),
				rows.getObject("provider_place_fk", UUID.class),
				rows.getString("provider_place_id"),
				JobStatus.valueOf(rows.getString("status")),
				instant(rows, "requested_at"),
				instantOrNull(rows, "next_attempt_at"),
				rows.getInt("attempt_count"),
				rows.getLong("processing_fence"),
				rows.getObject("processing_token", UUID.class),
				instantOrNull(rows, "processing_until"),
				enumOrNull(JobTerminalReason.class, rows.getString("terminal_reason")),
				instantOrNull(rows, "terminal_at"),
				rows.getInt("enrichment_version"),
				optionalCallCount(rows), optionalDescriptionPolicy(rows));
	}

    private static String optionalDescriptionPolicy(ResultSet rows) throws SQLException {
        for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++)
            if ("description_policy_version".equals(rows.getMetaData().getColumnLabel(i))) return rows.getString(i);
        return null;
    }

	private static int optionalCallCount(ResultSet rows) throws SQLException {
		// Default-off legacy runtimes may still run on V6/V10 during the additive rollout.
		for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++)
			if ("provider_call_count".equals(rows.getMetaData().getColumnLabel(i))) return rows.getInt(i);
		return 0;
	}

	private static Attempt attempt(ResultSet rows, int rowNumber) throws SQLException {
		return new Attempt(
				rows.getObject("id", UUID.class),
				rows.getObject("job_id", UUID.class),
				rows.getInt("attempt_no"),
				rows.getLong("processing_fence"),
				rows.getObject("processing_token", UUID.class),
				AttemptStatus.valueOf(rows.getString("status")),
				instant(rows, "started_at"),
				instantOrNull(rows, "finished_at"),
				instantOrNull(rows, "retry_not_before"),
				enumOrNull(AttemptReason.class, rows.getString("reason")));
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value.atOffset(ZoneOffset.UTC);
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		return rows.getObject(column, OffsetDateTime.class).toInstant();
	}

	private static Instant instant(ResultSet rows, int column) throws SQLException {
		return rows.getObject(column, OffsetDateTime.class).toInstant();
	}

	private static Instant instantOrNull(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static <T extends Enum<T>> T enumOrNull(Class<T> type, String value) {
		return value == null ? null : Enum.valueOf(type, value);
	}

	private static PlaceEnrichmentPersistenceFailure failure() {
		return new PlaceEnrichmentPersistenceFailure();
	}
    // Older supported local schemas have no telemetry column. Never attempt a failing INSERT
    // and retry inside the business transaction. Deployments still migrate before app rollout.
    private Boolean traceOriginColumn;
    private synchronized String persistableOrigin(String captured) {
        if (captured == null) return null;
        if (traceOriginColumn == null) {
            traceOriginColumn = jdbc.sql("""
                select exists(select 1 from pg_catalog.pg_attribute
                  where attrelid = 'pinpop.place_enrichment_jobs'::regclass
                    and attname = 'origin_traceparent' and attnum > 0 and not attisdropped)
                """).query(Boolean.class).single();
        }
        return traceOriginColumn ? captured : null;
    }
}
