package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.PhotoPolicy;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.TerminalObservation;
import java.util.function.Consumer;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
/** Durable cleanup inventory survives publication crashes, flag disablement and requester withdrawal. */
public final class SharedEnrichmentMaintenanceStore {
    public record Deletion(UUID image,UUID lease){}
    // Share the database-only capability query without a reverse Java domain dependency.
    // This reads catalog/privilege metadata, never owner/state/payload from private rows.
    private static final String INTENT_PIN_READINESS=loadIntentPinReadiness();
    private static String loadIntentPinReadiness(){
        try(var stream=SharedEnrichmentMaintenanceStore.class.getResourceAsStream("/saved-place-card/enrichment-intents-v1/readiness.sql")){
            if(stream==null)throw new IllegalStateException("intent pin readiness resource missing");
            return new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        }catch(java.io.IOException failure){throw new IllegalStateException("intent pin readiness unavailable");}
    }
    private final JdbcClient jdbc;
    public SharedEnrichmentMaintenanceStore(JdbcClient jdbc){this.jdbc=jdbc;}
    private java.util.function.Supplier<Set<UUID>> recommendationSources=Set::of;
    public SharedEnrichmentMaintenanceStore withRecommendationSources(java.util.function.Supplier<Set<UUID>> retained){recommendationSources=retained;return this;}
    public long[] counts(){return jdbc.sql("""
        select (select count(*) from pinpop.shared_place_enrichment_jobs where terminal_at is null and processing_deadline<=clock_timestamp()) overdue,
          count(*) filter(where image_id is not null and completed_at is null and due_at<=clock_timestamp()) backlog,
          coalesce(max(extract(epoch from clock_timestamp()-due_at)) filter(where image_id is not null and completed_at is null and due_at<=clock_timestamp()),0)::bigint oldest
        from pinpop.shared_place_enrichment_cleanup
        """).query((rs,n)->new long[]{rs.getLong("overdue"),rs.getLong("backlog"),rs.getLong("oldest")}).single();}
    public com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Jobs jobs(){
        return jdbc.sql("""
            select count(*) filter (where origin='USER' and not running) user_ready,
                   count(*) filter (where origin='USER' and running) user_running,
                   count(*) filter (where origin='OPERATOR' and not running) operator_ready,
                   count(*) filter (where origin='OPERATOR' and running) operator_running,
                   exists(select 1 from pinpop.shared_place_enrichment_cleanup c
                     where c.image_id is null and c.worker_admission_ready
                       and c.supervised_at>clock_timestamp()-interval '30 seconds') dispatch_ready
            from (select coalesce(to_jsonb(j)->>'admission_origin','USER') origin, processing_token is not null running
                  from pinpop.shared_place_enrichment_jobs j where terminal_at is null) active
            """).query((row,n)->new com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Jobs(
                row.getLong("user_ready"),row.getLong("user_running"),row.getLong("operator_ready"),row.getLong("operator_running"),row.getBoolean("dispatch_ready"))).single();
    }
    public void supervised(boolean admitting){jdbc.sql("update pinpop.shared_place_enrichment_cleanup set supervised_at=clock_timestamp(),worker_admission_ready=:ready where image_id is null").param("ready",admitting).update();}
    public void supervised(boolean admitting,boolean photos){
        if(!photoPins()){supervised(admitting);return;}
        jdbc.sql("update pinpop.shared_place_enrichment_cleanup set supervised_at=clock_timestamp(),worker_admission_ready=:ready,photo_worker_ready=:photos where image_id is null").param("ready",admitting).param("photos",admitting&&photos).update();
    }
    public void cleaned(){jdbc.sql("update pinpop.shared_place_enrichment_cleanup set cleaned_at=clock_timestamp() where image_id is null and not exists(select 1 from pinpop.shared_place_enrichment_cleanup c where c.image_id is not null and c.completed_at is null and c.due_at<=clock_timestamp())").update();}
    private void policyLock(){jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.shared-policy.v1',0))").query((r,n)->true).single();}
    private boolean photoPins(){return jdbc.sql("select exists(select 1 from pg_attribute where attrelid='pinpop.shared_place_enrichment_jobs'::regclass and attname='reused_snapshot_id' and not attisdropped)").query(Boolean.class).single();}
    private void fenceExpiredRepairs(Consumer<TerminalObservation> terminal){
        if(!photoPins())return;
        var jobs=jdbc.sql("""
            select j.id,j.root_id from pinpop.shared_place_enrichment_jobs j
            join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
            join pinpop.shared_place_enrichment_snapshots s on s.id=j.reused_snapshot_id
            where j.job_kind='PHOTO_REPAIR' and j.terminal_at is null and (
              r.current_snapshot_id is distinct from s.id or r.incarnation_id<>j.incarnation_id
              or r.service_data_epoch<>(select epoch from pinpop.place_runtime_state where singleton)
              or exists(select 1 from pinpop.shared_place_enrichment_source_uses u where u.id=any(s.source_use_ids)
                and (u.revoked_at is not null or u.display_until<=clock_timestamp() or u.retention_until<=clock_timestamp())))
            order by j.id for update of j
            """).query((r,n)->Map.entry(r.getObject(1,UUID.class),r.getObject(2,UUID.class))).list();
        for(var entry:jobs){
            jdbc.sql("update pinpop.shared_place_image_runs set state='FAILED',terminal_at=date_trunc('second',clock_timestamp()) where job_id=:job and state='PROCESSING'").param("job",entry.getKey()).update();
            jdbc.sql("update pinpop.shared_place_enrichment_attempts set state='UNKNOWN',finished_at=date_trunc('second',clock_timestamp()) where job_id=:job and state in ('RESERVED','DISPATCHED')").param("job",entry.getKey()).update();
            var observation=jdbc.sql("""
                update pinpop.shared_place_enrichment_jobs j set image_status='SKIPPED',terminal_reason='CAPABILITY_EXPIRED',
                  terminal_at=date_trunc('second',clock_timestamp()),fence=fence+1,processing_token=null,lease_until=null
                where id=:job returning text_status,image_status,terminal_reason,requested_at,terminal_at,photo_execution_policy,
                  cast(to_jsonb(j)->>'execution_started_at' as timestamptz) started_at,to_jsonb(j)->>'origin_traceparent' traceparent
                """).param("job",entry.getKey()).query((row,n)->{
                    var started=row.getObject("started_at",OffsetDateTime.class);
                    return new TerminalObservation(PhotoPolicy.from(row.getString("photo_execution_policy")),row.getString("text_status"),
                        row.getString("image_status"),row.getString("terminal_reason"),row.getObject("requested_at",OffsetDateTime.class).toInstant(),
                        started==null?null:started.toInstant(),row.getObject("terminal_at",OffsetDateTime.class).toInstant(),null,row.getString("traceparent"));
                }).single();
            jdbc.sql("update pinpop.shared_place_enrichment_roots set active_job_id=null,publication_revision=publication_revision+1,updated_at=clock_timestamp() where id=:root and active_job_id=:job").param("root",entry.getValue()).param("job",entry.getKey()).update();
            terminal.accept(observation);
        }
    }
    private void detachRetiredSnapshotPins(){
        if(!photoPins())return;
        jdbc.sql("""
            update pinpop.shared_place_enrichment_jobs j set reused_snapshot_id=null
            from pinpop.shared_place_enrichment_snapshots s
            where j.reused_snapshot_id=s.id and j.terminal_at is not null
              and not exists(select 1 from pinpop.shared_place_enrichment_roots r where r.current_snapshot_id=s.id)
              and not exists(select 1 from pinpop.shared_place_enrichment_jobs active where active.reused_snapshot_id=s.id and active.terminal_at is null)
            """).update();
    }
    public void suppress(List<SharedEnrichmentSourceProfile> profiles){suppress(profiles,observation->{});}
    public void suppress(List<SharedEnrichmentSourceProfile> profiles,Consumer<TerminalObservation> terminal){policyLock();
        // Lock order agrees with admission, epoch reset and Worker publication.
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((r,n)->true).single();
        fenceExpiredRepairs(terminal);
        // Local config can differ during rolling deployment. Only durable retention/epoch authority deletes content.
        jdbc.sql("""
            update pinpop.shared_place_enrichment_cleanup c set due_at=least(c.due_at,clock_timestamp())
            from pinpop.shared_place_image_assets a join pinpop.shared_place_enrichment_source_uses u on u.id=a.source_use_id
            join pinpop.shared_place_enrichment_jobs j on j.id=a.job_id
            join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
            where c.image_id=a.id and c.completed_at is null and
              (u.revoked_at is not null or u.display_until<=clock_timestamp() or u.retention_until<=clock_timestamp()
               or r.service_data_epoch<>(select epoch from pinpop.place_runtime_state where singleton=true))
            """).update();
        jdbc.sql("""
            update pinpop.shared_place_enrichment_roots r set current_snapshot_id=null,publication_revision=publication_revision+1,updated_at=clock_timestamp()
            where r.current_snapshot_id is not null and exists(select 1 from pinpop.shared_place_enrichment_snapshots s
              cross join lateral unnest(s.source_use_ids) as used(source_use_id) join pinpop.shared_place_enrichment_source_uses u on u.id=used.source_use_id
              where s.id=r.current_snapshot_id and (u.revoked_at is not null or u.display_until<=clock_timestamp() or u.retention_until<=clock_timestamp()
              or r.service_data_epoch<>(select epoch from pinpop.place_runtime_state where singleton=true)))
            """).update();
        boolean progressive = ProgressiveEnrichmentCatalog.available(jdbc);
        if (progressive) {
            retireProgressiveText();
            jdbc.sql("""
                delete from pinpop.shared_place_photo_publications p
                using pinpop.shared_place_enrichment_jobs j
                where p.baseline and p.publication_job_id=j.id and j.terminal_at is not null
                """).update();
        }
        detachRetiredSnapshotPins();
        jdbc.sql("""
            delete from pinpop.shared_place_enrichment_snapshots s where (not exists(select 1 from pinpop.shared_place_enrichment_roots r where r.current_snapshot_id=s.id)
              and exists(select 1 from unnest(s.source_use_ids) as used(source_use_id) join pinpop.shared_place_enrichment_source_uses u on u.id=used.source_use_id
                where u.revoked_at is not null or u.display_until<=clock_timestamp() or u.retention_until<=clock_timestamp())
              or (not exists(select 1 from pinpop.shared_place_enrichment_roots r where r.current_snapshot_id=s.id) and exists(select 1 from pinpop.shared_place_enrichment_jobs j where j.id=s.job_id and j.terminal_at<clock_timestamp()-interval '7 days'))
              or exists(select 1 from pinpop.shared_place_enrichment_roots r where r.id=s.root_id and r.service_data_epoch<>(select epoch from pinpop.place_runtime_state where singleton)))
              and not exists(select 1 from pinpop.shared_place_enrichment_jobs j where to_jsonb(j)->>'reused_snapshot_id'=s.id::text)
            """+(progressive?" and not exists(select 1 from pinpop.shared_place_text_memberships m where m.legacy_snapshot_id=s.id)":"")).update();
        // Local query-input retention is independent of graph/image source retention.
        jdbc.sql("""
            update pinpop.shared_place_enrichment_roots set canonical_name=null,canonical_address=null,address_kind=null,input_rights=null
            where input_rights is not null and cast(input_rights->'query'->>'retentionUntil' as timestamptz)<=clock_timestamp()
            """).update();
        jdbc.sql("""
            update pinpop.shared_place_enrichment_roots r set current_image_run_id=null,publication_revision=publication_revision+1,updated_at=clock_timestamp()
            where current_image_run_id is not null and not exists(select 1 from pinpop.shared_place_image_assets a where a.run_id=r.current_image_run_id and a.state<>'PURGED')
            """).update();
        // Owner removal never deletes the service-owned public cache.
        // HTTP replay expires at 24h. An active charged job still owns its original quota attribution.
        jdbc.sql("""
            with removed as (delete from pinpop.private_shared_enrichment_receipts p
            where p.expires_at<=clock_timestamp() and p.charged_leader and p.request_kind in ('SAVE','REFRESH')
              and exists(select 1 from pinpop.shared_place_enrichment_jobs j where j.id=p.job_id and j.terminal_at is null) returning p.*)
            insert into pinpop.private_shared_enrichment_receipts(owner_id,data_epoch,request_id,card_id,contract_revision,request_kind,body_digest,job_id,charged_leader,receipt,created_at,expires_at)
            select owner_id,data_epoch,gen_random_uuid(),null,contract_revision,
              case when request_kind='REFRESH' then 'QUOTA_REFRESH' else 'QUOTA' end,
              repeat('0',64),job_id,charged_leader,'{}'::jsonb,created_at,expires_at from removed
            """).update();
        jdbc.sql("""
            delete from pinpop.private_shared_enrichment_receipts p where
              (p.expires_at<=clock_timestamp() and not (p.charged_leader and exists(
                select 1 from pinpop.shared_place_enrichment_jobs j where j.id=p.job_id and j.terminal_at is null)))
              or p.data_epoch<>(select epoch from pinpop.place_runtime_state where singleton=true)
            """).update();
    }
    private void retireProgressiveText() {
        retainAuthorizedNaverKeywords();
        jdbc.sql("""
            with removed as (
                delete from pinpop.shared_place_text_memberships m
                where exists(select 1 from pinpop.shared_place_enrichment_roots r
                    where r.id=m.root_id and (r.suppressed_at is not null
                        or r.service_data_epoch<>(select epoch from pinpop.place_runtime_state where singleton)))
                   or exists(select 1 from pinpop.shared_place_text_publications p
                        where p.job_id=m.job_id and p.stage=m.stage
                          and exists(select 1 from pinpop.shared_place_enrichment_source_uses u
                            where u.id in (p.naver_use,p.web_use)
                              and (u.revoked_at is not null or u.retention_until<=clock_timestamp())))
                   or exists(select 1 from pinpop.shared_place_enrichment_snapshots s
                        where s.id=m.legacy_snapshot_id
                          and exists(select 1 from pinpop.shared_place_enrichment_source_uses u
                            where u.id=any(s.source_use_ids)
                              and (u.revoked_at is not null or u.retention_until<=clock_timestamp())))
                returning root_id
            )
            update pinpop.shared_place_enrichment_roots r
            set publication_revision=publication_revision+1,updated_at=clock_timestamp()
            where r.id in (select root_id from removed)
            """).update();
        // Retain stage keys while a worker can still publish and retain components across current generations.
        jdbc.sql("""
            delete from pinpop.shared_place_text_publications p
            where not exists(select 1 from pinpop.shared_place_text_memberships m where m.job_id=p.job_id and m.stage=p.stage)
              and not (p.stage=0 and jsonb_array_length(p.graph->'keywords')>0 and exists(
                select 1 from pinpop.shared_place_text_memberships m
                join pinpop.shared_place_text_publications later on later.job_id=m.job_id and later.stage=m.stage
                where m.component='KEYWORDS' and m.job_id=p.job_id and m.stage=1
                  and (p.graph->'keywords') <@ (later.graph->'keywords')))
              and exists(select 1 from pinpop.shared_place_enrichment_jobs j where j.id=p.job_id and j.terminal_at is not null)
            """).update();
    }

    private void retainAuthorizedNaverKeywords() {
        record Earlier(UUID root, UUID incarnation, UUID job) {}
        var earlier = jdbc.sql("""
            select r.id,r.incarnation_id,m.job_id
            from pinpop.shared_place_text_memberships m
            join pinpop.shared_place_enrichment_roots r on r.id=m.root_id and r.incarnation_id=m.incarnation_id
            join pinpop.shared_place_text_publications later on later.job_id=m.job_id and later.stage=m.stage
            join pinpop.shared_place_text_publications original on original.job_id=m.job_id and original.stage=0
            join pinpop.shared_place_enrichment_source_uses naver on naver.id=original.naver_use
            join pinpop.shared_place_enrichment_source_uses web on web.id=later.web_use
            where m.component='KEYWORDS' and m.stage=1 and r.suppressed_at is null
              and r.service_data_epoch=(select epoch from pinpop.place_runtime_state where singleton)
              and (web.revoked_at is not null or web.retention_until<=clock_timestamp())
              and naver.revoked_at is null and (naver.display_until is null or naver.display_until>clock_timestamp())
              and (naver.retention_until is null or naver.retention_until>clock_timestamp())
              and jsonb_array_length(original.graph->'keywords')>0
              and (original.graph->'keywords') <@ (later.graph->'keywords')
            order by r.id for update of r
            """).query((row,n)->new Earlier(row.getObject(1,UUID.class),row.getObject(2,UUID.class),
                row.getObject(3,UUID.class))).list();
        for(var previous:earlier) {
            int removed=jdbc.sql("""
                delete from pinpop.shared_place_text_memberships where root_id=:root
                    and component='KEYWORDS' and job_id=:job and stage=1
                """).param("root",previous.root()).param("job",previous.job()).update();
            if(removed==0) continue;
            jdbc.sql("""
                insert into pinpop.shared_place_text_memberships(root_id,incarnation_id,component,job_id,stage)
                values(:root,:incarnation,'KEYWORDS',:job,0)
                """).param("root",previous.root()).param("incarnation",previous.incarnation()).param("job",previous.job()).update();
            jdbc.sql("""
                update pinpop.shared_place_enrichment_roots set publication_revision=publication_revision+1,updated_at=clock_timestamp()
                where id=:root
                """).param("root",previous.root()).update();
        }
    }

    public void purgeMetadata(){policyLock();
        boolean progressive = ProgressiveEnrichmentCatalog.available(jdbc);
        boolean intentPins=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM pg_class WHERE relnamespace='pinpop'::regnamespace
                AND relname IN ('private_enrichment_intents','private_enrichment_job_pins',
                    'private_enrichment_retry_receipts','private_enrichment_owner_turns'))
                OR EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='50')
            """).query(Boolean.class).single();
        if(intentPins&&!Boolean.TRUE.equals(jdbc.sql(INTENT_PIN_READINESS).query(Boolean.class).single()))
            throw new IllegalStateException("intent pin catalog unavailable");
        boolean operatorPins=jdbc.sql("""
                select to_regclass('pinpop.operator_enrichment_requests') is not null
                  or to_regclass('pinpop.operator_enrichment_retry_receipts') is not null
                  or exists(select 1 from public.flyway_schema_history where version='51')
                """).query(Boolean.class).single();
        if(operatorPins){
            if(!DeferredEnrichmentCatalog.matches(jdbc))throw new IllegalStateException("operator pin catalog unavailable");
            retireOperatorMetadata();
        }
        String retained="{"+String.join(",",recommendationSources.get().stream().map(UUID::toString).toList())+"}";
        var retired=jdbc.sql("""
            select j.id from pinpop.shared_place_enrichment_jobs j where j.terminal_at<clock_timestamp()-interval '7 days'
              and not exists(select 1 from pinpop.private_shared_enrichment_receipts p where p.job_id=j.id)
              and not exists(select 1 from pinpop.shared_place_enrichment_roots r where r.active_job_id=j.id)
              and not exists(select 1 from pinpop.shared_place_enrichment_snapshots s where s.job_id=j.id)
              and not exists(select 1 from pinpop.shared_place_image_assets a where a.job_id=j.id and a.state<>'PURGED')
              and not exists(select 1 from pinpop.shared_place_image_runs i join pinpop.shared_place_enrichment_roots r on r.current_image_run_id=i.id where i.job_id=j.id)
            and not exists(select 1 from pinpop.shared_place_enrichment_source_uses u where u.job_id=j.id and u.id=any(cast(:retained as uuid[])))
            """+(progressive ? """
                and not exists(select 1 from pinpop.shared_place_text_publications t where t.job_id=j.id)
                and not exists(select 1 from pinpop.shared_place_photo_publications p where p.publication_job_id=j.id or p.image_job_id=j.id)
                """ : "")+(intentPins?" and not exists(select 1 from pinpop.private_enrichment_intents intent where intent.job_id=j.id) and not exists(select 1 from pinpop.private_enrichment_job_pins pin where pin.job_id=j.id) ":"")
            +(operatorPins?" and not exists(select 1 from pinpop.operator_enrichment_requests op where op.job_id=j.id) ":"")
            +" order by j.terminal_at limit 100 for update of j skip locked").param("retained",retained).query(UUID.class).list();
        for(UUID job:retired){
            jdbc.sql("delete from pinpop.shared_place_enrichment_cleanup where image_id in (select id from pinpop.shared_place_image_assets where job_id=:job)").param("job",job).update();
            jdbc.sql("delete from pinpop.shared_place_image_memberships where run_id in (select id from pinpop.shared_place_image_runs where job_id=:job)").param("job",job).update();
            for(String table:List.of("shared_place_image_assets","shared_place_image_runs","shared_place_enrichment_source_uses","shared_place_enrichment_attempts","shared_place_enrichment_outbox"))
                jdbc.sql("delete from pinpop."+table+" where job_id=:job").param("job",job).update();
            jdbc.sql("delete from pinpop.shared_place_enrichment_jobs where id=:job").param("job",job).update();
        }
        var roots=jdbc.sql("""
            select r.id from pinpop.shared_place_enrichment_roots r where r.active_job_id is null
              and ((r.current_snapshot_id is null and r.current_image_run_id is null and r.updated_at<clock_timestamp()-interval '7 days')
                or r.service_data_epoch<>(select epoch from pinpop.place_runtime_state where singleton))
              and not exists(select 1 from pinpop.shared_place_enrichment_jobs j where j.root_id=r.id and j.terminal_at is null)
              and not exists(select 1 from pinpop.shared_place_image_assets a join pinpop.shared_place_enrichment_jobs j on j.id=a.job_id where j.root_id=r.id and a.state<>'PURGED')
            and not exists(select 1 from pinpop.shared_place_enrichment_source_uses u join pinpop.shared_place_enrichment_jobs j on j.id=u.job_id where j.root_id=r.id and u.id=any(cast(:retained as uuid[])))
            """+(progressive ? """
                and not exists(select 1 from pinpop.shared_place_text_memberships t where t.root_id=r.id)
                and not exists(select 1 from pinpop.shared_place_photo_publications p where p.root_id=r.id)
                """ : "")+(intentPins?" and not exists(select 1 from pinpop.shared_place_enrichment_jobs j join pinpop.private_enrichment_intents intent on intent.job_id=j.id where j.root_id=r.id) and not exists(select 1 from pinpop.shared_place_enrichment_jobs j join pinpop.private_enrichment_job_pins pin on pin.job_id=j.id where j.root_id=r.id) ":"")
            +(operatorPins?" and not exists(select 1 from pinpop.shared_place_enrichment_jobs j join pinpop.operator_enrichment_requests op on op.job_id=j.id where j.root_id=r.id) ":"")
            +" limit 100 for update skip locked").param("retained",retained).query(UUID.class).list();
        for(UUID root:roots){
            if(photoPins())jdbc.sql("update pinpop.shared_place_enrichment_jobs set reused_snapshot_id=null where root_id=:root and terminal_at is not null").param("root",root).update();
            jdbc.sql("update pinpop.shared_place_enrichment_roots set current_snapshot_id=null,current_image_run_id=null where id=:root").param("root",root).update();
            if (progressive) jdbc.sql("delete from pinpop.shared_place_text_publications where root_id=:root")
                .param("root",root).update();
            String jobs="(select id from pinpop.shared_place_enrichment_jobs where root_id=:root)";
            jdbc.sql("delete from pinpop.private_shared_enrichment_receipts where job_id in "+jobs).param("root",root).update();
            jdbc.sql("delete from pinpop.shared_place_enrichment_cleanup where image_id in (select id from pinpop.shared_place_image_assets where job_id in "+jobs+")").param("root",root).update();
            jdbc.sql("delete from pinpop.shared_place_image_memberships where run_id in (select id from pinpop.shared_place_image_runs where root_id=:root)").param("root",root).update();
            for(String table:List.of("shared_place_image_assets","shared_place_enrichment_snapshots","shared_place_image_runs","shared_place_enrichment_source_uses","shared_place_enrichment_attempts","shared_place_enrichment_outbox"))
                jdbc.sql("delete from pinpop."+table+" where job_id in "+jobs).param("root",root).update();
            jdbc.sql("delete from pinpop.shared_place_enrichment_jobs where root_id=:root").param("root",root).update();
            jdbc.sql("delete from pinpop.shared_place_enrichment_roots where id=:root").param("root",root).update();
        }
    }
    private void retireOperatorMetadata() {
        jdbc.sql("""
                delete from pinpop.operator_enrichment_retry_receipts r
                using (select actor_id,batch_id from pinpop.operator_enrichment_retry_receipts
                      where expires_at<=clock_timestamp() order by expires_at limit 100) expired
                where r.actor_id=expired.actor_id and r.batch_id=expired.batch_id and r.expires_at<=clock_timestamp()
                """).update();
        String noLiveReceipt="""
                 and not exists(select 1 from pinpop.operator_enrichment_retry_receipts b where b.expires_at>clock_timestamp()
                      and b.request_links @> jsonb_build_array(jsonb_build_object('id',r.id::text,'generation',r.generation)))
                """;
        jdbc.sql("""
                update pinpop.operator_enrichment_requests r set job_id=null,job_incarnation=null,job_generation=null
                where id in (select r.id from pinpop.operator_enrichment_requests r
                   where r.job_id is not null and r.state in ('SATISFIED','FAILED','BLOCKED','CANCELLED')
                     and not r.unresolved_provider_call and r.terminal_confirmed_at<=clock_timestamp()-interval '7 days'
                """+noLiveReceipt+" order by r.terminal_confirmed_at limit 100 for update skip locked)").update();
        jdbc.sql("""
                delete from pinpop.operator_enrichment_requests r where id in (select r.id from pinpop.operator_enrichment_requests r
                   where r.job_id is null and r.state in ('SATISFIED','FAILED','BLOCKED','CANCELLED')
                     and not r.unresolved_provider_call and r.terminal_confirmed_at is not null
                     and r.terminal_at<=clock_timestamp()-interval '30 days'
                """+noLiveReceipt+" order by r.terminal_at limit 100 for update skip locked)").update();
    }
    public List<Deletion> claim(){policyLock();
        boolean progressive = ProgressiveEnrichmentCatalog.available(jdbc);
        String protection = progressive ? """
            and (not exists(select 1 from pinpop.shared_place_photo_publications p where p.image_id=a.id)
              or exists(select 1 from pinpop.shared_place_enrichment_source_uses u
                join pinpop.shared_place_enrichment_roots r on r.id=j.root_id where u.id=a.source_use_id
                and (u.revoked_at is not null or u.display_until<=clock_timestamp() or u.retention_until<=clock_timestamp()
                    or r.service_data_epoch<>(select epoch from pinpop.place_runtime_state where singleton))))
            """ : "";
        var images=jdbc.sql("""
            select c.image_id from pinpop.shared_place_enrichment_cleanup c
            join pinpop.shared_place_image_assets a on a.id=c.image_id
            join pinpop.shared_place_enrichment_jobs j on j.id=a.job_id
            where c.completed_at is null and c.due_at<=clock_timestamp() and
              (c.lease_until is null or c.lease_until<=clock_timestamp())
              and j.terminal_at is not null and j.processing_deadline+interval '10 seconds'<=clock_timestamp()
            %s
            order by c.due_at limit 3 for update of c,a skip locked
            """.formatted(protection)).query(UUID.class).list();
        var result=new ArrayList<Deletion>();
        for(UUID image:images){
            // A due current asset has already reached retention/revocation. Hide before deleting any version.
            jdbc.sql("""
                update pinpop.shared_place_enrichment_roots r set publication_revision=publication_revision+1,updated_at=clock_timestamp()
                from pinpop.shared_place_image_assets a where a.id=:image and r.current_image_run_id=a.run_id
                """).param("image",image).update();
            if (progressive) jdbc.sql("""
                with removed as (delete from pinpop.shared_place_photo_publications
                    where image_id=:image returning root_id,baseline)
                update pinpop.shared_place_enrichment_roots r
                set publication_revision=publication_revision+1,updated_at=clock_timestamp()
                where r.id in (select root_id from removed where not baseline)
                """).param("image",image).update();
            UUID lease=UUID.randomUUID();
            jdbc.sql("update pinpop.shared_place_image_assets set state='PURGING' where id=:image").param("image",image).update();
            jdbc.sql("update pinpop.shared_place_enrichment_cleanup set lease_token=:lease,lease_until=clock_timestamp()+interval '30 seconds' where image_id=:image")
                .param("lease",lease).param("image",image).update();result.add(new Deletion(image,lease));
        }
        return result;
    }
    public void complete(Deletion deletion,boolean absent){policyLock();
        if(absent){
            int updated=jdbc.sql("update pinpop.shared_place_enrichment_cleanup set completed_at=clock_timestamp(),lease_token=null,lease_until=null where image_id=:image and lease_token=:lease and lease_until>clock_timestamp()")
                .param("image",deletion.image()).param("lease",deletion.lease()).update();
            if(updated==1)jdbc.sql("update pinpop.shared_place_image_assets set state='PURGED' where id=:image and state='PURGING'").param("image",deletion.image()).update();
        }else jdbc.sql("update pinpop.shared_place_enrichment_cleanup set lease_token=null,lease_until=null where image_id=:image and lease_token=:lease")
            .param("image",deletion.image()).param("lease",deletion.lease()).update();
    }
}
