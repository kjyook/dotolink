package com.pinpop.placeimage.infrastructure.persistence;

import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import java.util.function.BooleanSupplier;
import com.pinpop.placeimage.application.port.out.*;

/** Fenced atomic current-set publication; zero/failed/late deliveries never remove a current set. */
public final class JdbcNeutralImageRepository implements NeutralImageRepository {
    private final JdbcClient jdbc;
    private static final String SCOPE="owner_id=:owner and data_epoch=:epoch and owner_binding_id=:binding";
    private final BooleanSupplier transactionActive;
    /** Bootstrap supplies the transaction precondition; this adapter never owns its mechanism. */
    public JdbcNeutralImageRepository(JdbcClient jdbc,BooleanSupplier transactionActive){
        this.jdbc=Objects.requireNonNull(jdbc);this.transactionActive=Objects.requireNonNull(transactionActive);
    }
    private void transaction(){if(!transactionActive.getAsBoolean())throw new IllegalStateException("neutral image requires caller transaction");}
    @Override public Optional<Claim> claim(Scope s,UUID jobId){
        transaction();Objects.requireNonNull(jobId);
        if(!eligible(s,jobId))return Optional.empty();
        scope(jdbc.sql("insert into pinpop.neutral_place_image_state(owner_id,data_epoch,owner_binding_id,fence,updated_at) values(:owner,:epoch,:binding,0,clock_timestamp()) on conflict do nothing"),s).update();
        var state=scope(jdbc.sql("select fence,active_run_id from pinpop.neutral_place_image_state where "+SCOPE+" for update"),s)
            .query((r,n)->new State(r.getLong(1),r.getObject(2,UUID.class))).single();
        if(!eligible(s,jobId))return Optional.empty();
        if(state.active()!=null) {
            boolean expired=jdbc.sql("select lease_until<=clock_timestamp() from pinpop.neutral_place_image_runs where id=:id").param("id",state.active()).query(Boolean.class).single();
            if(!expired)return Optional.empty();abandon(state.active());
            scope(jdbc.sql("update pinpop.neutral_place_image_state set active_run_id=null,updated_at=clock_timestamp() where "+SCOPE),s).update();
        }
        if(scope(jdbc.sql("select exists(select 1 from pinpop.neutral_place_image_runs where "+SCOPE+" and delivery_id=:job)"),s).param("job",jobId).query(Boolean.class).single())return Optional.empty();
        String policy=scope(jdbc.sql("select image_policy_version from pinpop.neutral_place_enrichment_jobs where id=:job and "+SCOPE),s)
            .param("job",jobId).query(String.class).single();
        UUID id=UUID.randomUUID();long fence=Math.addExact(state.fence(),1);
        Instant until=scope(jdbc.sql("""
            insert into pinpop.neutral_place_image_runs(id,owner_id,data_epoch,owner_binding_id,delivery_id,fence,state,lease_until,saved_count,reason,created_at,updated_at)
            values(:id,:owner,:epoch,:binding,:job,:fence,'PROCESSING',clock_timestamp()+interval '40 seconds',0,'PENDING',clock_timestamp(),clock_timestamp()) returning lease_until
            """),s).param("id",id).param("job",jobId).param("fence",fence).query(OffsetDateTime.class).single().toInstant();
        scope(jdbc.sql("update pinpop.neutral_place_image_state set fence=:fence,active_run_id=:id,updated_at=clock_timestamp() where "+SCOPE),s)
            .param("fence",fence).param("id",id).update();return Optional.of(new Claim(id,jobId,s,fence,until,policy));
    }
    @Override public boolean reserve(Claim c,PendingAsset a){
        transaction();if(!c.policyVersion().equals(a.policyVersion())||!owns(c))return false;
        boolean source=scope(jdbc.sql("select exists(select 1 from pinpop.neutral_place_enrichment_source_uses where id=:use and job_id=:job and "+SCOPE+" and valid_until>clock_timestamp() and retention_deadline>clock_timestamp() and jsonb_exists_all(profile_json->'capabilities',array['FETCH_IMAGE','PERSIST_IMAGE','DISPLAY_PROJECTION']) and jsonb_exists(profile_json->'fieldAllowlist','photoCandidates'))"),c.scope())
            .param("use",a.sourceUseId()).param("job",c.jobId()).query(Boolean.class).single();if(!source)return false;
        scope(jdbc.sql("""
            insert into pinpop.neutral_place_images(id,owner_id,data_epoch,owner_binding_id,job_id,run_id,source_use_id,object_key,
              source_origin,page_digest,content_hash,candidate_order,width,height,input_bytes,output_bytes,state,collected_at,policy_version)
            values(:id,:owner,:epoch,:binding,:job,:run,:use,:key,:origin,:digest,:hash,:order,:width,:height,:input,:output,'RESERVED',clock_timestamp(),:policy)
            """),c.scope()).param("id",a.id()).param("job",c.jobId()).param("run",c.id()).param("use",a.sourceUseId()).param("key",a.objectKey())
            .param("origin",a.sourceOrigin()).param("digest",a.pageDigest()).param("hash",a.contentHash()).param("order",a.candidateOrder())
            .param("width",a.width()).param("height",a.height()).param("input",a.inputBytes()).param("output",a.outputBytes()).param("policy",c.policyVersion()).update();return true;
    }
    @Override public boolean uploaded(Claim c,UUID id){transaction();return owns(c) && jdbc.sql("update pinpop.neutral_place_images set state='UPLOADED' where id=:id and run_id=:run and state='RESERVED'")
        .param("id",id).param("run",c.id()).update()==1;}
    @Override public boolean finish(Claim c,List<UUID> images,FinishReason reason){
        transaction();images=List.copyOf(images);Objects.requireNonNull(reason);
        if(images.size()>3 || new HashSet<>(images).size()!=images.size() || (reason==FinishReason.COLLECTED)!=!images.isEmpty())throw new IllegalArgumentException("invalid neutral image completion");
        if(!owns(c))return false;
        if(!images.isEmpty()) {
            int valid=jdbc.sql("""
                select count(*) from pinpop.neutral_place_images a join pinpop.neutral_place_enrichment_source_uses u on u.id=a.source_use_id
                where a.id in (:ids) and a.run_id=:run and a.state='UPLOADED' and a.display_order is null and a.policy_version=:policy
                  and u.valid_until>clock_timestamp() and u.retention_deadline>clock_timestamp()
                """).param("ids",images).param("run",c.id()).param("policy",c.policyVersion()).query(Integer.class).single();if(valid!=images.size())return false;
            for(int i=0;i<images.size();i++)jdbc.sql("update pinpop.neutral_place_images set display_order=:position where id=:id and run_id=:run")
                .param("position",i+1).param("id",images.get(i)).param("run",c.id()).update();
            scope(jdbc.sql("update pinpop.neutral_place_image_state set current_run_id=:id where "+SCOPE),c.scope()).param("id",c.id()).update();
        }
        jdbc.sql("update pinpop.neutral_place_image_runs set state=:state,saved_count=:count,reason=:reason,updated_at=clock_timestamp() where id=:id")
            .param("state",images.isEmpty()?(reason==FinishReason.NO_IMAGE?"EMPTY":"FAILED"):"READY").param("count",images.size()).param("reason",reason.name()).param("id",c.id()).update();
        scope(jdbc.sql("update pinpop.neutral_place_image_state set active_run_id=null,updated_at=clock_timestamp() where "+SCOPE),c.scope()).update();return true;
    }
    @Override public boolean recoverExpired(Scope s,UUID jobId){
        transaction();var active=scope(jdbc.sql("""
            select r.id from pinpop.neutral_place_image_state s join pinpop.neutral_place_image_runs r on r.id=s.active_run_id
            where s.owner_id=:owner and s.data_epoch=:epoch and s.owner_binding_id=:binding and r.delivery_id=:job
              and r.state='PROCESSING' and r.lease_until<=clock_timestamp() for update of s
            """),s).param("job",jobId).query(UUID.class).optional();if(active.isEmpty())return false;abandon(active.get());
        return scope(jdbc.sql("update pinpop.neutral_place_image_state set active_run_id=null,updated_at=clock_timestamp() where "+SCOPE+" and active_run_id=:id"),s).param("id",active.get()).update()==1;
    }
    @Override public boolean settled(Scope s,UUID jobId){
        return !scope(jdbc.sql("select exists(select 1 from pinpop.neutral_place_image_runs where "+SCOPE+" and delivery_id=:job and state='PROCESSING')"),s)
            .param("job",jobId).query(Boolean.class).single();
    }
    private void abandon(UUID id){jdbc.sql("update pinpop.neutral_place_image_runs set state='ABANDONED',reason='EXPIRED',updated_at=clock_timestamp() where id=:id and state='PROCESSING' and lease_until<=clock_timestamp()")
        .param("id",id).update();}
    private boolean eligible(Scope s,UUID jobId){
        return scope(jdbc.sql("select exists(select 1 from pinpop.neutral_place_enrichment_jobs where id=:job and "+SCOPE+" and status in ('READY','PARTIAL','FAILED') and input_rights_deadline>clock_timestamp())"),s)
            .param("job",jobId).query(Boolean.class).single();
    }
    private boolean owns(Claim c){
        // A SELECT predicate can be evaluated before FOR UPDATE waits. Take the scope
        // lock first, then evaluate lease/input time in a separate fresh statement.
        if(scope(jdbc.sql("select owner_binding_id from pinpop.neutral_place_image_state where "+SCOPE+" for update"),c.scope())
            .query(UUID.class).optional().isEmpty())return false;
        return scope(jdbc.sql("""
            select s.owner_binding_id from pinpop.neutral_place_image_state s
            join pinpop.neutral_place_image_runs r on r.id=s.active_run_id
            join pinpop.neutral_place_enrichment_jobs j on j.id=r.delivery_id
            where s.owner_id=:owner and s.data_epoch=:epoch and s.owner_binding_id=:binding and s.active_run_id=:id and s.fence=:fence
              and r.delivery_id=:job and r.state='PROCESSING' and r.lease_until>clock_timestamp()
              and j.input_rights_deadline>clock_timestamp() and j.status in ('READY','PARTIAL','FAILED') and j.image_policy_version=:policy
            """),c.scope()).param("id",c.id()).param("fence",c.fence()).param("job",c.jobId()).param("policy",c.policyVersion()).query(UUID.class).optional().isPresent();
    }
    @Override public Map<UUID,Current> current(UUID owner,UUID epoch,Collection<UUID> ids){
        Objects.requireNonNull(owner);Objects.requireNonNull(epoch);ids=List.copyOf(ids);if(ids.size()>50)throw new IllegalArgumentException("too many neutral bindings");
        if(ids.isEmpty())return Map.of();Map<UUID,Current> result=new LinkedHashMap<>();
        ids.forEach(id->result.put(id,new Current(ImageRepository.ReadState.NOT_COLLECTED,null,null,null,List.of(),List.of())));
        jdbc.sql("""
            select s.owner_binding_id,r.id current_run_id,r.delivery_id,j.input_observation_id,j.input_rights_deadline,
              case when last.state='PROCESSING' and last.lease_until>clock_timestamp() then 'PENDING'
                   when last.state in ('PROCESSING','ABANDONED','FAILED') then 'FAILED'
                   when last.state='EMPTY' then 'EMPTY' when last.state='READY' then 'READY' else 'NOT_COLLECTED' end read_status,
              i.id,i.object_key,i.display_order,i.width,i.height,i.output_bytes,i.collected_at,
              u.id source_use_id,u.retention_deadline source_retention
            from pinpop.neutral_place_image_state s
            left join pinpop.neutral_place_image_runs r on r.id=s.current_run_id
            left join pinpop.neutral_place_enrichment_jobs j on j.id=r.delivery_id
            left join pinpop.neutral_place_image_runs last on last.owner_id=s.owner_id and last.data_epoch=s.data_epoch and last.owner_binding_id=s.owner_binding_id and last.fence=s.fence
            left join pinpop.neutral_place_images i on i.run_id=r.id and i.display_order is not null and i.policy_version=j.image_policy_version
            left join pinpop.neutral_place_enrichment_source_uses u on u.id=i.source_use_id and u.job_id=j.id
            where s.owner_id=:owner and s.data_epoch=:epoch and s.owner_binding_id in (:ids) order by s.owner_binding_id,i.display_order
            """).param("owner",owner).param("epoch",epoch).param("ids",ids).query((r,n)->{
                UUID binding=r.getObject("owner_binding_id",UUID.class),job=r.getObject("delivery_id",UUID.class),id=r.getObject("id",UUID.class);
                var previous=result.get(binding);var assets=new ArrayList<>(previous.images());var uses=previous.sourceUseIds();Instant retention=previous.retentionDeadline();
                if(job!=null && previous.jobId()==null)retention=r.getObject("input_rights_deadline",OffsetDateTime.class).toInstant();
                UUID used=r.getObject("source_use_id",UUID.class);
                if(used!=null) {
                    if(!uses.contains(used)){var next=new ArrayList<>(uses);next.add(used);uses=List.copyOf(next);}
                    Instant deadline=r.getObject("source_retention",OffsetDateTime.class).toInstant();if(deadline.isBefore(retention))retention=deadline;
                }
                if(id!=null)assets.add(new ImageRepository.StoredAsset(id,r.getString("object_key"),r.getInt("display_order"),r.getInt("width"),r.getInt("height"),r.getInt("output_bytes"),r.getObject("collected_at",OffsetDateTime.class).toInstant()));
                result.put(binding,new Current(ImageRepository.ReadState.valueOf(r.getString("read_status")),job,r.getObject("input_observation_id",UUID.class),retention,uses,assets));return true;
            }).list();return Map.copyOf(result);
    }
    private record State(long fence,UUID active){}
    private static JdbcClient.StatementSpec scope(JdbcClient.StatementSpec sql,Scope s){return sql.param("owner",s.ownerId()).param("epoch",s.dataEpoch()).param("binding",s.ownerBindingId());}
}
