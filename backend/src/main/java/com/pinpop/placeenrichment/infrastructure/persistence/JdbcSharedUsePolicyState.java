package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.*;
import java.time.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
/** CAS-pinned apply. Restrictive pending content fences commit before settlement/activation. */
public final class JdbcSharedUsePolicyState implements SharedUsePolicyState {
    private static final Object WORKER_SNAPSHOT = new Object();
    private static final class ReadScope {
        final javax.sql.DataSource source; final Object connection; Snapshot value;
        ReadScope(javax.sql.DataSource source) {this.source=source;this.connection=org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);}
        boolean current(){return connection!=null&&connection==org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);}
    }
    public interface SnapshotScope extends AutoCloseable { @Override void close(); }
    /** Bound to the actual connection: a suspended transaction never lends its policy snapshot. */
    public static SnapshotScope workerSnapshotScope(javax.sql.DataSource source) {
        return snapshotScope(source);
    }
    private static SnapshotScope snapshotScope(javax.sql.DataSource source) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("policy snapshot requires transaction");
        var previous=(ReadScope)org.springframework.transaction.support.TransactionSynchronizationManager.getResource(WORKER_SNAPSHOT);
        if(previous!=null&&previous.current())return ()->{};
        if(previous!=null)org.springframework.transaction.support.TransactionSynchronizationManager.unbindResource(WORKER_SNAPSHOT);
        org.springframework.transaction.support.TransactionSynchronizationManager.bindResource(WORKER_SNAPSHOT,new ReadScope(source));
        return ()->{
            org.springframework.transaction.support.TransactionSynchronizationManager.unbindResource(WORKER_SNAPSHOT);
            if(previous!=null)org.springframework.transaction.support.TransactionSynchronizationManager.bindResource(WORKER_SNAPSHOT,previous);
        };
    }
    private final JdbcClient jdbc;private final org.springframework.transaction.PlatformTransactionManager manager;private final SharedEnrichmentJsonCodec json=new SharedEnrichmentJsonCodec();
    public JdbcSharedUsePolicyState(JdbcClient jdbc){this(jdbc,null);}
    public JdbcSharedUsePolicyState(JdbcClient jdbc,org.springframework.transaction.PlatformTransactionManager manager){this.jdbc=jdbc;this.manager=manager;}
    @Override
    public InputReadScope recommendationReadScope() {
        if (!(manager instanceof JdbcTransactionManager jdbcManager)
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("recommendation policy snapshot requires a read-only transaction");
        }
        var dataSource = jdbcManager.getDataSource();
        var connection = TransactionSynchronizationManager.getResource(dataSource);
        if (connection == null || connection != TransactionSynchronizationManager.getResource(JdbcSharedEnrichmentStore.POLICY_READ_GUARD)) {
            throw new IllegalStateException("recommendation policy snapshot requires a guarded connection");
        }
        var scope = snapshotScope(dataSource);
        return scope::close;
    }
    private record StoredInput(String digest,Instant usedAt,Instant useUntil,Instant retentionUntil) {
        boolean allows(com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.QueryRights pin,Instant now){
            return pin!=null&&java.util.Objects.equals(digest,pin.policyDigest())&&java.util.Objects.equals(usedAt,pin.usedAt())
                &&(useUntil==null||now.isBefore(useUntil))&&(retentionUntil==null||now.isBefore(retentionUntil));
        }
    }
    private record InputBatch(javax.sql.DataSource source,Object connection,java.util.UUID epoch,java.util.Set<java.util.UUID> ids,
            java.util.Map<java.util.UUID,StoredInput> pins,Snapshot policy) {
        boolean current(){return connection!=null&&connection==org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);}
    }
    private final ThreadLocal<InputBatch> inputBatch=new ThreadLocal<>();
    @Override public InputReadScope inputReadScope(java.util.UUID epoch,java.util.List<java.util.UUID> ids){
        if(ids.isEmpty())return ()->{};
        if(ids.size()>200)throw new IllegalArgumentException("input batch limit");
        if(!(manager instanceof org.springframework.jdbc.support.JdbcTransactionManager jdbcManager))return ()->{};
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                ||!org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new IllegalStateException("input batch requires read-only transaction");
        var source=jdbcManager.getDataSource();var connection=org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);
        // Preserve the existing fresh-policy read before caching it for this bounded projection.
        Snapshot policy=current();
        var pins=new java.util.HashMap<java.util.UUID,StoredInput>();
        jdbc.sql("""
            select public_place_id,input_rights->'query'->>'policyDigest' digest,
              cast(input_rights->'query'->>'usedAt' as timestamptz) used_at,
              cast(input_rights->'query'->>'useUntil' as timestamptz) use_until,
              cast(input_rights->'query'->>'retentionUntil' as timestamptz) retention_until
            from pinpop.shared_place_enrichment_roots
            where service_data_epoch=:epoch and public_place_id in (:ids) and algorithm_version='shared-place-enrichment.v1'
            """).param("epoch",epoch).param("ids",ids).query((row,n)->{
                pins.put(row.getObject("public_place_id",java.util.UUID.class),new StoredInput(row.getString("digest"),
                    instant(row.getObject("used_at",OffsetDateTime.class)),instant(row.getObject("use_until",OffsetDateTime.class)),instant(row.getObject("retention_until",OffsetDateTime.class))));return true;
            }).list();
        var previous=inputBatch.get();inputBatch.set(new InputBatch(source,connection,epoch,java.util.Set.copyOf(ids),pins,policy));
        return ()->{if(previous==null)inputBatch.remove();else inputBatch.set(previous);};
    }
    private static Instant instant(OffsetDateTime value){return value==null?null:value.toInstant();}
    public Snapshot current(){var batch=inputBatch.get();if(batch!=null&&batch.current())return batch.policy();if(manager==null||org.springframework.transaction.support.TransactionSynchronizationManager.hasResource(JdbcSharedEnrichmentStore.POLICY_READ_GUARD)||!java.util.Objects.equals(org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ))return read();var tx=new org.springframework.transaction.support.TransactionTemplate(manager);tx.setReadOnly(true);tx.setTimeout(2);tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);return tx.execute(s->read());}
    public Snapshot read(){
        try{return readSnapshot();}
        catch(IllegalArgumentException failure){throw new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,failure);}
    }
    private Snapshot readSnapshot(){
        var scope=(ReadScope)org.springframework.transaction.support.TransactionSynchronizationManager.getResource(WORKER_SNAPSHOT);
        if(scope!=null&&!scope.current())scope=null;
        if(scope!=null&&scope.value!=null)return scope.value;
        var value=jdbc.sql("select active_revision,active_policy::text,pending_policy::text,input_revoked_before from pinpop.shared_place_enrichment_policy_state where singleton")
        .query((r,n)->new Snapshot(r.getLong(1),r.getString(2)==null?null:json.readPolicy(r.getString(2)),r.getString(3)==null?null:json.readPolicy(r.getString(3)),r.getObject(4,OffsetDateTime.class)==null?null:r.getObject(4,OffsetDateTime.class).toInstant())).single();
        if(scope!=null)scope.value=value;
        return value;
    }
    private void lock(){if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("policy apply requires transaction");jdbc.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.shared-policy.v1',0))").query((r,n)->true).single();}
    public boolean allowsInput(java.util.UUID epoch,java.util.UUID id,com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.QueryRights pin,Instant now){
        var batch=inputBatch.get();
        if(batch!=null&&batch.current()&&batch.epoch().equals(epoch)&&batch.ids().contains(id)){
            var stored=batch.pins().get(id);return stored==null||stored.allows(pin,now);
        }
        return jdbc.sql("select coalesce((select input_rights is not null and input_rights->'query'->>'policyDigest'=:digest and cast(input_rights->'query'->>'usedAt' as timestamptz)=:used and (input_rights->'query'->>'useUntil' is null or cast(input_rights->'query'->>'useUntil' as timestamptz)>:now) and (input_rights->'query'->>'retentionUntil' is null or cast(input_rights->'query'->>'retentionUntil' as timestamptz)>:now) from pinpop.shared_place_enrichment_roots where service_data_epoch=:epoch and public_place_id=:id and algorithm_version='shared-place-enrichment.v1'),true)")
            .param("epoch",epoch).param("id",id).param("digest",pin.policyDigest()).param("used",at(pin.usedAt())).param("now",at(now)).query(Boolean.class).single();
    }
    public void prepare(long expected,SharedUsePolicy target){
        lock();var state=read();String digest=target.digest();
        if(state.revision()!=expected)throw new IllegalStateException("shared policy revision conflict");
        if(state.pending()!=null){if(!state.pending().digest().equals(digest))throw new IllegalStateException("shared policy target conflict");return;}
        if(state.active()!=null&&state.active().digest().equals(digest))return;
        jdbc.sql("update pinpop.shared_place_enrichment_policy_state set pending_policy=cast(:target as jsonb),pending_digest=:digest where singleton and active_revision=:expected and pending_policy is null")
            .param("target",json.writePolicy(target)).param("digest",digest).param("expected",expected).update();
        for(var source:target.sources())for(boolean image:new boolean[]{false,true}){
            var grant=image?source.images():source.information();String purpose=image?"IMAGE":"GRAPH";
            if(grant.use()!=Use.ENABLED){
                jdbc.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=coalesce(revoked_at,date_trunc('second',clock_timestamp())) where source=:source and purpose=:purpose")
                    .param("source",source.source().name()).param("purpose",purpose).update();
            }else{
                // SQL LEAST ignores null: NONE adds no bound and never extends an original pin.
                jdbc.sql("update pinpop.shared_place_enrichment_source_uses set display_until=least(display_until,cast(:use_end as timestamptz),case :mode when 'UNTIL' then cast(:retain_end as timestamptz) when 'MAX_AGE' then used_at+cast(:seconds as double precision)*interval '1 second' else null end),retention_until=least(retention_until,case :mode when 'UNTIL' then cast(:retain_end as timestamptz) when 'MAX_AGE' then used_at+cast(:seconds as double precision)*interval '1 second' else null end) where source=:source and purpose=:purpose")
                    .param("source",source.source().name()).param("purpose",purpose).param("use_end",at(grant.useUntil())).param("mode",grant.retentionLimit().mode().name()).param("retain_end",at(grant.retentionLimit().at())).param("seconds",grant.retentionLimit().seconds()==null?0:grant.retentionLimit().seconds()).update();
            }
        }
        var input=target.localQueryInput();
        if(input.use()!=Use.ENABLED)jdbc.sql("update pinpop.shared_place_enrichment_policy_state set input_revoked_before=date_trunc('second',clock_timestamp()) where singleton").update();
        if(input.use()==Use.ENABLED){
            jdbc.sql("""
                update pinpop.shared_place_enrichment_roots set input_rights=jsonb_set(input_rights,'{query}',(input_rights->'query')||jsonb_build_object(
                  'useUntil',to_char(least(cast(input_rights->'query'->>'useUntil' as timestamptz),cast(:end as timestamptz)) at time zone 'UTC','YYYY-MM-DD"T"HH24:MI:SS"Z"'),
                  'retentionUntil',to_char(least(cast(input_rights->'query'->>'retentionUntil' as timestamptz),case :mode when 'UNTIL' then cast(:retain as timestamptz) when 'MAX_AGE' then cast(input_rights->'query'->>'usedAt' as timestamptz)+cast(:seconds as double precision)*interval '1 second' else null end) at time zone 'UTC','YYYY-MM-DD"T"HH24:MI:SS"Z"')))
                where input_rights is not null
                """).param("end",at(input.useUntil())).param("mode",input.retentionLimit().mode().name()).param("retain",at(input.retentionLimit().at())).param("seconds",input.retentionLimit().seconds()==null?0:input.retentionLimit().seconds()).update();
        }
        // Dependent projections consume the authoritative source-use deadlines, never stale copies.
        jdbc.sql("update pinpop.shared_place_image_assets a set display_until=least(a.display_until,u.display_until),retention_until=least(a.retention_until,u.retention_until) from pinpop.shared_place_enrichment_source_uses u where u.id=a.source_use_id").update();
    }
    public void activate(long expected,String digest){lock();var s=read();if(s.revision()!=expected)throw new IllegalStateException("shared policy revision conflict");
        if(s.pending()==null){if(s.active()!=null&&s.active().digest().equals(digest))return;throw new IllegalStateException("shared policy target missing");}
        if(!s.pending().digest().equals(digest)||jdbc.sql("select exists(select 1 from pinpop.shared_place_enrichment_jobs where terminal_at is null)").query(Boolean.class).single())throw new IllegalStateException("shared policy settlement incomplete");
        jdbc.sql("update pinpop.shared_place_enrichment_policy_state set active_policy=pending_policy,active_digest=pending_digest,active_revision=active_revision+1,pending_policy=null,pending_digest=null where singleton and active_revision=:expected and pending_digest=:digest").param("expected",expected).param("digest",digest).update();
    }
    private static OffsetDateTime at(Instant i){return i==null?null:i.atOffset(ZoneOffset.UTC);}
}
