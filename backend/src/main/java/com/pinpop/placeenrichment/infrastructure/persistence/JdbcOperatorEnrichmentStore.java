package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Bounded V51 DB access. Reads never invoke a provider or inspect private cards/intents. */
public final class JdbcOperatorEnrichmentStore implements OperatorEnrichmentStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    // The shared job table also records persistence failures outside the provider result enum.
    private static final Set<String> TERMINAL_REASONS = Set.of(
            "SOURCE_INCOMPLETE", "IDENTITY_UNVERIFIED", "ACCESS_BLOCKED", "PROVIDER_UNAVAILABLE",
            "BUDGET_EXHAUSTED", "DEADLINE", "INTERNAL_FAILURE", "ATTEMPT_EXHAUSTED",
            "RESULT_TOO_LARGE", "CAPABILITY_EXPIRED", "STALE_TARGET");
    private static final String ACTIVE = "(state in ('WAITING','ADMITTED','UNKNOWN') or unresolved_provider_call)";
    private static final String ATTEMPT = """
            select j.id,j.incarnation_id,j.generation,j.job_kind,j.text_status,j.image_status,j.requested_at,
                   j.execution_started_at,j.processing_token is not null as owned,j.terminal_at,j.terminal_reason,
                   j.origin_traceparent is not null as trace_available,
                   (select i.terminal_at from pinpop.shared_place_image_runs i
                    where i.job_id=j.id and i.root_id=j.root_id and i.incarnation_id=j.incarnation_id and i.state='READY') as published_at,
                   exists(select 1 from pinpop.shared_place_enrichment_attempts a
                    where a.job_id=j.id and a.state in ('RESERVED','DISPATCHED','UNKNOWN')) as unresolved
              from pinpop.shared_place_enrichment_jobs j
              join pinpop.shared_place_enrichment_roots r on r.id=j.root_id and r.incarnation_id=j.incarnation_id
            """;
    private final JdbcClient jdbc;
    private final SharedEnrichmentStore shared;
    private final Runnable checkBudget;

    public JdbcOperatorEnrichmentStore(JdbcClient jdbc, SharedEnrichmentStore shared, Runnable checkBudget) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.shared = Objects.requireNonNull(shared);
        this.checkBudget = Objects.requireNonNull(checkBudget);
    }

    @Override public boolean ready() {
        checkBudget.run();
        return shared.deferredReady();
    }

    @Override public boolean accountActive(UUID actor) {
        checkBudget.run();
        return jdbc.sql("select exists(select 1 from pinpop.auth_users where id=:actor and status='ACTIVE')")
                .param("actor", actor).query(Boolean.class).single();
    }

    @Override public Instant clock() {
        checkBudget.run();
        return jdbc.sql("select clock_timestamp()").query(OffsetDateTime.class).single().toInstant();
    }

    @Override public Optional<UUID> epoch() {
        checkBudget.run();
        return jdbc.sql("select epoch from pinpop.place_runtime_state where singleton and contract_profile='NAVER_V1'")
                .query(UUID.class).optional();
    }

    @Override public Optional<Place> place(UUID id) {
        checkBudget.run();
        return jdbc.sql("""
                select id,current_observation_id,current_observed_at from pinpop.naver_public_places where id=:id
                """).param("id", id).query(JdbcOperatorEnrichmentStore::place).optional();
    }

    @Override public List<Place> scan(UUID after, int limit) {
        checkBudget.run();
        String sql = "select id,current_observation_id,current_observed_at from pinpop.naver_public_places"
                + (after == null ? "" : " where id>:after") + " order by id limit :limit";
        var query = jdbc.sql(sql).param("limit", limit);
        if (after != null) query = query.param("after", after);
        return query.query(JdbcOperatorEnrichmentStore::place).list();
    }

    @Override public List<Place> scan(UUID epoch,UUID after,int limit,String status,Instant from,Instant to){
        checkBudget.run();if(limit<1||limit>200)throw new IllegalArgumentException("operator scan limit");
        var query=jdbc.sql("""
            with inventory as (
              select p.id,p.current_observation_id,p.current_observed_at,
                greatest(p.current_observed_at,r.updated_at,q.updated_at) updated_at,
                case when a.id is not null and (a.execution_started_at is not null or a.processing_token is not null) then 'RUNNING'
                  when a.id is not null or q.state='WAITING' then 'WAITING'
                  when t.id is null then 'NOT_REQUESTED'
                  when t.text_status='FAILED' and t.image_status='FAILED' then 'BOTH_FAILED'
                  when t.text_status='FAILED' then 'TEXT_FAILED'
                  when t.image_status='FAILED' and t.text_status in ('READY','PARTIAL') then 'IMAGE_ONLY_FAILED'
                  when t.image_status='FAILED' then 'ALL'
                  when t.text_status='EMPTY' or t.image_status='EMPTY' then 'EMPTY'
                  when t.text_status in ('READY','PARTIAL') and t.image_status='READY' then 'COMPLETE'
                  else 'ALL' end status
              from pinpop.naver_public_places p
              left join pinpop.shared_place_enrichment_roots r on r.public_place_id=p.id and r.service_data_epoch=:epoch and r.algorithm_version='shared-place-enrichment.v1'
              left join pinpop.shared_place_enrichment_jobs a on a.id=r.active_job_id and a.root_id=r.id and a.incarnation_id=r.incarnation_id and a.terminal_at is null
              left join lateral (select j.id,j.text_status,j.image_status from pinpop.shared_place_enrichment_jobs j
                where j.root_id=r.id and j.incarnation_id=r.incarnation_id and j.terminal_at is not null order by j.generation desc limit 1) t on true
              left join pinpop.operator_enrichment_requests q on q.public_place_id=p.id and q.data_epoch=:epoch
                and (q.state in ('WAITING','ADMITTED','UNKNOWN') or q.unresolved_provider_call)
              where (cast(:after as uuid) is null or p.id>:after)
            )
            select id,current_observation_id,current_observed_at from inventory
            where (:status='ALL' or status=:status)
              and (cast(:from as timestamptz) is null or updated_at>=:from and updated_at<:to)
            order by id limit :limit
            """).param("epoch",epoch).param("after",after,Types.OTHER).param("status",status)
                .param("from",at(from),Types.TIMESTAMP_WITH_TIMEZONE).param("to",at(to),Types.TIMESTAMP_WITH_TIMEZONE).param("limit",limit);
        return query.query(JdbcOperatorEnrichmentStore::place).list();
    }
    @Override public Map<UUID,View> views(UUID epoch,List<UUID> ids,List<SharedEnrichmentSourceProfile> profiles,Instant now){
        checkBudget.run();if(ids.isEmpty())return Map.of();if(ids.size()>200)throw new IllegalArgumentException("operator view limit");
        var roots=shared.roots(epoch,ids);var result=new HashMap<UUID,View>();
        ids.forEach(id->result.put(id,new View(null,null,null,null,false,0,false)));if(roots.isEmpty())return result;
        var values=List.copyOf(roots.values());var rootIds=values.stream().map(SharedEnrichmentStore.Root::id).toList();
        var updated=new HashMap<UUID,Instant>();
        jdbc.sql("select id,updated_at from pinpop.shared_place_enrichment_roots where id in (:ids)").param("ids",rootIds)
            .query((row,n)->{updated.put(uuid(row,"id"),time(row,"updated_at"));return true;}).list();
        checkBudget.run();var active=new HashMap<UUID,Attempt>();var terminal=new HashMap<UUID,Attempt>();
        jdbc.sql(ATTEMPT.replace("select j.id,","select j.root_id,j.id,")+"""
            where r.id in (:ids) and (j.id=r.active_job_id and j.terminal_at is null or j.id=(
              select last.id from pinpop.shared_place_enrichment_jobs last
              where last.root_id=r.id and last.incarnation_id=r.incarnation_id and last.terminal_at is not null
              order by last.generation desc limit 1))
            """).param("ids",rootIds).query((row,n)->{
                var attempt=attempt(row,n);(attempt.terminalAt()==null?active:terminal).put(uuid(row,"root_id"),attempt);return true;
            }).list();
        checkBudget.run();var states=shared.inventoryStates(values,profiles,now);
        for(var root:values){var state=states.get(root.id());result.put(root.publicPlaceId(),new View(root,updated.get(root.id()),active.get(root.id()),terminal.get(root.id()),state.freshText(),state.displayableImages(),state.unresolved()));}
        return result;
    }
    @Override public Map<UUID,Request> activeRequests(UUID epoch,List<UUID> ids){
        checkBudget.run();if(ids.isEmpty())return Map.of();if(ids.size()>200)throw new IllegalArgumentException("operator request limit");
        var result=new HashMap<UUID,Request>();
        jdbc.sql("select * from pinpop.operator_enrichment_requests where data_epoch=:epoch and public_place_id in (:ids) and "+ACTIVE)
            .param("epoch",epoch).param("ids",ids).query(JdbcOperatorEnrichmentStore::request).list().forEach(request->result.put(request.place(),request));
        return result;
    }

    private static Place place(ResultSet row, int index) throws SQLException {
        return new Place(uuid(row, "id"), uuid(row, "current_observation_id"), time(row, "current_observed_at"));
    }

    @Override public View view(UUID epoch, UUID place, boolean lockRoot, List<SharedEnrichmentSourceProfile> profiles, Instant now) {
        checkBudget.run();
        var root = shared.root(epoch, place, lockRoot).orElse(null);
        if (root == null) return new View(null, null, null, null, false, 0, false);
        Instant updated = jdbc.sql("select updated_at from pinpop.shared_place_enrichment_roots where id=:id")
                .param("id", root.id()).query(OffsetDateTime.class).single().toInstant();
        checkBudget.run();
        var active = root.activeJob() == null ? null : jdbc.sql(ATTEMPT + " where r.id=:root and j.id=:id and j.terminal_at is null")
                .param("root", root.id()).param("id", root.activeJob()).query(JdbcOperatorEnrichmentStore::attempt).optional().orElse(null);
        var last = jdbc.sql(ATTEMPT + " where r.id=:root and j.terminal_at is not null order by j.generation desc limit 1")
                .param("root", root.id()).query(JdbcOperatorEnrichmentStore::attempt).optional().orElse(null);
        checkBudget.run();
        boolean fresh = shared.repairTextCurrent(root, profiles, now, false);
        int images = shared.displayablePhotoCount(root, profiles, now);
        return new View(root, updated, active, last, fresh, images, shared.unresolvedExecution(root));
    }

    @Override public Optional<Attempt> outcome(UUID epoch, UUID place, Link link) {
        checkBudget.run();
        return jdbc.sql(ATTEMPT + """
                where r.service_data_epoch=:epoch and j.public_place_id=:place and j.id=:id
                  and j.incarnation_id=:incarnation and j.generation=:generation
                """).param("epoch", epoch).param("place", place).param("id", link.jobId())
                .param("incarnation", link.incarnation()).param("generation", link.generation())
                .query(JdbcOperatorEnrichmentStore::attempt).optional();
    }

    private static Attempt attempt(ResultSet row, int index) throws SQLException {
        var started = time(row, "execution_started_at");
        String reason = row.getString("terminal_reason");
        if (reason != null && !TERMINAL_REASONS.contains(reason)) reason = null;
        return new Attempt(new Link(uuid(row, "id"), uuid(row, "incarnation_id"), row.getLong("generation")),
                "PHOTO_REPAIR".equals(row.getString("job_kind")) ? StoredMode.PHOTO_REPAIR : StoredMode.FULL,
                text(row), image(row), time(row, "requested_at"), started, started != null || row.getBoolean("owned"),
                time(row, "published_at"), time(row, "terminal_at"), reason, row.getBoolean("unresolved"),
                row.getBoolean("trace_available"));
    }

    @Override public Optional<Request> activeRequest(UUID epoch, UUID place) {
        checkBudget.run();
        return jdbc.sql("select * from pinpop.operator_enrichment_requests where data_epoch=:epoch and public_place_id=:place and " + ACTIVE)
                .param("epoch", epoch).param("place", place).query(JdbcOperatorEnrichmentStore::request).optional();
    }

    @Override public Optional<Request> request(RequestRef ref, boolean lock) {
        checkBudget.run();
        return jdbc.sql("select * from pinpop.operator_enrichment_requests where id=:id and generation=:generation" + (lock ? " for update" : ""))
                .param("id", ref.id()).param("generation", ref.generation()).query(JdbcOperatorEnrichmentStore::request).optional();
    }

    @Override public List<Request> due(Instant now, int limit) {
        checkBudget.run();
        if (limit < 1 || limit > 4) throw new IllegalArgumentException("operator drain limit");
        return jdbc.sql("""
                select * from pinpop.operator_enrichment_requests
                where state in ('WAITING','ADMITTED','UNKNOWN') and next_check_at<=:now
                order by next_check_at,first_accepted_at,id limit :limit
                """).param("now", at(now)).param("limit", limit).query(JdbcOperatorEnrichmentStore::request).list();
    }

    public record Backlog(long waiting,double oldestSeconds,long eligible,double oldestEligibleSeconds,boolean dispatchReady) { }

    /** Read-only aggregate over the bounded operator queue. No provider or admission locks. */
    private record DueSample(long waiting,double oldestSeconds,UUID epoch,UUID place,double eligibleAgeSeconds) { }
    public Backlog backlog(Set<UUID> allowed,boolean dispatchReady,boolean photosReady,
            java.util.function.BiPredicate<UUID,UUID> currentInput) {
        checkBudget.run();
        var samples=jdbc.sql("""
            with clock as (
              select statement_timestamp() at_time, date_trunc('day',statement_timestamp(),'UTC') utc_day
            ), waiting as materialized (
              select q.*,greatest(q.first_accepted_at,q.next_check_at,q.retry_after) due_at
              from pinpop.operator_enrichment_requests q join pinpop.place_runtime_state s on s.singleton and s.epoch=q.data_epoch
              where q.state='WAITING'
            ), shared_capacity as (
              select count(*)<20 and count(*) filter(where admission_origin='OPERATOR')<4 allowed
              from pinpop.shared_place_enrichment_jobs where terminal_at is null
            ), population as (
              select j.requested_at,j.terminal_at from pinpop.neutral_place_enrichment_jobs j cross join clock
                where j.terminal_at is null or j.requested_at>=clock.utc_day
              union all
              select j.requested_at,j.terminal_at from pinpop.shared_place_enrichment_jobs j cross join clock
                where j.terminal_at is null or j.requested_at>=clock.utc_day
            ), global_capacity as (
              select count(*) filter(where terminal_at is null)<100 and count(*) filter(
                where requested_at>=clock.utc_day and requested_at<clock.utc_day+interval '1 day')<500 allowed
              from population cross join clock
            ), eligible as (
              select w.data_epoch,w.public_place_id,w.due_at from waiting w
                join pinpop.auth_users actor on actor.id=w.actor_id and actor.status='ACTIVE'
                join pinpop.naver_public_places place on place.id=w.public_place_id
                left join pinpop.shared_place_enrichment_roots root on root.service_data_epoch=w.data_epoch
                  and root.public_place_id=w.public_place_id and root.algorithm_version=:algorithm
                cross join clock cross join shared_capacity sc cross join global_capacity gc
              where :dispatch and sc.allowed and gc.allowed and w.actor_id in (:actors)
                and (w.mode='FULL' or :photos) and w.due_at<=clock.at_time
                and (w.lease_until is null or w.lease_until<=clock.at_time)
                and exists(select 1 from pinpop.auth_operator_capabilities c where c.user_id=w.actor_id
                  and c.revoked_at is null and c.capability in ('support.manage','announcement.manage'))
                and root.suppressed_at is null and (root.retry_after is null or root.retry_after<=clock.at_time)
                and not exists(select 1 from pinpop.shared_place_enrichment_jobs j
                  join pinpop.shared_place_enrichment_attempts a on a.job_id=j.id
                  where j.root_id=root.id and a.state in ('RESERVED','DISPATCHED','UNKNOWN'))
              order by w.due_at,w.public_place_id limit 20
            )
            select (select count(*) from waiting) waiting,
              coalesce(extract(epoch from clock.at_time-(select min(first_accepted_at) from waiting)),0) oldest,
              eligible.data_epoch,eligible.public_place_id,extract(epoch from clock.at_time-eligible.due_at) eligible_age
            from clock left join eligible on true
            """).param("algorithm",com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentPolicy.ALGORITHM)
            .param("dispatch",dispatchReady&&!allowed.isEmpty()).param("photos",photosReady)
            .param("actors",allowed.isEmpty()?Set.of(new UUID(0,0)):allowed)
            .query((r,n)->new DueSample(r.getLong("waiting"),r.getDouble("oldest"),uuid(r,"data_epoch"),
                uuid(r,"public_place_id"),r.getDouble("eligible_age"))).list();
        long count=0;
        double oldest=0;
        for(var sample:samples){
            if(sample.place()==null)continue;
            checkBudget.run();
            if(currentInput.test(sample.epoch(),sample.place())){
                count++;
                oldest=Math.max(oldest,sample.eligibleAgeSeconds());
            }
        }
        var totals=samples.getFirst();
        return new Backlog(totals.waiting(),totals.oldestSeconds(),count,oldest,dispatchReady);
    }

    @Override public void insert(Request request) {
        checkBudget.run();
        jdbc.sql("""
                insert into pinpop.operator_enrichment_requests(id,actor_id,data_epoch,public_place_id,generation,mode,
                  selection_version,state,reason,first_accepted_at,next_check_at,retry_after,attempt_count,
                  job_id,job_incarnation,job_generation,terminal_at,terminal_confirmed_at,text_status,image_status,
                  unresolved_provider_call,updated_at)
                values(:id,:actor,:epoch,:place,:generation,:mode,:version,:state,:reason,:accepted,:next,:retry,:attempts,
                  :job,:incarnation,:jobGeneration,:terminal,:confirmed,:text,:image,:unresolved,:updated)
                """).param("actor", request.actor()).param("epoch", request.epoch()).param("place", request.place())
                .param("mode", request.mode().name()).param("version", request.selectionVersion())
                .param("accepted", at(request.acceptedAt())).params(mutable(request)).update();
    }

    @Override public void change(Request request) {
        checkBudget.run();
        if (jdbc.sql("""
                update pinpop.operator_enrichment_requests
                set state=:state,reason=:reason,next_check_at=:next,retry_after=:retry,attempt_count=:attempts,
                    job_id=:job,job_incarnation=:incarnation,job_generation=:jobGeneration,
                    terminal_at=:terminal,terminal_confirmed_at=:confirmed,text_status=:text,image_status=:image,
                    unresolved_provider_call=:unresolved,updated_at=:updated
                where id=:id and generation=:generation
                """).params(mutable(request)).update() != 1) throw new Unavailable();
    }

    private static java.util.Map<String,Object> mutable(Request request) {
        var result = new java.util.HashMap<String,Object>();
        var link = request.job();
        result.put("id",request.id()); result.put("generation",request.generation()); result.put("state",request.state().name());
        result.put("reason", name(request.reason())); result.put("next",at(request.nextCheckAt())); result.put("retry",at(request.retryAfter()));
        result.put("attempts",request.attempts()); result.put("job",link==null?null:link.jobId());
        result.put("incarnation",link==null?null:link.incarnation()); result.put("jobGeneration",link==null?null:link.generation());
        result.put("terminal",at(request.terminalAt())); result.put("confirmed",at(request.confirmedAt()));
        result.put("text",name(request.text())); result.put("image",name(request.image()));
        result.put("unresolved",request.unresolved()); result.put("updated",at(request.updatedAt()));
        return result;
    }

    private static Request request(ResultSet row, int index) throws SQLException {
        UUID job = uuid(row, "job_id");
        return new Request(uuid(row,"id"), uuid(row,"actor_id"), uuid(row,"data_epoch"), uuid(row,"public_place_id"),
                row.getLong("generation"), StoredMode.valueOf(row.getString("mode")), row.getString("selection_version"),
                StoredState.valueOf(row.getString("state")), enumValue(StoredReason.class,row.getString("reason")),
                time(row,"first_accepted_at"), time(row,"next_check_at"), time(row,"retry_after"), row.getInt("attempt_count"),
                job == null ? null : new Link(job,uuid(row,"job_incarnation"),row.getLong("job_generation")),
                time(row,"terminal_at"), time(row,"terminal_confirmed_at"), text(row), image(row),
                row.getBoolean("unresolved_provider_call"), time(row,"updated_at"));
    }

    private record AcceptanceJson(List<StoredAccepted> items) {}

    @Override public Optional<Receipt> receipt(UUID actor, UUID batchId, Instant now) {
        checkBudget.run();
        return jdbc.sql("""
                select * from pinpop.operator_enrichment_retry_receipts
                where actor_id=:actor and batch_id=:batch and expires_at>:now
                """).param("actor",actor).param("batch",batchId).param("now",at(now)).query((row,index) ->
                new Receipt(batchId, uuid(row,"data_epoch"), row.getBytes("key_digest"), row.getBytes("body_digest"),
                    decode(row.getString("acceptance"), AcceptanceJson.class).items(),
                    Arrays.asList(decode(row.getString("request_links"), RequestRef[].class)),
                    time(row,"issued_at"),time(row,"expires_at"))).optional();
    }

    @Override public void insertReceipt(UUID actor, Receipt receipt, Instant now) {
        checkBudget.run();
        // A reused UUID is legal only after the previous receipt expired; it cannot rewrite acceptance.
        jdbc.sql("delete from pinpop.operator_enrichment_retry_receipts where actor_id=:actor and batch_id=:batch and expires_at<=:now")
                .param("actor",actor).param("batch",receipt.batchId()).param("now",at(now)).update();
        jdbc.sql("""
                insert into pinpop.operator_enrichment_retry_receipts(actor_id,batch_id,key_digest,body_digest,data_epoch,
                  acceptance,request_links,issued_at,created_at,expires_at)
                values(:actor,:batch,:key,:body,:epoch,cast(:acceptance as jsonb),cast(:links as jsonb),:issued,:now,:expires)
                """).param("actor",actor).param("batch",receipt.batchId()).param("key",receipt.keyDigest(),Types.BINARY)
                .param("body",receipt.bodyDigest(),Types.BINARY).param("epoch",receipt.epoch())
                .param("acceptance",encode(new AcceptanceJson(receipt.acceptance())))
                .param("links",encode(receipt.links())).param("issued",at(receipt.issuedAt()))
                .param("now",at(now)).param("expires",at(receipt.expiresAt())).update();
    }

    private static <T> T decode(String json, Class<T> type) {
        try {
            return JSON.readValue(json, type);
        } catch (JacksonException malformed) {
            throw new Unavailable(malformed);
        }
    }

    private static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JacksonException unavailable) {
            throw new Unavailable(unavailable);
        }
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException { return row.getObject(column,UUID.class); }
    private static Instant time(ResultSet row,String column) throws SQLException {
        var value=row.getObject(column,OffsetDateTime.class);return value==null?null:value.toInstant();
    }
    private static OffsetDateTime at(Instant value) { return value==null?null:value.atOffset(ZoneOffset.UTC); }
    private static StoredTextStatus text(ResultSet row) throws SQLException { return enumValue(StoredTextStatus.class,row.getString("text_status")); }
    private static StoredImageStatus image(ResultSet row) throws SQLException { return enumValue(StoredImageStatus.class,row.getString("image_status")); }
    private static <E extends Enum<E>> E enumValue(Class<E> kind,String value) { return value==null?null:Enum.valueOf(kind,value); }
    private static String name(Enum<?> value) { return value==null?null:value.name(); }
}
