package com.pinpop.placeenrichment.infrastructure.persistence;

import java.sql.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;

/** Plain JDBC over the existing pool. The caller commits reservations before any external I/O. */
public final class JdbcNeutralEnrichmentRepository implements NeutralEnrichmentSchedulingPort,
        NeutralEnrichmentJobPort,NeutralEnrichmentResultPort,NeutralEnrichmentOutboxPort,NeutralEnrichmentReadPort {
    private final JdbcClient jdbc;
    private final com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext traces;
    private final NeutralEnrichmentJsonCodec json=new NeutralEnrichmentJsonCodec();
    private static final String SCOPE="owner_id=:owner and data_epoch=:epoch and owner_binding_id=:binding";
    public JdbcNeutralEnrichmentRepository(JdbcClient jdbc){this(jdbc, com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.none());}
    public JdbcNeutralEnrichmentRepository(JdbcClient jdbc, com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext traces){this.jdbc=Objects.requireNonNull(jdbc);this.traces=Objects.requireNonNull(traces);}
    private static void transaction(){if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("neutral enrichment requires caller transaction");}
    @Override public Instant databaseNow(){return jdbc.sql("select date_trunc('second',clock_timestamp())").query(OffsetDateTime.class).single().toInstant();}
    @Override public Optional<NeutralEnrichmentJob> find(UUID id,boolean lock){
        if(lock)transaction();return jdbc.sql("select * from pinpop.neutral_place_enrichment_jobs where id=:id"+(lock?" for update":"")).param("id",id).query(this::job).optional();
    }
    @Override public Optional<NeutralEnrichmentJob> latestJob(NeutralEnrichmentScope value){
        return scope(jdbc.sql("select * from pinpop.neutral_place_enrichment_jobs where "+SCOPE+" order by generation desc limit 1"),value).query(this::job).optional();
    }
    @Override public ScheduleResult schedule(ScheduleCommand c){
        transaction();
        var binding=jdbc.sql("select id from pinpop.place_identities where id=:binding and owner_id=:owner and data_epoch=:epoch for update")
            .param("binding",c.scope().ownerBindingId()).param("owner",c.scope().ownerId()).param("epoch",c.scope().dataEpoch()).query(UUID.class).optional();
        if(binding.isEmpty())return declined();
        var existing=scope(jdbc.sql("select * from pinpop.neutral_place_enrichment_jobs where "+SCOPE+" and input_observation_id=:input and policy_version=:policy"),c.scope())
            .param("input",c.inputObservationId()).param("policy",c.pins().policyVersion()).query(this::job).optional();
        if(existing.isPresent())return new ScheduleResult(Admission.EXISTING,existing.get());
        var leaf=scope(jdbc.sql("select * from pinpop.neutral_place_enrichment_jobs where "+SCOPE+" and policy_version=:policy order by generation desc limit 1 for update"),c.scope())
            .param("policy",c.pins().policyVersion()).query(this::job).optional();
        if(leaf.isPresent() && (!c.newlyAdoptedObservation() || leaf.get().status()!=Status.SKIPPED || leaf.get().terminalReason()!=Reason.STALE_TARGET))return declined();
        Instant now=databaseNow();
        if(!now.isBefore(c.pins().inputRightsDeadline()) || !c.pins().profile(Source.NAVER_PUBLIC_HTML).orElseThrow().permitsQuery(List.of("name","address"),now))return declined();
        // Verify this observation belongs to the locked private identity and cannot extend its rights.
        boolean input=jdbc.sql("""
            select exists(select 1 from pinpop.place_observations o join pinpop.place_observation_rights r on r.id=o.rights_id
              where o.id=:input and o.place_id=:binding and o.owner_id=:owner and o.data_epoch=:epoch
                and r.valid_until>:now and r.retention_deadline>=:deadline and r.valid_until>=:deadline)
            """).param("input",c.inputObservationId()).param("binding",c.scope().ownerBindingId()).param("owner",c.scope().ownerId())
            .param("epoch",c.scope().dataEpoch()).param("now",at(now)).param("deadline",at(c.pins().inputRightsDeadline())).query(Boolean.class).single();
        if(!input)return declined();
        if(leaf.isPresent()) {
            boolean adopted=jdbc.sql("""
                select exists(select 1 from pinpop.user_place_cards where user_id=:owner and data_epoch=:epoch
                  and neutral_place_id=:binding and neutral_observation_id=:input and storage_state='ACTIVE')
                """).param("owner",c.scope().ownerId()).param("epoch",c.scope().dataEpoch()).param("binding",c.scope().ownerBindingId()).param("input",c.inputObservationId()).query(Boolean.class).single();
            if(!adopted)return declined();
        }
        String originTraceparent = persistableOrigin(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.capture(traces));
        scope(jdbc.sql("""
            insert into pinpop.neutral_place_enrichment_jobs(id,owner_id,data_epoch,owner_binding_id,input_observation_id,
              policy_version,parser_version,image_policy_version,description_policy_version,predecessor_job_id,generation,status,
              requested_at,next_attempt_at,attempt_count,processing_fence,provider_call_count,call_observations,budget,prospective_authorizations,input_rights_deadline%s)
            values(:id,:owner,:epoch,:binding,:input,:policy,:parser,:image,:description,:predecessor,:generation,'PENDING',
              :now,:now,0,0,0,'[]',cast(:budget as jsonb),cast(:profiles as jsonb),:deadline%s)
            """.formatted(originTraceparent == null ? "" : ",origin_traceparent", originTraceparent == null ? "" : ",:origin_traceparent")),c.scope())
            .param("origin_traceparent",originTraceparent,Types.VARCHAR).param("id",c.jobId()).param("input",c.inputObservationId()).param("policy",c.pins().policyVersion())
            .param("parser",c.pins().parserVersion()).param("image",c.pins().imagePolicyVersion()).param("description",c.pins().descriptionPolicyVersion())
            .param("predecessor",leaf.map(NeutralEnrichmentJob::id).orElse(null),Types.OTHER).param("generation",leaf.map(j->Math.addExact(j.generation(),1)).orElse(0L))
            .param("now",at(now)).param("budget",json.writeBudget(c.pins().budget())).param("profiles",json.writeProfiles(c.pins().prospectiveAuthorizations()))
            .param("deadline",at(c.pins().inputRightsDeadline())).update();
        scope(jdbc.sql("""
            insert into pinpop.neutral_place_enrichment_outbox(id,job_id,owner_id,data_epoch,owner_binding_id,event_type,status,publish_count,requested_at)
            values(:id,:job,:owner,:epoch,:binding,'PLACE_ENRICHMENT_REQUESTED_V2','PENDING',0,:now)
            """),c.scope()).param("id",c.outboxId()).param("job",c.jobId()).param("now",at(now)).update();
        return new ScheduleResult(Admission.CREATED,find(c.jobId(),false).orElseThrow());
    }
    private static ScheduleResult declined(){return new ScheduleResult(Admission.DECLINED,null);}
    @Override public Optional<NeutralEnrichmentJob> claimDue(UUID id,UUID attemptId,UUID token){
        transaction();Objects.requireNonNull(attemptId);Objects.requireNonNull(token);var current=find(id,true);Instant now=databaseNow();
        if(current.isEmpty())return Optional.empty();var job=current.get();
        if(job.status()!=Status.PENDING && job.status()!=Status.RETRY_WAIT || job.attemptCount()>=3 || job.nextAttemptAt().isAfter(now))return Optional.empty();
        jdbc.sql("""
            update pinpop.neutral_place_enrichment_jobs set status='PROCESSING',attempt_count=attempt_count+1,
              processing_fence=processing_fence+1,processing_token=:token,processing_until=:until where id=:id
            """).param("id",id).param("token",token).param("until",at(now.plusSeconds(180))).update();
        scope(jdbc.sql("""
            insert into pinpop.neutral_place_enrichment_attempts(id,job_id,owner_id,data_epoch,owner_binding_id,attempt_no,processing_fence,processing_token,status,started_at)
            values(:attempt,:job,:owner,:epoch,:binding,:number,:fence,:token,'PROCESSING',:now)
            """),job.scope()).param("attempt",attemptId).param("job",id).param("number",job.attemptCount()+1).param("fence",job.processingFence()+1)
            .param("token",token).param("now",at(now)).update();
        return find(id,false);
    }
    @Override public List<NeutralEnrichmentSourceUse> sourceUses(UUID jobId){
        return jdbc.sql("select * from pinpop.neutral_place_enrichment_source_uses where job_id=:id order by source")
            .param("id",jobId).query((r,n)->new NeutralEnrichmentSourceUse(r.getObject("id",UUID.class),jobId,readScope(r),
                json.readProfiles("["+r.getString("profile_json")+"]").getFirst(),time(r,"first_reserved_at"))).list();
    }
    @Override public Reservation reserveCall(UUID id,long fence,UUID token,Operation operation,List<EnrichmentSourceProfile> sources){
        transaction();Objects.requireNonNull(operation);sources=List.copyOf(sources);var found=find(id,true);Instant now=databaseNow();
        if(found.isEmpty() || !found.get().owns(fence,token,now))return reservation(ReservationStatus.FENCE_LOST);
        var job=found.get();if(!now.isBefore(job.pins().inputRightsDeadline()))return reservation(ReservationStatus.CAPABILITY_EXPIRED);
        if(job.calls().size()>=16 || job.calls().stream().filter(c->c.operation()==operation).count()>=operation.maxDispatch())return reservation(ReservationStatus.CALL_LIMIT);
        if(sources.isEmpty() || sources.size()>2 || sources.stream().map(EnrichmentSourceProfile::source).distinct().count()!=sources.size())throw new IllegalArgumentException("invalid dispatch sources");
        for(var source:sources) {
            var pin=job.pins().profile(source.source());
            if(pin.isEmpty() || !pin.get().equals(source) || !source.activeAt(now))return reservation(ReservationStatus.CAPABILITY_EXPIRED);
        }
        if(!operationSources(operation,sources,now))return reservation(ReservationStatus.CAPABILITY_EXPIRED);
        var used=sourceUses(id);var bySource=new EnumMap<Source,NeutralEnrichmentSourceUse>(Source.class);used.forEach(u->bySource.put(u.profile().source(),u));
        var additions=new ArrayList<NeutralEnrichmentSourceUse>();var sourceIds=new ArrayList<UUID>();
        for(var source:sources) {
            var use=bySource.get(source.source());
            if(use==null) {
                if(operation.model())return reservation(ReservationStatus.CAPABILITY_EXPIRED);
                use=new NeutralEnrichmentSourceUse(UUID.randomUUID(),id,job.scope(),source,now);additions.add(use);
            } else if(!use.profile().equals(source))return reservation(ReservationStatus.CAPABILITY_EXPIRED);
            sourceIds.add(use.id());
        }
        BigDecimal reserved;
        try {reserved=job.pins().budget().reservation(operation,now);}catch(IllegalArgumentException expired){return reservation(ReservationStatus.BUDGET_EXHAUSTED);}
        var call=NeutralEnrichmentCall.reserve(operation,job.calls().size(),reserved,sourceIds);var calls=new ArrayList<>(job.calls());calls.add(call);
        try {NeutralEnrichmentCall.requireLedger(calls,job.pins().budget().jobMaxUsd());}catch(IllegalArgumentException exhausted){return reservation(ReservationStatus.BUDGET_EXHAUSTED);}
        // No writes precede any declining condition. Source-use and UNKNOWN consume the same commit.
        for(var use:additions) insertSource(use);
        jdbc.sql("update pinpop.neutral_place_enrichment_jobs set provider_call_count=:count,call_observations=cast(:calls as jsonb) where id=:id")
            .param("id",id).param("count",calls.size()).param("calls",json.writeCalls(calls)).update();
        return new Reservation(ReservationStatus.RESERVED,call);
    }
    private static boolean operationSources(Operation op,List<EnrichmentSourceProfile> sources,Instant now){
        if(op.model())return sources.stream().allMatch(p->p.modelInput() && (sources.size()==1 || p.capabilities().contains(Capability.COMBINE_SOURCES)));
        var source=op==Operation.NAVER_DIRECT_HTTP?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB;
        var fields=switch(op){case NAVER_DIRECT_HTTP->List.of("name","address");case TAVILY_SEARCH->List.of("name","address","missingFields");default->List.of("selectedUrls");};
        return sources.size()==1 && sources.getFirst().source()==source && sources.getFirst().permitsQuery(fields,now)
            && sources.getFirst().capabilities().contains(Capability.FETCH_PUBLIC_DOCUMENT);
    }
    private static Reservation reservation(ReservationStatus status){return new Reservation(status,null);}
    private void insertSource(NeutralEnrichmentSourceUse use){
        var p=use.profile();scope(jdbc.sql("""
            insert into pinpop.neutral_place_enrichment_source_uses(id,job_id,owner_id,data_epoch,owner_binding_id,
              source,profile_id,revision_digest,profile_json,valid_until,retention_deadline,first_reserved_at)
            values(:id,:job,:owner,:epoch,:binding,:source,:profile,:revision,cast(:json as jsonb)->0,:valid,:retention,:now)
            """),use.scope()).param("id",use.id()).param("job",use.jobId()).param("source",p.source().name()).param("profile",p.profileId())
            .param("revision",p.revisionDigest()).param("json",json.writeProfiles(List.of(p))).param("valid",at(p.validUntil()))
            .param("retention",at(p.retentionDeadline())).param("now",at(use.firstReservedAt())).update();
    }
    @Override public boolean completeCall(UUID id,long fence,UUID token,NeutralEnrichmentCall observation){
        transaction();var found=find(id,true);Instant now=databaseNow();
        if(found.isEmpty() || !found.get().owns(fence,token,now))return false;var job=found.get();int ordinal=observation.ordinal();
        if(ordinal>=job.calls().size())return false;var reserved=job.calls().get(ordinal);
        if(reserved.outcome()!=Outcome.UNKNOWN || observation.outcome()==Outcome.UNKNOWN || observation.operation()!=reserved.operation()
            || observation.reservedUsd().compareTo(reserved.reservedUsd())!=0 || !observation.sourceUseIds().equals(reserved.sourceUseIds()))return false;
        var calls=new ArrayList<>(job.calls());calls.set(ordinal,observation);NeutralEnrichmentCall.requireLedger(calls,job.pins().budget().jobMaxUsd());
        return jdbc.sql("update pinpop.neutral_place_enrichment_jobs set call_observations=cast(:calls as jsonb) where id=:id")
            .param("id",id).param("calls",json.writeCalls(calls)).update()==1;
    }
    @Override public Optional<NeutralEnrichmentJob> recoverExpired(UUID id){
        transaction();var found=find(id,true);Instant now=databaseNow();
        if(found.isEmpty() || found.get().status()!=Status.PROCESSING || now.isBefore(found.get().processingUntil()))return Optional.empty();
        var job=found.get();
        // Only the coordinator may decide to call this for a viable later stage. No outbox is created.
        if(job.attemptCount()>=3)return found;
        jdbc.sql("update pinpop.neutral_place_enrichment_attempts set status='ABANDONED',reason='EXPIRED',finished_at=:now where job_id=:id and processing_fence=:fence and status='PROCESSING'")
            .param("id",id).param("fence",job.processingFence()).param("now",at(now)).update();
        jdbc.sql("update pinpop.neutral_place_enrichment_jobs set status='RETRY_WAIT',processing_token=null,processing_until=null,next_attempt_at=:now where id=:id")
            .param("id",id).param("now",at(now)).update();return find(id,false);
    }
    @Override public boolean settleExpired(UUID id,UUID snapshotId,NeutralEnrichmentResult result){
        transaction();Objects.requireNonNull(snapshotId);
        if(result.status()!=Status.FAILED && result.status()!=Status.SKIPPED)throw new IllegalArgumentException("expired lease cannot publish facts");
        var found=find(id,true);Instant now=databaseNow();
        if(found.isEmpty() || found.get().status()!=Status.PROCESSING || now.isBefore(found.get().processingUntil()))return false;
        return persistLocked(found.get(),snapshotId,result,now);
    }
    @Override public boolean persist(UUID id,long fence,UUID token,UUID snapshotId,NeutralEnrichmentResult result){
        transaction();Objects.requireNonNull(snapshotId);var found=find(id,true);Instant now=databaseNow();
        if(found.isEmpty() || !found.get().owns(fence,token,now))return false;var job=found.get();return persistLocked(job,snapshotId,result,now);
    }
    private boolean persistLocked(NeutralEnrichmentJob job,UUID snapshotId,NeutralEnrichmentResult result,Instant now){
        try (var span = com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.persist(traces)) {
            boolean written = persistResult(job,snapshotId,result,now); span.written(written); return written;
        }
    }
    private boolean persistResult(NeutralEnrichmentJob job,UUID snapshotId,NeutralEnrichmentResult result,Instant now){
        UUID id=job.id();long fence=job.processingFence();UUID token=job.processingToken();
        if(!result.terminal() || result.researchedAt()!=null && result.researchedAt().isAfter(now))throw new IllegalArgumentException("invalid terminal result time");
        // The result may have been prepared before waiting for the job lock. Persist one
        // fresh terminal instant in the graph, snapshot, attempt and job; citation times stay fixed.
        result=new NeutralEnrichmentResult(result.status(),result.policyVersion(),result.status()==Status.SKIPPED?null:now,
            result.reason(),result.fields(),result.facts(),result.citations(),result.keywords(),result.conflicts(),result.warnings(),result.description(),result.fieldSummaries(),result.practicalDetails());
        result.requireTerminalAt(now);
        var uses=sourceUses(id);Instant retention=NeutralEnrichmentSourceUse.retention(job.pins().inputRightsDeadline(),uses);
        if(result.status()==Status.READY || result.status()==Status.PARTIAL) {
            if(!now.isBefore(retention) || !NeutralEnrichmentProjectionRights.permits(result,
                uses.stream().map(NeutralEnrichmentSourceUse::profile).toList(),now))return false;
        }
        boolean summaries=com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.fromPin(job.pins().parserVersion()).reviewSummaries();
        var insert=scope(jdbc.sql("""
            insert into pinpop.neutral_place_enrichment_snapshots(id,job_id,owner_id,data_epoch,owner_binding_id,schema_version,policy_version,
              status,terminal_reason,researched_at,terminal_at,retention_deadline,source_use_1_id,source_use_2_id,result_json%s)
            values(:id,:job,:owner,:epoch,:binding,:schema,:policy,:status,:reason,:researched,:terminal,:retention,:source1,:source2,cast(:result as jsonb)%s)
            """.formatted(summaries?",field_summaries,practical_details":"",summaries?",cast(:summaries as jsonb),cast(:practical as jsonb)":"")),job.scope()).param("id",snapshotId).param("job",id).param("schema",NeutralEnrichmentSnapshot.SCHEMA).param("policy",result.policyVersion())
            .param("status",result.status().name()).param("reason",result.reason()==null?null:result.reason().name(),Types.VARCHAR)
            .param("researched",at(result.researchedAt()),Types.TIMESTAMP_WITH_TIMEZONE).param("terminal",at(now)).param("retention",at(retention))
            .param("source1",uses.isEmpty()?null:uses.getFirst().id(),Types.OTHER).param("source2",uses.size()<2?null:uses.get(1).id(),Types.OTHER)
            .param("result",json.writeResult(result));
        if(summaries)insert.param("summaries",NeutralFieldSummaryJsonCodec.write(result)).param("practical",NeutralPracticalDetailsJsonCodec.write(result));
        insert.update();
        jdbc.sql("""
            update pinpop.neutral_place_enrichment_attempts set status=:status,reason=:reason,finished_at=:now
            where job_id=:id and processing_fence=:fence and processing_token=:token and status='PROCESSING'
            """).param("status",result.status()==Status.READY?"SUCCEEDED":result.status().name()).param("reason",result.reason()==null?null:result.reason().name(),Types.VARCHAR)
            .param("now",at(now)).param("id",id).param("fence",fence).param("token",token).update();
        jdbc.sql("""
            update pinpop.neutral_place_enrichment_jobs set status=:status,terminal_reason=:reason,terminal_at=:now,
              next_attempt_at=null,processing_token=null,processing_until=null where id=:id
            """).param("status",result.status().name()).param("reason",result.reason()==null?null:result.reason().name(),Types.VARCHAR).param("now",at(now)).param("id",id).update();
        return true;
    }
    @Override public Optional<NeutralEnrichmentSnapshot> latest(NeutralEnrichmentScope scope){
        return latestJob(scope).flatMap(job->snapshot(job.id()));
    }
    @Override public Optional<NeutralEnrichmentSnapshot> snapshot(UUID id){
        var job=find(id,false);if(job.isEmpty())return Optional.empty();var uses=sourceUses(id);
        return jdbc.sql("select s.*,to_jsonb(s)->'field_summaries' optional_field_summaries,to_jsonb(s)->'practical_details' optional_practical_details from pinpop.neutral_place_enrichment_snapshots s where job_id=:id").param("id",id).query((r,n)->{
            List<UUID> refs=new ArrayList<>();UUID first=r.getObject("source_use_1_id",UUID.class),second=r.getObject("source_use_2_id",UUID.class);
            if(first!=null)refs.add(first);if(second!=null)refs.add(second);
            if(!refs.equals(uses.stream().map(NeutralEnrichmentSourceUse::id).toList())
                || !time(r,"retention_deadline").equals(NeutralEnrichmentSourceUse.retention(job.get().pins().inputRightsDeadline(),uses)))throw new IllegalStateException("snapshot rights mismatch");
            return new NeutralEnrichmentSnapshot(r.getObject("id",UUID.class),id,readScope(r),job.get().inputObservationId(),time(r,"terminal_at"),time(r,"retention_deadline"),uses,NeutralPracticalDetailsJsonCodec.read(NeutralFieldSummaryJsonCodec.read(json.readResult(r.getString("result_json")),r.getString("optional_field_summaries")),r.getString("optional_practical_details")));
        }).optional();
    }
    @Override public Map<UUID,NeutralEnrichmentReadPort.Row> latest(UUID owner,UUID epoch,Collection<UUID> bindings){
        bindings=List.copyOf(bindings);if(bindings.size()>50)throw new IllegalArgumentException("neutral reader cap");if(bindings.isEmpty())return Map.of();
        var jobs=jdbc.sql("select distinct on (owner_binding_id) * from pinpop.neutral_place_enrichment_jobs where owner_id=:owner and data_epoch=:epoch and owner_binding_id in (:bindings) order by owner_binding_id,generation desc")
            .param("owner",owner).param("epoch",epoch).param("bindings",bindings).query(this::job).list();
        var result=new LinkedHashMap<UUID,NeutralEnrichmentReadPort.Row>();readRows(jobs).values().forEach(row->result.put(row.job().scope().ownerBindingId(),row));return Map.copyOf(result);
    }
    @Override public Map<UUID,NeutralEnrichmentReadPort.Row> byJob(UUID owner,UUID epoch,Collection<UUID> ids){
        ids=List.copyOf(ids);if(ids.size()>50)throw new IllegalArgumentException("neutral reader cap");if(ids.isEmpty())return Map.of();
        return readRows(jdbc.sql("select * from pinpop.neutral_place_enrichment_jobs where owner_id=:owner and data_epoch=:epoch and id in (:ids)")
            .param("owner",owner).param("epoch",epoch).param("ids",ids).query(this::job).list());
    }
    private Map<UUID,NeutralEnrichmentReadPort.Row> readRows(List<NeutralEnrichmentJob> selected){
        if(selected.isEmpty())return Map.of();var jobs=new LinkedHashMap<UUID,NeutralEnrichmentJob>();selected.forEach(j->jobs.put(j.id(),j));
        var sources=new HashMap<UUID,List<NeutralEnrichmentSourceUse>>();
        jdbc.sql("select * from pinpop.neutral_place_enrichment_source_uses where job_id in (:ids) order by job_id,source").param("ids",jobs.keySet())
            .query((r,n)->new NeutralEnrichmentSourceUse(r.getObject("id",UUID.class),r.getObject("job_id",UUID.class),readScope(r),json.readProfiles("["+r.getString("profile_json")+"]").getFirst(),time(r,"first_reserved_at")))
            .list().forEach(use->sources.computeIfAbsent(use.jobId(),id->new ArrayList<>()).add(use));
        var snapshots=new HashMap<UUID,NeutralEnrichmentSnapshot>();
        jdbc.sql("select s.*,to_jsonb(s)->'field_summaries' optional_field_summaries,to_jsonb(s)->'practical_details' optional_practical_details from pinpop.neutral_place_enrichment_snapshots s where job_id in (:ids)").param("ids",jobs.keySet()).query((r,n)->{
            UUID jobId=r.getObject("job_id",UUID.class);var job=jobs.get(jobId);var used=sources.getOrDefault(jobId,List.of());
            var refs=new ArrayList<UUID>();UUID first=r.getObject("source_use_1_id",UUID.class),second=r.getObject("source_use_2_id",UUID.class);if(first!=null)refs.add(first);if(second!=null)refs.add(second);
            if(!refs.equals(used.stream().map(NeutralEnrichmentSourceUse::id).toList())
                    ||!time(r,"retention_deadline").equals(NeutralEnrichmentSourceUse.retention(job.pins().inputRightsDeadline(),used)))throw new IllegalStateException("snapshot rights mismatch");
            var snapshot=new NeutralEnrichmentSnapshot(r.getObject("id",UUID.class),jobId,readScope(r),job.inputObservationId(),time(r,"terminal_at"),time(r,"retention_deadline"),used,NeutralPracticalDetailsJsonCodec.read(NeutralFieldSummaryJsonCodec.read(json.readResult(r.getString("result_json")),r.getString("optional_field_summaries")),r.getString("optional_practical_details")));
            if(!snapshot.scope().equals(job.scope())||snapshot.result().status()!=job.status()||snapshot.result().reason()!=job.terminalReason()||!snapshot.terminalAt().equals(job.terminalAt()))throw new IllegalStateException("terminal snapshot mismatch");
            snapshots.put(jobId,snapshot);return true;
        }).list();
        var result=new LinkedHashMap<UUID,NeutralEnrichmentReadPort.Row>();jobs.forEach((id,job)->{
            if(job.terminal()!=(snapshots.get(id)!=null))throw new IllegalStateException("terminal snapshot missing");
            result.put(id,new NeutralEnrichmentReadPort.Row(job,snapshots.get(id),sources.getOrDefault(id,List.of())));
        });return Map.copyOf(result);
    }
    @Override public List<Claim> claimBatch(UUID token){
        transaction();Objects.requireNonNull(token);Instant now=databaseNow();
        var ids=jdbc.sql("""
            select id from pinpop.neutral_place_enrichment_outbox where status='PENDING' or status='CLAIMED' and claim_until<=:now
            order by requested_at,id for update skip locked limit 20
            """).param("now",at(now)).query(UUID.class).list();now=databaseNow();var claims=new ArrayList<Claim>();
        for(UUID id:ids) {
            jdbc.sql("update pinpop.neutral_place_enrichment_outbox set status='CLAIMED',claim_token=:token,claim_until=:until,publish_count=publish_count+1 where id=:id")
                .param("token",token).param("until",at(now.plusSeconds(30))).param("id",id).update();claims.add(outbox(id).orElseThrow());
        }return List.copyOf(claims);
    }
    @Override public Optional<Claim> renew(UUID id,UUID token){
        transaction();if(!lockOutbox(id))return Optional.empty();Instant now=databaseNow();int changed=jdbc.sql("""
            update pinpop.neutral_place_enrichment_outbox set claim_until=:until
            where id=:id and status='CLAIMED' and claim_token=:token and claim_until>:now
            """).param("id",id).param("token",token).param("until",at(now.plusSeconds(30))).param("now",at(now)).update();return changed==1?outbox(id):Optional.empty();
    }
    @Override public boolean published(UUID id,UUID token){
        transaction();if(!lockOutbox(id))return false;Instant now=databaseNow();return jdbc.sql("""
            update pinpop.neutral_place_enrichment_outbox set status='PUBLISHED',claim_token=null,claim_until=null,published_at=:now
            where id=:id and status='CLAIMED' and claim_token=:token and claim_until>:now
            """).param("id",id).param("token",token).param("now",at(now)).update()==1;
    }
    private boolean lockOutbox(UUID id){
        return jdbc.sql("select id from pinpop.neutral_place_enrichment_outbox where id=:id for update")
            .param("id",id).query(UUID.class).optional().isPresent();
    }
    private Optional<Claim> outbox(UUID id){return jdbc.sql("select o.*,to_jsonb(j)->>'origin_traceparent' as origin_traceparent from pinpop.neutral_place_enrichment_outbox o join pinpop.neutral_place_enrichment_jobs j on j.id=o.job_id where o.id=:id and o.status='CLAIMED'").param("id",id)
        .query((r,n)->new Claim(id,r.getObject("job_id",UUID.class),readScope(r),time(r,"requested_at"),r.getObject("claim_token",UUID.class),time(r,"claim_until"),r.getInt("publish_count"),r.getString("origin_traceparent"))).optional();}
    private NeutralEnrichmentJob job(ResultSet r,int row)throws SQLException {
        var pins=new NeutralEnrichmentPins(r.getString("policy_version"),r.getString("parser_version"),r.getString("image_policy_version"),r.getString("description_policy_version"),
            time(r,"input_rights_deadline"),json.readProfiles(r.getString("prospective_authorizations")),json.readBudget(r.getString("budget")));
        var calls=json.readCalls(r.getString("call_observations"));if(calls.size()!=r.getInt("provider_call_count"))throw new IllegalStateException("call count mismatch");
        return new NeutralEnrichmentJob(r.getObject("id",UUID.class),readScope(r),r.getObject("input_observation_id",UUID.class),r.getObject("predecessor_job_id",UUID.class),r.getLong("generation"),pins,
            Status.valueOf(r.getString("status")),time(r,"requested_at"),time(r,"next_attempt_at"),r.getInt("attempt_count"),r.getLong("processing_fence"),r.getObject("processing_token",UUID.class),
            time(r,"processing_until"),r.getString("terminal_reason")==null?null:Reason.valueOf(r.getString("terminal_reason")),time(r,"terminal_at"),calls);
    }
    private static JdbcClient.StatementSpec scope(JdbcClient.StatementSpec sql,NeutralEnrichmentScope scope){return sql.param("owner",scope.ownerId()).param("epoch",scope.dataEpoch()).param("binding",scope.ownerBindingId());}
    private static NeutralEnrichmentScope readScope(ResultSet r)throws SQLException{return new NeutralEnrichmentScope(r.getObject("owner_id",UUID.class),r.getObject("data_epoch",UUID.class),r.getObject("owner_binding_id",UUID.class));}
    private static Instant time(ResultSet r,String col)throws SQLException{var value=r.getObject(col,OffsetDateTime.class);return value==null?null:value.toInstant();}
    private static OffsetDateTime at(Instant t){return t==null?null:t.atOffset(ZoneOffset.UTC);}
    // Older supported local schemas have no telemetry column. Never attempt a failing INSERT
    // and retry inside the business transaction. Deployments still migrate before app rollout.
    private Boolean traceOriginColumn;
    private synchronized String persistableOrigin(String captured) {
        if (captured == null) return null;
        if (traceOriginColumn == null) {
            traceOriginColumn = jdbc.sql("""
                select exists(select 1 from pg_catalog.pg_attribute
                  where attrelid = 'pinpop.neutral_place_enrichment_jobs'::regclass
                    and attname = 'origin_traceparent' and attnum > 0 and not attisdropped)
                """).query(Boolean.class).single();
        }
        return traceOriginColumn ? captured : null;
    }
}
