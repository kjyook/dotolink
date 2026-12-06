package com.pinpop.savedplacecard.infrastructure.enrichmentintent;

import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** Private card status only. Every call uses the caller's transaction and existing runtime pool. */
public final class JdbcEnrichmentIntentStore implements EnrichmentIntentStore {
    private final JdbcClient jdbc;
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private final java.util.function.BooleanSupplier dispatchReady;
    public JdbcEnrichmentIntentStore(JdbcClient jdbc){this(jdbc,()->false);}
    public JdbcEnrichmentIntentStore(JdbcClient jdbc,java.util.function.BooleanSupplier dispatchReady){
        this.jdbc=Objects.requireNonNull(jdbc);
        this.dispatchReady=Objects.requireNonNull(dispatchReady);
    }
    private static final String READINESS=readinessSql();
    private static String readinessSql(){try(var stream=JdbcEnrichmentIntentStore.class.getResourceAsStream("/saved-place-card/enrichment-intents-v1/readiness.sql")){if(stream==null)throw new IllegalStateException("intent readiness missing");return new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}catch(java.io.IOException e){throw new IllegalStateException("intent readiness missing",e);}}
    public boolean ready(){return Boolean.TRUE.equals(jdbc.sql(READINESS).query(Boolean.class).single());}
    public Instant now() { return jdbc.sql("SELECT clock_timestamp()").query((rs,n)->rs.getTimestamp(1).toInstant()).single(); }
    public void lockOwner(UUID owner) {
        if(!lockDrainOwner(owner))throw new Failed(Code.NOT_FOUND);
    }
    public boolean lockDrainOwner(UUID owner) {
        // Same runtime epoch/owner ordering as the existing card-save transaction.
        jdbc.sql("SELECT pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query().singleRow();
        return "ACTIVE".equals(jdbc.sql("SELECT status FROM pinpop.auth_users WHERE id=:owner FOR NO KEY UPDATE")
                .param("owner",owner).query(String.class).optional().orElse(null));
    }
    public Optional<Intent> find(UUID owner, UUID card, UUID epoch, boolean lock) {
        return jdbc.sql("SELECT * FROM pinpop.private_enrichment_intents WHERE owner_id=:owner AND card_id=:card AND data_epoch=:epoch" + (lock?" FOR UPDATE":""))
                .param("owner",owner).param("card",card).param("epoch",epoch).query(this::intent).optional();
    }
    public Optional<Intent> claimed(Claim claim) {
        return jdbc.sql("SELECT * FROM pinpop.private_enrichment_intents WHERE id=:id AND owner_id=:owner AND card_id=:card AND data_epoch=:epoch "
                + "AND generation=:generation AND claim_token=:token AND lease_until>clock_timestamp() FOR UPDATE")
                .param("id",claim.id()).param("owner",claim.owner()).param("card",claim.card()).param("epoch",claim.epoch())
                .param("generation",claim.generation()).param("token",claim.token()).query(this::intent).optional();
    }
    private static final String WITH_ADMISSION="""
        select i.*,p.created_at admission_at,p.charged_leader scheduled
        from pinpop.private_enrichment_intents i
        left join pinpop.private_shared_enrichment_receipts p on p.owner_id=i.owner_id and p.data_epoch=i.data_epoch
          and p.request_id=i.request_id and p.card_id=i.card_id and p.job_id=i.job_id and p.request_kind='SAVE'
        where i.owner_id=:owner and i.card_id=:card and i.data_epoch=:epoch
        """;
    @Override public Optional<ClaimedIntent> claimedForDrain(Claim claim) {
        return jdbc.sql(WITH_ADMISSION+"""
            and i.id=:id and i.generation=:generation and i.claim_token=:token and i.lease_until>clock_timestamp()
            for update of i
            """).param("id",claim.id()).param("owner",claim.owner()).param("card",claim.card()).param("epoch",claim.epoch())
            .param("generation",claim.generation()).param("token",claim.token()).query(this::withAdmission).optional();
    }
    @Override public Optional<ClaimedIntent> findForRetry(UUID owner,UUID card,UUID epoch){
        return jdbc.sql(WITH_ADMISSION+" for update of i").param("owner",owner).param("card",card).param("epoch",epoch)
            .query(this::withAdmission).optional();
    }
    private ClaimedIntent withAdmission(ResultSet row,int index)throws SQLException{
        Instant admittedAt=at(row,"admission_at");
        return new ClaimedIntent(intent(row,index),admittedAt==null?null:new AdmissionEvidence(admittedAt,row.getBoolean("scheduled")));
    }
    public boolean waitingCapacity(UUID owner) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('pinpop.private-enrichment.waiting.v1',0))").query().singleRow();
        return jdbc.sql("SELECT count(*)<1000 AND count(*) FILTER (WHERE owner_id=:owner)<100 FROM pinpop.private_enrichment_intents WHERE state='WAITING'")
                .param("owner",owner).query(Boolean.class).single();
    }
    public void insert(Intent value) {
        var columns = values(value);
        String names = String.join(",",columns.keySet());
        String params = columns.keySet().stream().map(k->":"+k).collect(java.util.stream.Collectors.joining(","));
        jdbc.sql("INSERT INTO pinpop.private_enrichment_intents ("+names+") VALUES ("+params+")").params(columns).update();
        jdbc.sql("INSERT INTO pinpop.private_enrichment_owner_turns(owner_id,admission_served_at,outcome_served_at,promotion_served_at) VALUES (:owner,:served,:served,:served) ON CONFLICT DO NOTHING")
                .param("owner",value.owner()).param("served",Timestamp.from(value.firstAcceptedAt())).update();
    }
    public Optional<Backlog> backlog() {
        // One read-only statement in the drainer's 200 ms budget, with no admission locks.
        // Quota windows and charged leader population match JdbcNeutralEnrichmentAdmission.
        return jdbc.sql("""
            with clock as (
              select statement_timestamp() observed_at,
                date_trunc('hour',statement_timestamp(),'UTC') hour_at,
                date_trunc('day',statement_timestamp(),'UTC') day_at
            ), waiting as materialized (
              select i.owner_id,i.card_id,i.data_epoch,i.public_place_id,i.state,i.first_accepted_at,
                i.expires_at,i.lease_until,greatest(i.first_accepted_at,i.next_check_at,i.retry_after) due_at
              from pinpop.private_enrichment_intents i
              join pinpop.place_runtime_state state on state.singleton and state.epoch=i.data_epoch
              where i.state in ('WAITING','DEFERRED_CAPACITY')
            ), due as materialized (
              select w.owner_id,w.due_at from waiting w cross join clock
              join pinpop.auth_users owner on owner.id=w.owner_id and owner.status='ACTIVE'
              join pinpop.user_place_cards card on card.id=w.card_id and card.user_id=w.owner_id
                and card.data_epoch=w.data_epoch and card.storage_state='ACTIVE'
              join pinpop.place_identities identity on identity.id=card.neutral_place_id
                and identity.public_place_id=w.public_place_id and identity.owner_id=w.owner_id and identity.data_epoch=w.data_epoch
              join pinpop.place_observation_rights rights on rights.id=card.neutral_rights_id
                and rights.owner_id=w.owner_id and rights.data_epoch=w.data_epoch
              left join pinpop.shared_place_enrichment_roots root on root.service_data_epoch=w.data_epoch
                and root.public_place_id=w.public_place_id and root.algorithm_version=:algorithm
              where :ready and exists(select 1 from pinpop.place_runtime_state state where state.singleton and state.producer_enabled)
                and w.due_at<=clock.observed_at
                and (w.expires_at is null or w.expires_at>clock.observed_at)
                and (w.lease_until is null or w.lease_until<=clock.observed_at)
                and (rights.valid_until,rights.retention_deadline)=(timestamptz 'epoch',timestamptz 'epoch')
                and not exists (
                  select 1 from pinpop.user_place_card_sources link
                  left join pinpop.place_observation_rights lr on lr.id=link.neutral_rights_id
                    and lr.owner_id=w.owner_id and lr.data_epoch=w.data_epoch
                  where link.user_id=w.owner_id and link.card_id=w.card_id
                    and link.place_origin='NAVER' and link.neutral_observation_id is not null
                    and (lr.id is null or (lr.valid_until,lr.retention_deadline)<>(timestamptz 'epoch',timestamptz 'epoch'))
                )
                and (root.retry_after is null or root.retry_after<=clock.observed_at)
                and (root.suppressed_at is null)
                and not exists (
                  select 1 from pinpop.shared_place_enrichment_jobs j
                  join pinpop.shared_place_enrichment_attempts a on a.job_id=j.id
                  where j.root_id=root.id and a.state in ('RESERVED','DISPATCHED','UNKNOWN')
                )
            ), population as materialized (
              select j.owner_id,j.requested_at,j.terminal_at from pinpop.neutral_place_enrichment_jobs j cross join clock
              where j.terminal_at is null or j.requested_at>=clock.day_at
              union all
              select r.owner_id,j.requested_at,j.terminal_at from pinpop.shared_place_enrichment_jobs j cross join clock
              left join pinpop.private_shared_enrichment_receipts r on r.job_id=j.id and r.charged_leader
              where j.terminal_at is null or j.requested_at>=clock.day_at
            ), owner_quota as (
              select p.owner_id,
                count(*) filter(where p.terminal_at is null) active,
                count(*) filter(where p.requested_at>=clock.hour_at and p.requested_at<clock.hour_at+interval '1 hour') hourly,
                count(*) filter(where p.requested_at>=clock.day_at and p.requested_at<clock.day_at+interval '1 day') daily
              from population p cross join clock where p.owner_id in (select owner_id from due)
              group by p.owner_id
            ), global_quota as (
              select count(*) filter(where p.terminal_at is null) active,
                count(*) filter(where p.requested_at>=clock.day_at and p.requested_at<clock.day_at+interval '1 day') daily
              from population p cross join clock
            ), eligible as (
              select count(*) count, min(due.due_at) oldest from due left join owner_quota q on q.owner_id=due.owner_id
              cross join global_quota g
              where g.active<100 and g.daily<500 and (select count(*) from pinpop.shared_place_enrichment_jobs where terminal_at is null)<20
                and coalesce(q.active,0)<10 and coalesce(q.hourly,0)<50 and coalesce(q.daily,0)<100
            )
            select clock.observed_at observed_at, :ready and exists(select 1 from pinpop.place_runtime_state state where state.singleton and state.producer_enabled) dispatch_ready,
              (select count(*) from waiting where state='WAITING') waiting,
              (select count(*) from waiting where state='DEFERRED_CAPACITY') deferred,
              coalesce(extract(epoch from (clock.observed_at-(select min(first_accepted_at) from waiting where state='WAITING')))*1000,0) oldest_ms,
              coalesce(extract(epoch from (clock.observed_at-(select min(first_accepted_at) from waiting)))*1000,0) oldest_active_ms,
              eligible.count eligible, coalesce(extract(epoch from (clock.observed_at-eligible.oldest))*1000,0) oldest_eligible_ms
            from clock cross join eligible
            """).param("algorithm","shared-place-enrichment.v1").param("ready",dispatchReady.getAsBoolean()).query((rs,n)->new Backlog(rs.getLong("waiting"),
                rs.getLong("oldest_ms"),rs.getTimestamp("observed_at").toInstant(),rs.getLong("deferred"),
                rs.getLong("oldest_active_ms"),rs.getLong("eligible"),rs.getLong("oldest_eligible_ms"),rs.getBoolean("dispatch_ready"))).optional();
    }
    public void replace(Intent expected, Intent replacement) {
        if (!expected.id().equals(replacement.id()) || !expected.owner().equals(replacement.owner())
                || !expected.card().equals(replacement.card()) || !expected.epoch().equals(replacement.epoch()) || !expected.publicPlace().equals(replacement.publicPlace()))
            throw new IllegalArgumentException("intent identity changed");
        var params = values(replacement);
        String setters = params.keySet().stream().filter(k->!Set.of("id","owner_id","card_id","data_epoch","public_place_id").contains(k)).map(k->k+"=:"+k).collect(java.util.stream.Collectors.joining(","));
        params.put("expected_generation",expected.generation()); params.put("expected_claim",expected.claimToken());
        int changed=jdbc.sql("UPDATE pinpop.private_enrichment_intents SET "+setters+" WHERE id=:id AND generation=:expected_generation AND claim_token IS NOT DISTINCT FROM CAST(:expected_claim AS uuid)")
                .params(params).update();
        if(changed!=1)throw new Failed(Code.GENERATION_CONFLICT);
    }
    public Optional<Claim> claim(Lane lane) {
        String due = switch(lane){case ADMISSION -> "i.state='WAITING'";case PROMOTION -> "i.state='DEFERRED_CAPACITY'";case OUTCOME -> "i.job_id IS NOT NULL";case CLEANUP -> throw new IllegalArgumentException("cleanup has no claim");};
        String turn = lane==Lane.ADMISSION?"admission_served_at":lane==Lane.PROMOTION?"promotion_served_at":"outcome_served_at";
        var owner = jdbc.sql("SELECT t.owner_id FROM pinpop.private_enrichment_owner_turns t WHERE EXISTS (SELECT 1 FROM pinpop.private_enrichment_intents i "
                + "WHERE i.owner_id=t.owner_id AND "+due+" AND i.next_check_at<=clock_timestamp() AND (i.lease_until IS NULL OR i.lease_until<=clock_timestamp())) "
                + "ORDER BY t."+turn+",t.owner_id FOR UPDATE OF t SKIP LOCKED LIMIT 1").query(UUID.class).optional();
        if(owner.isEmpty())return Optional.empty();
        var candidate=jdbc.sql("SELECT * FROM pinpop.private_enrichment_intents i WHERE i.owner_id=:owner AND "+due
                + " AND i.next_check_at<=clock_timestamp() AND (i.lease_until IS NULL OR i.lease_until<=clock_timestamp()) "
                + "ORDER BY i.first_accepted_at,i.id FOR UPDATE SKIP LOCKED LIMIT 1").param("owner",owner.get()).query(this::intent).optional();
        if(candidate.isEmpty())return Optional.empty();
        var i=candidate.get(); UUID token=UUID.randomUUID();
        jdbc.sql("UPDATE pinpop.private_enrichment_intents SET claim_token=:token,lease_until=clock_timestamp()+interval '30 seconds' WHERE id=:id")
                .param("token",token).param("id",i.id()).update();
        jdbc.sql("UPDATE pinpop.private_enrichment_owner_turns SET "+turn+"=clock_timestamp() WHERE owner_id=:owner").param("owner",owner.get()).update();
        return Optional.of(new Claim(i.id(),i.owner(),i.card(),i.epoch(),i.generation(),token));
    }
    public Optional<RetryReceipt> retryReceipt(UUID owner, UUID card, byte[] key) {
        return jdbc.sql("SELECT * FROM pinpop.private_enrichment_retry_receipts WHERE owner_id=:owner AND card_id=:card AND key_digest=:key")
                .param("owner",owner).param("card",card).param("key",key).query((rs,n)->new RetryReceipt(rs.getBytes("body_digest"),rs.getObject("data_epoch",UUID.class),
                    json.readValue(rs.getString("response"),Status.class),at(rs,"expires_at"))).optional();
    }
    public Instant retryLimitedUntil(UUID owner, Instant now) {
        // Caller holds the owner lock. Only accepted new generations consume these counters.
        return jdbc.sql("SELECT greatest(CASE WHEN count(*) FILTER (WHERE created_at>:minute)>=6 THEN min(created_at) FILTER (WHERE created_at>:minute)+interval '60 seconds' END, "
                + "CASE WHEN count(*) FILTER (WHERE created_at>=:day)>=20 THEN CAST(:day AS timestamptz)+interval '1 day' END) "
                + "FROM pinpop.private_enrichment_retry_receipts WHERE owner_id=:owner AND accepted AND created_at>=least(CAST(:minute AS timestamptz),CAST(:day AS timestamptz))")
                .param("owner",owner).param("minute",Timestamp.from(now.minusSeconds(60)))
                .param("day",Timestamp.from(now.truncatedTo(java.time.temporal.ChronoUnit.DAYS)))
                .query((rs,n)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant()).optional().orElse(null);
    }
    public void recordRetry(UUID owner, UUID epoch, byte[] key, byte[] body, Status response, boolean accepted, Instant now) {
        jdbc.sql("INSERT INTO pinpop.private_enrichment_retry_receipts(owner_id,card_id,key_digest,body_digest,data_epoch,generation,accepted,response,created_at,expires_at) "
                + "VALUES (:owner,:card,:key,:body,:epoch,:generation,:accepted,CAST(:response AS jsonb),:now,:expires)")
                .param("owner",owner).param("card",response.cardId()).param("key",key).param("body",body).param("epoch",epoch)
                .param("generation",Long.parseLong(response.generation())).param("accepted",accepted).param("response",json.writeValueAsString(response))
                .param("now",Timestamp.from(now)).param("expires",Timestamp.from(now.plusSeconds(86400))).update();
    }
    public void retainPriorJob(Intent i){
        if(i.job()==null)return;
        if(i.unresolved()||i.terminalConfirmedAt()==null||i.reason()==Reason.JOB_UNKNOWN)throw new IllegalStateException("unconfirmed intent job");
        jdbc.sql("INSERT INTO pinpop.private_enrichment_job_pins(owner_id,card_id,data_epoch,intent_generation,public_place_id,job_id,job_incarnation,job_generation,"
                +"text_status,image_status,reason,unresolved_provider_call,terminal_confirmed_at,release_due_at) VALUES "
                +"(:owner,:card,:epoch,:generation,:place,:job,:incarnation,:jobGeneration,:text,:image,:reason,false,:confirmed,:due)")
                .param("owner",i.owner()).param("card",i.card()).param("epoch",i.epoch()).param("generation",i.generation()).param("place",i.publicPlace())
                .param("job",i.job().jobId()).param("incarnation",i.job().incarnation()).param("jobGeneration",i.job().generation())
                .param("text",i.textStatus()).param("image",i.imageStatus()).param("reason",i.reason()==null?null:i.reason().name())
                .param("confirmed",Timestamp.from(i.terminalConfirmedAt())).param("due",Timestamp.from(i.terminalConfirmedAt().plusSeconds(604800))).update();
    }
    private int cleanupLane;
    public int cleanup(Instant now,int maximum) {
        if(maximum<1)return 0;
        int removed=0,empty=0;
        while(removed<maximum&&empty<3){
        int each=1,lane=Math.floorMod(cleanupLane++,3);
        int count=lane==0?jdbc.sql("DELETE FROM pinpop.private_enrichment_job_pins WHERE (owner_id,card_id,data_epoch,intent_generation) IN "
                +"(SELECT owner_id,card_id,data_epoch,intent_generation FROM pinpop.private_enrichment_job_pins WHERE release_due_at<=:now ORDER BY release_due_at LIMIT :cap)")
                .param("now",Timestamp.from(now)).param("cap",each).update():0;
        count+=lane==1?jdbc.sql("DELETE FROM pinpop.private_enrichment_retry_receipts WHERE (owner_id,card_id,key_digest) IN (SELECT owner_id,card_id,key_digest "
                + "FROM pinpop.private_enrichment_retry_receipts WHERE expires_at<=:now ORDER BY expires_at LIMIT :cap)")
                .param("now",Timestamp.from(now)).param("cap",each).update():0;
        count+=lane==2?jdbc.sql("DELETE FROM pinpop.private_enrichment_owner_turns t WHERE owner_id IN (SELECT owner_id FROM pinpop.private_enrichment_owner_turns t2 "
                + "WHERE NOT EXISTS(SELECT 1 FROM pinpop.private_enrichment_intents i WHERE i.owner_id=t2.owner_id) ORDER BY owner_id LIMIT :cap)")
                .param("cap",each).update():0;
        removed+=count;empty=count==0?empty+1:0;
        }
        return removed;
    }
    public void cancelPending(UUID owner,UUID card){
        jdbc.sql("UPDATE pinpop.private_enrichment_intents SET state='CANCELLED',reason='CARD_INACTIVE',next_check_at=NULL,claim_token=NULL,lease_until=NULL,updated_at=clock_timestamp() "
                +"WHERE owner_id=:owner AND card_id=:card AND state IN ('WAITING','DEFERRED_CAPACITY')").param("owner",owner).param("card",card).update();
    }
    private Intent intent(ResultSet rs,int ignored) throws SQLException {
        UUID epoch=rs.getObject("data_epoch",UUID.class),place=rs.getObject("public_place_id",UUID.class),job=rs.getObject("job_id",UUID.class);
        return new Intent(rs.getObject("id",UUID.class),rs.getObject("owner_id",UUID.class),rs.getObject("card_id",UUID.class),epoch,place,rs.getLong("generation"),
                rs.getObject("request_id",UUID.class),rs.getString("request_digest"),State.valueOf(rs.getString("state")),reason(rs.getString("reason")),
                at(rs,"first_accepted_at"),at(rs,"expires_at"),at(rs,"next_check_at"),at(rs,"retry_after"),rs.getInt("attempt_count"),
                job==null?null:new Link(epoch,place,job,rs.getObject("job_incarnation",UUID.class),rs.getLong("job_generation")),
                rs.getObject("claim_token",UUID.class),at(rs,"lease_until"),rs.getString("text_status"),rs.getString("image_status"),rs.getBoolean("unresolved_provider_call"),
                at(rs,"terminal_confirmed_at"),at(rs,"link_released_at"),at(rs,"updated_at"),switch(rs.getString("queue_policy")){case "deferred-enrichment.v1"->QueuePolicy.V1;case "deferred-enrichment.v2"->QueuePolicy.DEFERRED_V2;default->throw new IllegalStateException("unknown intent policy");},
                at(rs,"job_admitted_at"),at(rs,"execution_started_at"),at(rs,"execution_deadline"),at(rs,"terminal_at"),rs.getString("request_kind"));
    }
    private static Reason reason(String value) { return value==null?null:Reason.valueOf(value); }
    private static Instant at(ResultSet rs,String column)throws SQLException { var v=rs.getTimestamp(column);return v==null?null:v.toInstant(); }
    private static Object time(Instant value) { return value==null?null:Timestamp.from(value); }
    private static Map<String,Object> values(Intent i) {
        var p=new LinkedHashMap<String,Object>();
        p.put("id",i.id());p.put("owner_id",i.owner());p.put("card_id",i.card());p.put("data_epoch",i.epoch());p.put("public_place_id",i.publicPlace());
        p.put("generation",i.generation());p.put("request_id",i.requestId());p.put("request_digest",i.digest());p.put("state",i.state().name());p.put("reason",i.reason()==null?null:i.reason().name());
        p.put("first_accepted_at",time(i.firstAcceptedAt()));p.put("expires_at",time(i.expiresAt()));p.put("next_check_at",time(i.nextCheckAt()));p.put("retry_after",time(i.retryAfter()));p.put("attempt_count",i.attempts());
        p.put("job_id",i.job()==null?null:i.job().jobId());p.put("job_incarnation",i.job()==null?null:i.job().incarnation());p.put("job_generation",i.job()==null?null:i.job().generation());
        p.put("claim_token",i.claimToken());p.put("lease_until",time(i.leaseUntil()));p.put("text_status",i.textStatus());p.put("image_status",i.imageStatus());p.put("unresolved_provider_call",i.unresolved());
        p.put("terminal_confirmed_at",time(i.terminalConfirmedAt()));p.put("link_released_at",time(i.linkReleasedAt()));p.put("updated_at",time(i.updatedAt()));
        p.put("request_kind",i.requestKind());p.put("queue_policy",i.deferredPolicy()?"deferred-enrichment.v2":"deferred-enrichment.v1");p.put("job_admitted_at",time(i.jobAdmittedAt()));
        p.put("execution_started_at",time(i.executionStartedAt()));p.put("execution_deadline",time(i.executionDeadline()));p.put("terminal_at",time(i.terminalAt()));return p;
    }
}
