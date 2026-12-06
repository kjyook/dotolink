package com.pinpop.savedplacecard.infrastructure.visit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain JDBC adapter used only inside the bootstrap-owned visit transactions. */
public final class JdbcSavedPlaceVisitStore implements SavedPlaceVisitStore {

	private static final String PLAN_SCHEMA = "pinpop-saved-place-visit-plan.v1";

	private static final String RECORD_SCHEMA = "pinpop-saved-place-visit-record.v1";

	private final JdbcClient jdbc;

	public JdbcSavedPlaceVisitStore(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public Optional<StoredMutation> findMutation(UUID ownerId, byte[] idempotencyDigest) {
		return this.jdbc.sql("""
				select request.id as request_id, request.user_id as request_user_id,
				       request.card_id as request_card_id, request.action as request_action,
				       request.idempotency_key_digest, request.request_digest,
				       request.created_at as request_created_at,
                    to_jsonb(request)->>'data_epoch' receipt_epoch,to_jsonb(request)->>'neutral_rights_id' receipt_rights,
				       result.request_id as result_request_id,
				       result.user_id as result_user_id, result.card_id as result_card_id,
				       result.request_action as result_request_action,
				       result.response_schema_version, result.result_kind,
				       result.plan_id, result.plan_status, result.planned_for_date,
				       result.plan_revision, result.visit_record_id, result.visit_count,
				       result.last_visited_at, result.execution_status,
				       result.completed_plan_id, result.completed_plan_revision,
				       result.created_at as result_created_at
				from pinpop.user_place_visit_mutation_requests request
				left join pinpop.user_place_visit_mutation_results result
				  on result.request_id = request.id
				where request.user_id = :user_id
				  and request.idempotency_key_digest = :idempotency_key_digest
				""")
				.param("user_id", ownerId)
				.param("idempotency_key_digest", idempotencyDigest)
				.query((rows, rowNumber) -> storedMutation(rows))
				.optional();
	}

	@Override
	public boolean lockActiveCard(UUID ownerId, UUID cardId) {
		return this.jdbc.sql("""
				select id
				from pinpop.user_place_cards
				where id = :card_id and user_id = :user_id and storage_state = 'ACTIVE'
				for update
				""")
				.param("card_id", cardId)
				.param("user_id", ownerId)
				.query(UUID.class)
				.optional()
				.isPresent();
	}

    private static UUID nullableUuid(String value){return value==null?null:UUID.fromString(value);}
    @Override public String origin(UUID owner,UUID card){return jdbc.sql("select coalesce(to_jsonb(card)->>'place_origin','KAKAO') from pinpop.user_place_cards card where id=:card and user_id=:owner").param("owner",owner).param("card",card).query(String.class).optional().orElse(null);}
    @Override public boolean lockNeutralOwner(UUID owner){jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((r,n)->1).single();return lockOwner(owner);}
    @Override public boolean firstLifetimeNeutral(UUID owner,UUID reward){return !jdbc.sql("select exists(select 1 from pinpop.user_place_visit_records v join pinpop.user_place_cards c on c.id=v.card_id and c.user_id=v.user_id join pinpop.place_identities i on i.id=c.neutral_place_id and i.owner_id=c.user_id where v.user_id=:owner and i.reward_group_id=:reward)").param("owner",owner).param("reward",reward).query(Boolean.class).single();}
    @Override public boolean lockOwner(UUID ownerId) {
        return jdbc.sql("SELECT id FROM pinpop.auth_users WHERE id=:owner AND status='ACTIVE' FOR NO KEY UPDATE")
            .param("owner",ownerId).query(UUID.class).optional().isPresent();
    }
    @Override public Optional<Destination> destination(UUID ownerId, UUID cardId) {
        return jdbc.sql("""
            SELECT c.place_origin, c.provider_place_fk,
                   CASE WHEN c.place_origin='KAKAO' THEN s.latitude::text ELSE c.user_confirmed_latitude END AS latitude,
                   CASE WHEN c.place_origin='KAKAO' THEN s.longitude::text ELSE c.user_confirmed_longitude END AS longitude
            FROM pinpop.user_place_cards c
            LEFT JOIN pinpop.provider_places p ON p.id=c.provider_place_fk
            LEFT JOIN pinpop.provider_place_snapshots s ON s.id=p.current_snapshot_id AND s.provider_place_fk=p.id
            WHERE c.id=:card AND c.user_id=:owner AND c.storage_state='ACTIVE'
            """).param("card",cardId).param("owner",ownerId).query((rs,n) -> {
                UUID provider=rs.getObject("provider_place_fk",UUID.class);
                Double lat=coordinate(rs.getString("latitude")), lon=coordinate(rs.getString("longitude"));
                return new Destination(rs.getString("place_origin"), provider==null?cardId:provider,provider,
                    lat,lon);
            }).optional();
    }
    @Override public boolean todayRecorded(UUID ownerId, UUID cardId, Destination dest, LocalDate day) {
        if("NEUTRAL".equals(dest.kind()))return jdbc.sql("select exists(select 1 from pinpop.user_place_visit_daily_claims where user_id=:owner and place_kind='NEUTRAL' and place_key=:reward and visit_day=:day)").param("owner",ownerId).param("reward",dest.placeKey()).param("day",day).query(Boolean.class).single();
        return jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM pinpop.user_place_visit_daily_claims
                WHERE user_id=:owner AND place_kind=:kind AND place_key=:place AND visit_day=:day)
            OR EXISTS(SELECT 1 FROM pinpop.user_place_visit_records v
                JOIN pinpop.user_place_cards c ON c.id=v.card_id AND c.user_id=v.user_id
                WHERE v.user_id=:owner AND
                    ((:kind='KAKAO' AND c.provider_place_fk=:place) OR (:kind='USER_CONFIRMED' AND c.id=:card))
                    AND v.visited_at>=:start AND v.visited_at<:end)
            """).param("owner",ownerId).param("card",cardId).param("kind",dest.kind())
            .param("place",dest.placeKey()).param("day",day)
            .param("start",timestamp(day.atStartOfDay(java.time.ZoneId.of("Asia/Seoul")).toInstant()))
            .param("end",timestamp(day.plusDays(1).atStartOfDay(java.time.ZoneId.of("Asia/Seoul")).toInstant()))
            .query(Boolean.class).single();
    }
    @Override public void insertDailyClaim(UUID ownerId,UUID cardId,Destination dest,LocalDate day,UUID visitId,Instant anchor) {
        if("NEUTRAL".equals(dest.kind())){int changed=jdbc.sql("insert into pinpop.user_place_visit_daily_claims(user_id,place_kind,place_key,visit_day,card_id,visit_id,provider_place_fk,created_at,neutral_place_id,neutral_reward_group_id) values(:owner,'NEUTRAL',:reward,:day,:card,:visit,null,:at,:place,:reward)").param("owner",ownerId).param("reward",dest.placeKey()).param("day",day).param("card",cardId).param("visit",visitId).param("at",timestamp(anchor)).param("place",dest.neutralPlaceId()).update();if(changed!=1)throw new IllegalStateException("neutral daily claim unavailable");return;}
        int changed=jdbc.sql("""
            INSERT INTO pinpop.user_place_visit_daily_claims(user_id,place_kind,place_key,visit_day,card_id,visit_id,provider_place_fk,created_at)
            VALUES (:owner,:kind,:place,:day,:card,:visit,:provider,:at)
            """).param("owner",ownerId).param("kind",dest.kind()).param("place",dest.placeKey()).param("day",day)
            .param("card",cardId).param("visit",visitId).param("provider",dest.providerPlaceId()).param("at",timestamp(anchor)).update();
        if(changed!=1) throw new IllegalStateException("daily claim insertion failed");
    }

	@Override
	public Instant transactionTimestamp() {
		return this.jdbc.sql("select clock_timestamp()")
				.query((rows, rowNumber) -> instant(rows, 1))
				.single();
	}
    @Override public UUID firstLifetimeKakaoProvider(UUID ownerId, UUID cardId) {
        return jdbc.sql("""
            SELECT p.id FROM pinpop.user_place_cards c JOIN pinpop.provider_places p ON p.id=c.provider_place_fk
            WHERE c.id=:card AND c.user_id=:owner AND c.storage_state='ACTIVE' AND p.provider='KAKAO'
              AND NOT EXISTS (
                SELECT 1 FROM pinpop.user_place_visit_records v JOIN pinpop.user_place_cards historical ON historical.id=v.card_id
                WHERE v.user_id=:owner AND historical.user_id=:owner AND historical.provider_place_fk=p.id)
            """).param("owner", ownerId).param("card", cardId).query(UUID.class).optional().orElse(null);
    }

	@Override
	public ClaimResult claim(MutationRequest request) {
        if(request.dataEpoch()!=null)return jdbc.sql("insert into pinpop.user_place_visit_mutation_requests(id,user_id,card_id,action,idempotency_key_digest,request_digest,created_at,data_epoch,neutral_rights_id,contract_profile) values(:id,:owner,:card,:action,:key,:digest,:at,:epoch,:rights,'NAVER_V1') on conflict(user_id,idempotency_key_digest) do nothing returning id").param("id",request.requestId()).param("owner",request.ownerId()).param("card",request.cardId()).param("action",request.action().name()).param("key",request.idempotencyDigest()).param("digest",request.requestDigest()).param("at",timestamp(request.createdAt())).param("epoch",request.dataEpoch()).param("rights",request.neutralRightsId()).query(UUID.class).optional().isPresent()?ClaimResult.CLAIMED:ClaimResult.EXISTING;
		Optional<UUID> inserted = this.jdbc.sql("""
				insert into pinpop.user_place_visit_mutation_requests (
				  id, user_id, card_id, action, idempotency_key_digest,
				  request_digest, created_at
				) values (
				  :id, :user_id, :card_id, :action, :idempotency_key_digest,
				  :request_digest, :created_at
				)
				on conflict (user_id, idempotency_key_digest) do nothing
				returning id
				""")
				.param("id", request.requestId())
				.param("user_id", request.ownerId())
				.param("card_id", request.cardId())
				.param("action", request.action().name())
				.param("idempotency_key_digest", request.idempotencyDigest())
				.param("request_digest", request.requestDigest())
				.param("created_at", timestamp(request.createdAt()))
				.query(UUID.class)
				.optional();
		if (inserted.isEmpty()) {
			return ClaimResult.EXISTING;
		}
		if (!request.requestId().equals(inserted.orElseThrow())) {
			throw new IllegalStateException("visit mutation claim identity mismatch");
		}
		return ClaimResult.CLAIMED;
	}

	@Override
	public Optional<SavedPlaceVisitPlan> lockScheduledPlan(UUID ownerId, UUID cardId) {
		return this.jdbc.sql("""
				select id, user_id, card_id, status, planned_for_date, revision,
				       created_at, updated_at
				from pinpop.user_place_visit_plans
				where user_id = :user_id and card_id = :card_id and status = 'SCHEDULED'
				for update
				""")
				.param("user_id", ownerId)
				.param("card_id", cardId)
				.query((rows, rowNumber) -> plan(rows))
				.optional();
	}

	@Override
	public void insertPlan(SavedPlaceVisitPlan plan) {
		int inserted = this.jdbc.sql("""
				insert into pinpop.user_place_visit_plans (
				  id, user_id, card_id, status, planned_for_date, revision,
				  created_at, updated_at
				) values (
				  :id, :user_id, :card_id, :status, :planned_for_date, :revision,
				  :created_at, :updated_at
				)
				""")
				.param("id", plan.planId())
				.param("user_id", plan.ownerId())
				.param("card_id", plan.cardId())
				.param("status", plan.status().name())
				.param("planned_for_date", plan.plannedForDate())
				.param("revision", plan.revision())
				.param("created_at", timestamp(plan.createdAt()))
				.param("updated_at", timestamp(plan.updatedAt()))
				.update();
		if (inserted != 1) {
			throw new IllegalStateException("visit plan insertion did not affect one row");
		}
	}

	@Override
	public boolean updateScheduledPlan(
			SavedPlaceVisitPlan expected, SavedPlaceVisitPlan replacement) {
		if (!expected.planId().equals(replacement.planId())
				|| !expected.ownerId().equals(replacement.ownerId())
				|| !expected.cardId().equals(replacement.cardId())
				|| expected.status() != Status.SCHEDULED
				|| replacement.revision() != expected.revision() + 1
				|| !expected.createdAt().equals(replacement.createdAt())) {
			throw new IllegalArgumentException("visit plan replacement identity is invalid");
		}
		return this.jdbc.sql("""
				update pinpop.user_place_visit_plans
				set status = :next_status,
				    planned_for_date = :planned_for_date,
				    revision = :next_revision,
				    updated_at = :updated_at
				where id = :id and user_id = :user_id and card_id = :card_id
				  and status = 'SCHEDULED' and revision = :expected_revision
				""")
				.param("next_status", replacement.status().name())
				.param("planned_for_date", replacement.plannedForDate())
				.param("next_revision", replacement.revision())
				.param("updated_at", timestamp(replacement.updatedAt()))
				.param("id", expected.planId())
				.param("user_id", expected.ownerId())
				.param("card_id", expected.cardId())
				.param("expected_revision", expected.revision())
				.update() == 1;
	}

	@Override
	public void insertVisitRecord(SavedPlaceVisitRecord record) {
		int inserted = this.jdbc.sql("""
				insert into pinpop.user_place_visit_records (
				  id, user_id, card_id, visited_at, completion_method,
				  mutation_request_id, mutation_action, created_at
				) values (
				  :id, :user_id, :card_id, :visited_at, :completion_method,
				  :mutation_request_id, 'MARK_VISITED', :created_at
				)
				""")
				.param("id", record.visitId())
				.param("user_id", record.ownerId())
				.param("card_id", record.cardId())
				.param("visited_at", timestamp(record.visitedAt()))
				.param("completion_method", record.completionMethod().name())
				.param("mutation_request_id", record.mutationRequestId())
				.param("created_at", timestamp(record.createdAt()))
				.update();
		if (inserted != 1) {
			throw new IllegalStateException("visit record insertion did not affect one row");
		}
	}

	@Override
	public VisitSummary summarizeVisits(UUID ownerId, UUID cardId) {
		return this.jdbc.sql("""
				select count(*) as visit_count, max(visited_at) as last_visited_at
				from pinpop.user_place_visit_records
				where user_id = :user_id and card_id = :card_id
				""")
				.param("user_id", ownerId)
				.param("card_id", cardId)
				.query((rows, rowNumber) -> new VisitSummary(
						rows.getLong("visit_count"), instant(rows, "last_visited_at")))
				.single();
	}

	@Override
	public void insertMutationResult(StoredMutationResult result) {
		int inserted;
		if (result instanceof StoredMutationResult.PlanResult planResult) {
			inserted = this.jdbc.sql("""
					insert into pinpop.user_place_visit_mutation_results (
					  request_id, user_id, card_id, request_action, response_schema_version,
					  result_kind, plan_id, plan_status, planned_for_date, plan_revision,
					  visit_record_id, visit_count, last_visited_at, execution_status,
					  completed_plan_id, completed_plan_revision, created_at
					) values (
					  :request_id, :user_id, :card_id, :request_action, :schema_version,
					  :result_kind, :plan_id, :plan_status, :planned_for_date, :plan_revision,
					  null, null, null, null, null, null, :created_at
					)
					""")
					.param("request_id", planResult.requestId())
					.param("user_id", planResult.ownerId())
					.param("card_id", planResult.cardId())
					.param("request_action", planResult.action().name())
					.param("schema_version", PLAN_SCHEMA)
					.param("result_kind", planResult.action() == Action.UPSERT_PLAN
							? "PLAN_SAVED" : "PLAN_CANCELLED")
					.param("plan_id", planResult.planId())
					.param("plan_status", planResult.status().name())
					.param("planned_for_date", planResult.plannedForDate())
					.param("plan_revision", planResult.revision())
					.param("created_at", timestamp(planResult.createdAt()))
					.update();
		}
		else if (result instanceof StoredMutationResult.VisitResult visitResult) {
			inserted = this.jdbc.sql("""
					insert into pinpop.user_place_visit_mutation_results (
					  request_id, user_id, card_id, request_action, response_schema_version,
					  result_kind, plan_id, plan_status, planned_for_date, plan_revision,
					  visit_record_id, visit_count, last_visited_at, execution_status,
					  completed_plan_id, completed_plan_revision, created_at
					) values (
					  :request_id, :user_id, :card_id, 'MARK_VISITED', :schema_version,
					  'VISIT_RECORDED', null, null, null, null,
					  :visit_record_id, :visit_count, :last_visited_at, 'VISITED',
					  :completed_plan_id, :completed_plan_revision, :created_at
					)
					""")
					.param("request_id", visitResult.requestId())
					.param("user_id", visitResult.ownerId())
					.param("card_id", visitResult.cardId())
					.param("schema_version", RECORD_SCHEMA)
					.param("visit_record_id", visitResult.visitId())
					.param("visit_count", visitResult.visitCount())
					.param("last_visited_at", timestamp(visitResult.lastVisitedAt()))
					.param("completed_plan_id", visitResult.completedPlanId())
					.param("completed_plan_revision", visitResult.completedPlanRevision())
					.param("created_at", timestamp(visitResult.createdAt()))
					.update();
		}
		else {
			throw new IllegalArgumentException("unknown visit mutation result");
		}
		if (inserted != 1) {
			throw new IllegalStateException("visit result insertion did not affect one row");
		}
	}

	@Override
	public Optional<StateSnapshot> readState(UUID ownerId, UUID cardId) {
		Optional<StateHead> head = this.jdbc.sql("""
				select transaction_timestamp() as transaction_time,
                       to_jsonb(card)->>'place_origin' as card_origin,
				       plan.id as plan_id, plan.user_id as plan_user_id,
				       plan.card_id as plan_card_id, plan.status as plan_status,
				       plan.planned_for_date, plan.revision as plan_revision,
				       plan.created_at as plan_created_at, plan.updated_at as plan_updated_at
				from pinpop.user_place_cards card
				left join pinpop.user_place_visit_plans plan
				  on plan.user_id = card.user_id and plan.card_id = card.id
				  and plan.status = 'SCHEDULED'
				where card.id = :card_id and card.user_id = :user_id
				  and card.storage_state = 'ACTIVE'
				""")
				.param("card_id", cardId)
				.param("user_id", ownerId)
				.query((rows, rowNumber) -> new StateHead(
						instant(rows, "transaction_time"), nullablePlan(rows), rows.getString("card_origin")))
				.optional();
		if (head.isEmpty()) {
			return Optional.empty();
		}
		VisitSummary visits = summarizeVisits(ownerId, cardId);
		StateHead value = head.orElseThrow();
		return Optional.of(new StateSnapshot(value.transactionTime(), visits.count(),
				visits.lastVisitedAt(), value.activePlan(), value.origin()));
	}

	private static StoredMutation storedMutation(ResultSet rows) throws SQLException {
		MutationRequest request = new MutationRequest(
				rows.getObject("request_id", UUID.class),
				rows.getObject("request_user_id", UUID.class),
				rows.getObject("request_card_id", UUID.class),
				Action.valueOf(rows.getString("request_action")),
				rows.getBytes("idempotency_key_digest"), rows.getBytes("request_digest"),
				instant(rows, "request_created_at"),nullableUuid(rows.getString("receipt_epoch")),nullableUuid(rows.getString("receipt_rights")));
		UUID resultRequestId = rows.getObject("result_request_id", UUID.class);
		if (resultRequestId == null) {
			return new StoredMutation(request, null);
		}
		Action resultAction = Action.valueOf(rows.getString("result_request_action"));
		StoredMutationResult result;
		if (resultAction == Action.UPSERT_PLAN || resultAction == Action.CANCEL_PLAN) {
			String expectedKind = resultAction == Action.UPSERT_PLAN
					? "PLAN_SAVED" : "PLAN_CANCELLED";
			requireLiteral(rows.getString("response_schema_version"), PLAN_SCHEMA);
			requireLiteral(rows.getString("result_kind"), expectedKind);
			requireNull(rows, "visit_record_id", "visit_count", "last_visited_at",
					"execution_status", "completed_plan_id", "completed_plan_revision");
			Long revision = rows.getObject("plan_revision", Long.class);
			result = new StoredMutationResult.PlanResult(
					resultRequestId, rows.getObject("result_user_id", UUID.class),
					rows.getObject("result_card_id", UUID.class), resultAction,
					rows.getObject("plan_id", UUID.class),
					Status.valueOf(rows.getString("plan_status")),
					rows.getObject("planned_for_date", LocalDate.class),
					Objects.requireNonNull(revision, "stored plan revision"),
					instant(rows, "result_created_at"));
		}
		else {
			requireLiteral(rows.getString("response_schema_version"), RECORD_SCHEMA);
			requireLiteral(rows.getString("result_kind"), "VISIT_RECORDED");
			requireLiteral(rows.getString("execution_status"), "VISITED");
			requireNull(rows, "plan_id", "plan_status", "planned_for_date", "plan_revision");
			Long visitCount = rows.getObject("visit_count", Long.class);
			result = new StoredMutationResult.VisitResult(
					resultRequestId, rows.getObject("result_user_id", UUID.class),
					rows.getObject("result_card_id", UUID.class), resultAction,
					rows.getObject("visit_record_id", UUID.class),
					Objects.requireNonNull(visitCount, "stored visit count"),
					instant(rows, "last_visited_at"),
					rows.getObject("completed_plan_id", UUID.class),
					rows.getObject("completed_plan_revision", Long.class),
					instant(rows, "result_created_at"));
		}
		if (!request.createdAt().equals(result.createdAt())) {
			throw new IllegalStateException("stored visit request/result clock is inconsistent");
		}
		return new StoredMutation(request, result);
	}

	private static SavedPlaceVisitPlan nullablePlan(ResultSet rows) throws SQLException {
		return rows.getObject("plan_id", UUID.class) == null ? null : new SavedPlaceVisitPlan(
				rows.getObject("plan_id", UUID.class), rows.getObject("plan_user_id", UUID.class),
				rows.getObject("plan_card_id", UUID.class),
				Status.valueOf(rows.getString("plan_status")),
				rows.getObject("planned_for_date", LocalDate.class),
				rows.getLong("plan_revision"), instant(rows, "plan_created_at"),
				instant(rows, "plan_updated_at"));
	}

	private static SavedPlaceVisitPlan plan(ResultSet rows) throws SQLException {
		return new SavedPlaceVisitPlan(
				rows.getObject("id", UUID.class), rows.getObject("user_id", UUID.class),
				rows.getObject("card_id", UUID.class), Status.valueOf(rows.getString("status")),
				rows.getObject("planned_for_date", LocalDate.class), rows.getLong("revision"),
				instant(rows, "created_at"), instant(rows, "updated_at"));
	}

	private static void requireLiteral(String actual, String expected) {
		if (!expected.equals(actual)) {
			throw new IllegalStateException("stored visit result vocabulary is invalid");
		}
	}

	private static void requireNull(ResultSet rows, String... columns) throws SQLException {
		for (String column : columns) {
			if (rows.getObject(column) != null) {
				throw new IllegalStateException("stored visit result shape is invalid");
			}
		}
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static Instant instant(ResultSet rows, int column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static Double coordinate(String value) {
        try { return value==null?null:Double.valueOf(value); } catch(NumberFormatException invalid) { return null; }
    }
    private static OffsetDateTime timestamp(Instant value) {
		return value == null ? null : value.atOffset(ZoneOffset.UTC);
	}

	private record StateHead(Instant transactionTime, SavedPlaceVisitPlan activePlan, String origin) {
	}
}
