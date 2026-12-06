package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentJobOutcomeStore;

import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.*;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Public cache storage and private receipts. External work never runs under these locks. */
public final class JdbcSharedEnrichmentStore implements com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentJobOutcomeStore,SharedEnrichmentStore,com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentWorkerStore,com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentReadStore,com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentOutboxStore,com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final JdbcClient jdbc;
    private final com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext traces;
    private javax.sql.DataSource readSource;
    private java.util.function.BooleanSupplier progressiveAdmission = () -> false;

    public JdbcSharedEnrichmentStore withProgressiveAdmission(java.util.function.BooleanSupplier enabled) {
        progressiveAdmission = Objects.requireNonNull(enabled);
        return this;
    }

    @Override
    public boolean progressive(Job job) {
        return job.scopedPhotoRecovery() && ProgressiveEnrichmentCatalog.available(jdbc)
            && jdbc.sql("select exists(select 1 from pinpop.shared_place_publication_jobs where job_id=:job)")
                .param("job", job.id()).query(Boolean.class).single();
    }

    private String visiblePhotos() {
        return ProgressiveEnrichmentCatalog.available(jdbc)
            ? ProgressiveEnrichmentCatalog.VISIBLE_PHOTOS : ProgressiveEnrichmentCatalog.LEGACY_PHOTOS;
    }
    private final java.util.concurrent.Semaphore readLeases=new java.util.concurrent.Semaphore(2);
    public JdbcSharedEnrichmentStore withReadDataSource(javax.sql.DataSource value){readSource=Objects.requireNonNull(value);return this;}
    static final Object POLICY_READ_GUARD=new Object();
    /** Bind the guarded connection before starting repeatable read; the outer transaction reuses it. */
    public com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.ReadLease beginRead(){
        if(readSource==null||TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.hasResource(readSource)||TransactionSynchronizationManager.hasResource(POLICY_READ_GUARD))throw new IllegalStateException("shared read lease unavailable");
        if(!readLeases.tryAcquire())throw new IllegalStateException("shared read saturated");java.sql.Connection connection=null;boolean locked=false;
        try{
            connection=readSource.getConnection();if(!connection.getAutoCommit())throw new IllegalStateException("shared read requires idle connection");
            try(var statement=connection.createStatement()){statement.setQueryTimeout(2);try(var result=statement.executeQuery("select pg_try_advisory_lock_shared(hashtextextended('pinpop.shared-policy.v1',0))")){if(!result.next()||!result.getBoolean(1))throw new IllegalStateException("shared policy apply in progress");locked=true;}}
            var holder=new org.springframework.jdbc.datasource.ConnectionHolder(connection);TransactionSynchronizationManager.bindResource(readSource,holder);TransactionSynchronizationManager.bindResource(POLICY_READ_GUARD,holder);
            var held=connection;var closed=new java.util.concurrent.atomic.AtomicBoolean();
            return ()->{if(!closed.compareAndSet(false,true))return;try{if(TransactionSynchronizationManager.getResource(POLICY_READ_GUARD)!=holder||TransactionSynchronizationManager.getResource(readSource)!=holder)throw new IllegalStateException("shared lease binding changed");TransactionSynchronizationManager.unbindResource(POLICY_READ_GUARD);TransactionSynchronizationManager.unbindResource(readSource);try(var statement=held.createStatement()){statement.setQueryTimeout(2);statement.execute("select pg_advisory_unlock_shared(hashtextextended('pinpop.shared-policy.v1',0))");}}catch(Exception error){try{held.abort(Runnable::run);}catch(java.sql.SQLException ignored){}}finally{try{held.close();}catch(java.sql.SQLException ignored){}readLeases.release();}};
        }catch(Exception unavailable){if(connection!=null){try{connection.abort(Runnable::run);}catch(java.sql.SQLException ignored){}try{connection.close();}catch(java.sql.SQLException ignored){}}readLeases.release();throw new IllegalStateException("shared read lease unavailable");}
    }
    private final SharedEnrichmentJsonCodec json=new SharedEnrichmentJsonCodec();
    private final NeutralEnrichmentJsonCodec legacy=new NeutralEnrichmentJsonCodec();
    public JdbcSharedEnrichmentStore(JdbcClient jdbc){this(jdbc, com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.none());}
    public JdbcSharedEnrichmentStore(JdbcClient jdbc, com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext traces){this.jdbc=Objects.requireNonNull(jdbc);this.traces=Objects.requireNonNull(traces);}
    public Instant now(){return jdbc.sql("select date_trunc('second',clock_timestamp())").query(OffsetDateTime.class).single().toInstant();}
    private static final String READINESS=loadReadiness();
    private static String loadReadiness(){try(var stream=JdbcSharedEnrichmentStore.class.getResourceAsStream("/place-enrichment/shared-v1/readiness.sql")){
        if(stream==null)throw new IllegalStateException("shared readiness resource missing");return new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
    }catch(java.io.IOException failure){throw new IllegalStateException("shared readiness unavailable");}}
    public boolean ready() {
        return receiptStorageReady() && progressiveReady();
    }

    private boolean receiptStorageReady() {
        return Boolean.TRUE.equals(jdbc.sql(READINESS).query(Boolean.class).single());
    }

    private boolean progressiveReady() {
        try {
            return ProgressiveEnrichmentCatalog.available(jdbc) || !progressiveAdmission.getAsBoolean();
        } catch (IllegalStateException unavailable) {
            return false;
        }
    }
    public boolean jointReady(){return ready() && Boolean.TRUE.equals(jdbc.sql("SELECT ((SELECT count(*) FROM public.flyway_schema_history WHERE version='36')=1 AND EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='36' AND success AND script='V36__support_naver_joint_enrichment_v3.sql' AND checksum=-930848776))").query(Boolean.class).single());}
    public boolean minimalReady(){return jointReady() && Boolean.TRUE.equals(jdbc.sql("SELECT ((SELECT count(*) FROM public.flyway_schema_history WHERE version='37')=1 AND EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='37' AND success AND script='V37__support_naver_minimal_validation_v4.sql' AND checksum=-204432317))").query(Boolean.class).single());}
    public boolean reviewReady(){return minimalReady() && Boolean.TRUE.equals(jdbc.sql("SELECT ((SELECT count(*) FROM public.flyway_schema_history WHERE version='40')=1 AND EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='40' AND success AND script='V40__support_naver_review_keyword_summaries_and_practical_details.sql' AND checksum=745434452))").query(Boolean.class).single());}
    public boolean photoReady(){return reviewReady() && Boolean.TRUE.equals(jdbc.sql("SELECT ((SELECT count(*) FROM public.flyway_schema_history WHERE version='46')=1 AND EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='46' AND success AND script='V46__support_shared_photo_reliability.sql' AND checksum=680367424))").query(Boolean.class).single());}
    public boolean scopedPhotoReady(){
        return photoReady() && Boolean.TRUE.equals(jdbc.sql("""
            SELECT (SELECT count(*) FROM public.flyway_schema_history WHERE version='48')=1
              AND EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='48' AND success
                AND script='V48__support_shared_photo_scoped_retry.sql' AND checksum=495069553)
            """).query(Boolean.class).single());
    }
    public boolean unresolvedExecution(Root root){
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM pinpop.shared_place_enrichment_jobs j JOIN pinpop.shared_place_enrichment_attempts a ON a.job_id=j.id WHERE j.root_id=:root AND a.state IN ('RESERVED','DISPATCHED','UNKNOWN'))")
            .param("root",root.id()).query(Boolean.class).single();
    }
    public boolean deferredReady(){
        return scopedPhotoReady() && DeferredEnrichmentCatalog.matches(jdbc);
    }
    public boolean readyCapacity(){
        transaction();
        return jdbc.sql("SELECT count(*)<20 FROM pinpop.shared_place_enrichment_jobs WHERE terminal_at IS NULL").query(Boolean.class).single();
    }
    @Override public boolean operatorReadyCapacity() {
        transaction();
        return jdbc.sql("""
                select count(*)<4 from pinpop.shared_place_enrichment_jobs
                where terminal_at is null and admission_origin='OPERATOR'
                """).query(Boolean.class).single();
    }
    @Override public int operatorOutstandingExcept(UUID joiningJob) {
        transaction();
        return jdbc.sql("""
                select (select count(*) from pinpop.operator_enrichment_requests
                  where state in ('WAITING','ADMITTED','UNKNOWN') or unresolved_provider_call)
                + (select count(*) from pinpop.shared_place_enrichment_jobs j
                  where j.terminal_at is null and j.admission_origin='OPERATOR'
                    and j.id is distinct from cast(:joiningJob as uuid)
                    and not exists(select 1 from pinpop.operator_enrichment_requests r
                      where r.job_id=j.id and r.job_incarnation=j.incarnation_id and r.job_generation=j.generation
                        and (r.state in ('ADMITTED','UNKNOWN') or r.unresolved_provider_call)))
                """).param("joiningJob",joiningJob).query(Integer.class).single();
    }
    public boolean photoWorkerReady(){return jdbc.sql("select exists(select 1 from pinpop.shared_place_enrichment_cleanup c where image_id is null and worker_admission_ready and coalesce((to_jsonb(c)->>'photo_worker_ready')::boolean,false) and supervised_at>clock_timestamp()-interval '30 seconds')").query(Boolean.class).single();}
    public boolean maintenanceHealthy(){return jdbc.sql("select exists(select 1 from pinpop.shared_place_enrichment_cleanup where image_id is null and worker_admission_ready and supervised_at>clock_timestamp()-interval '30 seconds' and cleaned_at>clock_timestamp()-interval '30 seconds') and not exists(select 1 from pinpop.shared_place_enrichment_cleanup where image_id is not null and completed_at is null and due_at<=clock_timestamp())").query(Boolean.class).single();}
    private static void transaction(){if(!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly())throw new IllegalStateException("shared mutation requires transaction");}
    public void lockAdmission(UUID publicId){
        transaction();policyLock();
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.neutral-enrichment-admission.v1',0))").query((r,n)->true).single();
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((r,n)->true).single();
        if(publicId!=null)lockPlaceAfterAdmission(publicId);
    }
    @Override public void lockPlaceAfterAdmission(UUID publicId){
        transaction();
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key,0))")
                .param("key","pinpop.shared-place:"+Objects.requireNonNull(publicId)).query((r,n)->true).single();
    }
    public void removePrivateCardReceipts(UUID owner,UUID card){
        transaction();
        if(!jdbc.sql("select to_regclass('pinpop.private_shared_enrichment_receipts') is not null").query(Boolean.class).single())return;
        if(!receiptStorageReady())throw new IllegalStateException("shared receipt cleanup unavailable");
        lockAdmission(null);
        // Delete the request/card link. A fresh opaque quota entry preserves the charged owner's rolling limits.
        jdbc.sql("""
            with removed as (delete from pinpop.private_shared_enrichment_receipts where owner_id=:owner and card_id=:card returning *)
            insert into pinpop.private_shared_enrichment_receipts(owner_id,data_epoch,request_id,card_id,contract_revision,request_kind,body_digest,job_id,charged_leader,receipt,created_at,expires_at)
            select owner_id,data_epoch,gen_random_uuid(),null,contract_revision,case when request_kind='REFRESH' then 'QUOTA_REFRESH' else 'QUOTA' end,repeat('0',64),job_id,charged_leader,'{}'::jsonb,created_at,expires_at
            from removed where (charged_leader or request_kind='REFRESH') and (expires_at>clock_timestamp() or charged_leader and exists(select 1 from pinpop.shared_place_enrichment_jobs j where j.id=removed.job_id and j.terminal_at is null))
            """).param("owner",owner).param("card",card).update();
    }
    public Optional<SharedEnrichmentJobOutcomeStore.Link> receiptJob(SharedEnrichmentJobOutcomeStore.ReceiptLookup request) {
        return jdbc.sql("""
            select r.service_data_epoch,j.public_place_id,j.id,j.incarnation_id,j.generation
            from pinpop.private_shared_enrichment_receipts p
            join pinpop.shared_place_enrichment_jobs j on j.id=p.job_id
            join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
            where p.owner_id=:owner and p.data_epoch=:epoch and p.request_id=:request
              and p.card_id=:card and p.body_digest=:digest and p.expires_at>clock_timestamp()
            """).param("owner",request.owner()).param("epoch",request.epoch()).param("request",request.requestId())
            .param("card",request.cardId()).param("digest",request.bodyDigest()).query((r,n)->new
                SharedEnrichmentJobOutcomeStore.Link(
                    r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getLong(5))).optional();
    }
    public List<SharedEnrichmentJobOutcomeStore.Outcome> outcomes(
            List<SharedEnrichmentJobOutcomeStore.Link> links) {
        if(links.isEmpty()||links.size()>50)throw new IllegalArgumentException("invalid exact job query");
        var found=jdbc.sql("""
            select j.id,r.service_data_epoch,j.public_place_id,j.incarnation_id,j.generation,
              j.text_status,j.image_status,j.terminal_at,j.terminal_reason,r.retry_after,j.requested_at,
              (select ir.terminal_at from pinpop.shared_place_image_runs ir
                where ir.job_id=j.id and ir.root_id=j.root_id and ir.incarnation_id=j.incarnation_id and ir.state='READY') image_published_at,
              cast(to_jsonb(j)->>'execution_started_at' as timestamptz) execution_started_at,cast(to_jsonb(j)->>'execution_deadline' as timestamptz) execution_deadline,
              exists(select 1 from pinpop.shared_place_enrichment_attempts a where a.job_id=j.id
                and a.state in ('RESERVED','DISPATCHED','UNKNOWN')) unresolved
            from pinpop.shared_place_enrichment_jobs j join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
            where j.id in (:jobs)
            """).param("jobs",links.stream().map(SharedEnrichmentJobOutcomeStore.Link::jobId).toList())
            .query((r,n)->new SharedEnrichmentJobOutcomeStore.Outcome(
                new SharedEnrichmentJobOutcomeStore.Link(r.getObject("service_data_epoch",UUID.class),r.getObject("public_place_id",UUID.class),r.getObject("id",UUID.class),r.getObject("incarnation_id",UUID.class),r.getLong("generation")),
                true,r.getString("text_status"),r.getString("image_status"),time(r,"terminal_at"),r.getString("terminal_reason"),time(r,"retry_after"),r.getBoolean("unresolved"),time(r,"requested_at"),time(r,"execution_started_at"),time(r,"execution_deadline"),time(r,"image_published_at"))).list();
        return links.stream().map(link->found.stream().filter(outcome->outcome.link().equals(link)).findFirst()
            .orElseGet(()->SharedEnrichmentJobOutcomeStore.Outcome.missing(link))).toList();
    }
    public Optional<StoredReceipt> receipt(Request request){
        return jdbc.sql("select card_id,body_digest,receipt::text from pinpop.private_shared_enrichment_receipts where owner_id=:owner and data_epoch=:epoch and request_id=:request and request_kind in ('SAVE','REFRESH') and expires_at>date_trunc('second',clock_timestamp())")
            .param("owner",request.owner()).param("epoch",request.epoch()).param("request",request.requestId())
            .query((r,n)->new StoredReceipt(r.getObject(1,UUID.class),r.getString(2),receipt(JSON.readTree(r.getString(3))))).optional();
    }
    public Optional<Root> root(UUID epoch,UUID publicId,boolean lock){
        if(lock)transaction();
        return jdbc.sql("select * from pinpop.shared_place_enrichment_roots where service_data_epoch=:epoch and public_place_id=:public and algorithm_version=:algorithm"+(lock?" for update":""))
            .param("epoch",epoch).param("public",publicId).param("algorithm",SharedEnrichmentPolicy.ALGORITHM).query(this::root).optional();
    }
    @Override public Map<UUID,Root> roots(UUID epoch,List<UUID> ids){
        if(ids.isEmpty())return Map.of();if(ids.size()>200)throw new IllegalArgumentException("root batch limit");
        var result=new HashMap<UUID,Root>();
        jdbc.sql("select * from pinpop.shared_place_enrichment_roots where service_data_epoch=:epoch and public_place_id in (:ids) and algorithm_version=:algorithm")
            .param("epoch",epoch).param("ids",ids).param("algorithm",SharedEnrichmentPolicy.ALGORITHM).query(this::root).list()
            .forEach(root->result.put(root.publicPlaceId(),root));return result;
    }
    @Override public Map<UUID,InventoryState> inventoryStates(List<Root> roots,List<SharedEnrichmentSourceProfile> current,Instant now){
        if(roots.isEmpty())return Map.of();if(roots.size()>200)throw new IllegalArgumentException("root batch limit");
        var ids=roots.stream().map(Root::id).toList();
        var graphs=new HashMap<UUID,List<UUID>>();var photos=new HashMap<UUID,List<UUID>>();var uses=new HashSet<UUID>();
        jdbc.sql("""
            select r.id,s.source_use_ids from pinpop.shared_place_enrichment_roots r
            join pinpop.shared_place_enrichment_snapshots s on s.id=r.current_snapshot_id and s.root_id=r.id and s.incarnation_id=r.incarnation_id
            where r.id in (:ids) and r.suppressed_at is null and s.fresh_until>:now and s.graph->>'status' in ('READY','PARTIAL')
            """).param("ids",ids).param("now",at(now)).query((row,n)->{
                var value=Arrays.asList((UUID[])row.getArray("source_use_ids").getArray());graphs.put(row.getObject("id",UUID.class),value);uses.addAll(value);return true;
            }).list();
        jdbc.sql("""
            select r.id,a.source_use_id from pinpop.shared_place_enrichment_roots r
            %s
            join pinpop.shared_place_image_assets a on a.id=m.image_id and a.run_id=m.run_id
            where r.id in (:ids) and r.suppressed_at is null and a.state='UPLOADED' and (a.display_until is null or a.display_until>:now)
            """.formatted(visiblePhotos())).param("ids",ids).param("now",at(now)).query((row,n)->{
                UUID use=row.getObject("source_use_id",UUID.class);photos.computeIfAbsent(row.getObject("id",UUID.class),ignored->new ArrayList<>()).add(use);uses.add(use);return true;
            }).list();
        var displayable=displayableUses(new ArrayList<>(uses),current,now);
        var unresolved=new HashSet<>(jdbc.sql("""
            select distinct j.root_id from pinpop.shared_place_enrichment_jobs j
            join pinpop.shared_place_enrichment_attempts a on a.job_id=j.id
            where j.root_id in (:ids) and a.state in ('RESERVED','DISPATCHED','UNKNOWN')
            """).param("ids",ids).query(UUID.class).list());
        var result=new HashMap<UUID,InventoryState>();
        for(var root:roots){
            var graph=graphs.getOrDefault(root.id(),List.of());
            boolean fresh=!graph.isEmpty()&&new HashSet<>(graph).size()==graph.size()&&graph.stream().allMatch(id->Boolean.TRUE.equals(displayable.get(id)));
            int count=(int)photos.getOrDefault(root.id(),List.of()).stream().filter(id->Boolean.TRUE.equals(displayable.get(id))).count();
            result.put(root.id(),new InventoryState(fresh,count,unresolved.contains(root.id())));
        }
        return result;
    }
    public Root createRoot(UUID epoch,ReadSharedPlaceInputUseCase.Input input){
        transaction();UUID id=UUID.randomUUID(),incarnation=UUID.randomUUID();Instant now=now();
        jdbc.sql("""
            insert into pinpop.shared_place_enrichment_roots(id,service_data_epoch,public_place_id,algorithm_version,incarnation_id,tuple_digest,
              canonical_name,canonical_address,address_kind,input_rights,created_at,updated_at)
            values(:id,:epoch,:public,:algorithm,:incarnation,:digest,:name,:address,:kind,cast(:rights as jsonb),:now,:now)
            """).param("id",id).param("epoch",epoch).param("public",input.publicPlaceId()).param("algorithm",SharedEnrichmentPolicy.ALGORITHM)
            .param("incarnation",incarnation).param("digest",input.tupleDigest()).param("name",input.name()).param("address",input.address()).param("kind",input.addressKind())
            .param("rights",inputRights(input)).param("now",at(now)).update();
        return root(epoch,input.publicPlaceId(),true).orElseThrow();
    }
    public Root reconfirmInput(Root root,ReadSharedPlaceInputUseCase.Input input){
        transaction();
        if(!root.publicPlaceId().equals(input.publicPlaceId())||!root.tupleDigest().equals(input.tupleDigest())||!input.permitted())throw new IllegalArgumentException("public input collision");
        int updated=jdbc.sql("update pinpop.shared_place_enrichment_roots set canonical_name=:name,canonical_address=:address,address_kind=:kind,input_rights=cast(:rights as jsonb),updated_at=clock_timestamp() where id=:root and incarnation_id=:incarnation and active_job_id is null and not exists(select 1 from pinpop.shared_place_enrichment_jobs j where j.public_place_id=:public and j.terminal_at is null)")
            .param("name",input.name()).param("address",input.address()).param("kind",input.addressKind()).param("rights",inputRights(input)).param("root",root.id()).param("incarnation",root.incarnation()).param("public",input.publicPlaceId()).update();
        if(updated!=1)throw new IllegalStateException("shared input reconfirmation fenced");
        return root(root.epoch(),input.publicPlaceId(),true).orElseThrow();
    }
    public Optional<Job> active(UUID publicId){
        return jdbc.sql("""
            select j.*,r.service_data_epoch,r.public_place_id,r.tuple_digest,r.canonical_name,r.canonical_address,r.address_kind,
              ir.terminal_at current_image_published_at
            from pinpop.shared_place_enrichment_jobs j join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
            left join pinpop.shared_place_image_runs ir on ir.id=r.current_image_run_id and ir.job_id=j.id and ir.state='READY'
            where j.public_place_id=:public and j.terminal_at is null
            """)
            .param("public",publicId).query(this::job).optional();
    }
    public Job schedule(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget){
        return schedule(root,profiles,budget,false,false,false);
    }
    public Job scheduleReliable(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,boolean repair){
        if(!scopedPhotoReady()||!readyCapacity()||repair&&!photoWorkerReady())throw new IllegalStateException("shared photo admission unavailable");
        return schedule(root,profiles,budget,true,repair,false);
    }
    public Job scheduleDeferred(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,boolean repair){
        if(!deferredReady()||!readyCapacity()||repair&&!photoWorkerReady())throw new IllegalStateException("deferred admission unavailable");
        return schedule(root,profiles,budget,true,repair,true);
    }
    @Override public Job scheduleOperator(Root root, List<SharedEnrichmentSourceProfile> profiles,
            NeutralEnrichmentBudget budget, OperatorJob mode) {
        boolean deferred = mode != OperatorJob.LEGACY_PHOTO;
        boolean repair = mode != OperatorJob.FULL;
        if (!scopedPhotoReady() || deferred && !deferredReady() || !readyCapacity() || !operatorReadyCapacity()
                || repair && !photoWorkerReady()) throw new IllegalStateException("operator admission unavailable");
        return schedule(root, profiles, budget, true, repair, deferred, mode);
    }
    private Job schedule(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,boolean reliable,boolean repair,boolean deferred){
        return schedule(root, profiles, budget, reliable, repair, deferred, null);
    }
    private Job schedule(Root root,List<SharedEnrichmentSourceProfile> profiles,NeutralEnrichmentBudget budget,
            boolean reliable,boolean repair,boolean deferred,OperatorJob operator){
        transaction();Instant now=now();UUID id=UUID.randomUUID();long generation=Math.addExact(root.generation(),1);
        boolean progressive = reliable && progressiveAdmission.getAsBoolean();
        if (progressive && !ProgressiveEnrichmentCatalog.available(jdbc)) {
            throw new IllegalStateException("progressive enrollment schema unavailable");
        }
        String textStatus="PENDING";
        if(repair){
            if(!photoRepairEligible(root,profiles,now)
                    && !(operator == OperatorJob.PHOTO_REPAIR && repairTextCurrent(root,profiles,now,false)
                        && latestTerminalImageFailed(root) && !unresolvedExecution(root)))
                throw new IllegalStateException("shared photo repair fenced");
            textStatus=jdbc.sql("select graph->>'status' from pinpop.shared_place_enrichment_snapshots where id=:snapshot and root_id=:root and incarnation_id=:incarnation")
                .param("snapshot",root.snapshot()).param("root",root.id()).param("incarnation",root.incarnation()).query(String.class).single();
        }
        String photoColumns=reliable?",photo_execution_policy,job_kind,reused_snapshot_id":"";
        String photoValues=reliable?",:photo_policy,:job_kind,:snapshot":"";
        String originTraceparent = persistableOrigin(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.capture(traces));
        jdbc.sql("""
            insert into pinpop.shared_place_enrichment_jobs(id,root_id,incarnation_id,public_place_id,generation,text_status,image_status,
              requested_at,processing_deadline,budget,source_profiles,input_rights,execution_profile%s)
            values(:id,:root,:incarnation,:public,:generation,:text_status,'PENDING',:now,:deadline,cast(:budget as jsonb),cast(:profiles as jsonb),cast(:input_rights as jsonb),'naver-direct-joint.v3'%s)
            """.formatted(photoColumns+(originTraceparent == null ? "" : ",origin_traceparent")+(operator == null ? "" : ",admission_origin"),
                    photoValues+(originTraceparent == null ? "" : ",:origin_traceparent")+(operator == null ? "" : ",'OPERATOR'")))
            .param("text_status",textStatus).param("photo_policy",deferred?SharedPhotoExecution.DEFERRED_POLICY:SharedPhotoExecution.SCOPED_POLICY).param("job_kind",repair?"PHOTO_REPAIR":"FULL").param("snapshot",repair?root.snapshot():null)
            .param("origin_traceparent",originTraceparent,java.sql.Types.VARCHAR).param("id",id).param("root",root.id()).param("incarnation",root.incarnation()).param("public",root.publicPlaceId())
            .param("generation",generation).param("now",at(now)).param("deadline",deferred?null:at(now.plus(reliable?SharedPhotoExecution.TOTAL:SharedEnrichmentPolicy.TOTAL)),java.sql.Types.TIMESTAMP_WITH_TIMEZONE).param("budget",legacy.writeBudget(budget))
            .param("profiles",json.writeProfiles(profiles)).param("input_rights",inputRights(root.input())).update();
        if (progressive) jdbc.sql("insert into pinpop.shared_place_publication_jobs(job_id,policy) values(:job,:policy)")
            .param("job",id).param("policy",ProgressiveEnrichmentCatalog.POLICY).update();
        int count=jdbc.sql("update pinpop.shared_place_enrichment_roots set active_job_id=:job,generation=:generation,publication_revision=publication_revision+1,retry_after=null,suppressed_at=null,updated_at=:now where id=:root and incarnation_id=:incarnation and generation=:previous")
            .param("job",id).param("generation",generation).param("now",at(now)).param("root",root.id()).param("incarnation",root.incarnation()).param("previous",root.generation()).update();
        if(count!=1)throw new IllegalStateException("shared admission fence lost");
        jdbc.sql("insert into pinpop.shared_place_enrichment_outbox(id,job_id,schema_version,created_at) values(:id,:job,'shared-place-enrichment-job.v1',:now)")
            .param("id",UUID.randomUUID()).param("job",id).param("now",at(now)).update();
        return active(root.publicPlaceId()).orElseThrow();
    }
    private boolean latestTerminalImageFailed(Root root) {
        return jdbc.sql("""
                select image_status='FAILED' from pinpop.shared_place_enrichment_jobs
                where root_id=:root and incarnation_id=:incarnation and terminal_at is not null
                order by generation desc limit 1
                """).param("root",root.id()).param("incarnation",root.incarnation())
                .query(Boolean.class).optional().orElse(false);
    }
    public void recordReceipt(Request r,Receipt receipt,UUID jobId,boolean charged){
        transaction();Instant now=now();
        // Strip replay payload without discarding an active charged leader when an expired key is reused.
        jdbc.sql("""
            with removed as (delete from pinpop.private_shared_enrichment_receipts p
            where p.owner_id=:owner and p.data_epoch=:epoch and p.request_id=:request
              and p.expires_at<=:now and p.charged_leader and p.request_kind in ('SAVE','REFRESH')
              and exists(select 1 from pinpop.shared_place_enrichment_jobs j where j.id=p.job_id and j.terminal_at is null) returning p.*)
            insert into pinpop.private_shared_enrichment_receipts(owner_id,data_epoch,request_id,card_id,contract_revision,request_kind,body_digest,job_id,charged_leader,receipt,created_at,expires_at)
            select owner_id,data_epoch,gen_random_uuid(),null,contract_revision,
              case when request_kind='REFRESH' then 'QUOTA_REFRESH' else 'QUOTA' end,
              repeat('0',64),job_id,charged_leader,'{}'::jsonb,created_at,expires_at from removed
            """).param("owner",r.owner()).param("epoch",r.epoch()).param("request",r.requestId()).param("now",at(now)).update();
        // Expired replay-only rows no longer own an active charged job.
        jdbc.sql("delete from pinpop.private_shared_enrichment_receipts where owner_id=:owner and data_epoch=:epoch and request_id=:request and request_kind in ('SAVE','REFRESH') and expires_at<=:now")
            .param("owner",r.owner()).param("epoch",r.epoch()).param("request",r.requestId()).param("now",at(now)).update();
        jdbc.sql("""
            insert into pinpop.private_shared_enrichment_receipts(owner_id,data_epoch,request_id,card_id,contract_revision,request_kind,body_digest,job_id,charged_leader,receipt,created_at,expires_at)
            values(:owner,:epoch,:request,:card,'shared-place-v1',:kind,:digest,:job,:charged,cast(:receipt as jsonb),:now,:expires)
            """).param("owner",r.owner()).param("epoch",r.epoch()).param("request",r.requestId()).param("card",r.cardId()).param("digest",r.bodyDigest())
            .param("kind",r.kind()).param("job",jobId).param("charged",charged).param("receipt",writeReceipt(receipt)).param("now",at(now)).param("expires",at(now.plusSeconds(86400))).update();
    }
    public Optional<Instant> freshUntil(Root root,List<SharedEnrichmentSourceProfile> current,Instant now){
        if(root.suppressedAt()!=null)return Optional.empty();
        var deadlines=new ArrayList<Instant>();
        if(root.snapshot()!=null){
            var snapshot=jdbc.sql("select fresh_until,source_use_ids from pinpop.shared_place_enrichment_snapshots where id=:id and root_id=:root and incarnation_id=:incarnation")
                .param("id",root.snapshot()).param("root",root.id()).param("incarnation",root.incarnation()).query((r,n)->Map.entry(time(r,"fresh_until"),Arrays.asList((UUID[])r.getArray("source_use_ids").getArray()))).optional();
            if(snapshot.isPresent() && usesCurrent(snapshot.get().getValue(),current,now))return Optional.of(snapshot.get().getKey());
        }
        boolean staged = ProgressiveEnrichmentCatalog.available(jdbc);
        String completedOnly = staged ? """
            and (j.image_status='READY' or not exists(
                select 1 from pinpop.shared_place_publication_jobs p where p.job_id=j.id))
            """ : "";
        jdbc.sql("""
            select a.source_use_id,a.cache_fresh_until,a.display_until from pinpop.shared_place_enrichment_roots r
            %s
            join pinpop.shared_place_image_assets a on a.id=m.image_id and a.run_id=m.run_id
            join pinpop.shared_place_enrichment_jobs j on j.id=a.job_id
            where r.id=:root and a.state='UPLOADED' %s order by m.display_order
            """.formatted(staged?ProgressiveEnrichmentCatalog.VISIBLE_PHOTOS:ProgressiveEnrichmentCatalog.LEGACY_PHOTOS,completedOnly)).param("root",root.id()).query((r,n)->{
                var source=r.getObject(1,UUID.class);
                if(usesCurrent(List.of(source),current,now)) {
                    Instant fresh=time(r,"cache_fresh_until");if(fresh!=null)deadlines.add(SharedEnrichmentSourceProfile.min(fresh,time(r,"display_until")));
                }
                return true;
            }).list();
        return deadlines.stream().min(Instant::compareTo);
    }
    public boolean photoRepairEligible(Root root,List<SharedEnrichmentSourceProfile> current,Instant now){
        return repairTextCurrent(root,current,now,false) && !hasDisplayablePhotos(root,current,now);
    }
    @Override public boolean repairTextCurrent(Root root,List<SharedEnrichmentSourceProfile> current,Instant now,boolean requireDescription){
        if(root.snapshot()==null||root.suppressedAt()!=null)return false;
        var graph=jdbc.sql("""
            select source_use_ids, nullif(btrim(graph #>> '{description,text}'), '') is not null
                and (display_until is null or display_until>:now) has_description
            from pinpop.shared_place_enrichment_snapshots
            where id=:snapshot and root_id=:root and incarnation_id=:incarnation
                and fresh_until>:now and graph->>'status' in ('READY','PARTIAL')
            """).param("snapshot",root.snapshot()).param("root",root.id()).param("incarnation",root.incarnation()).param("now",at(now))
            .query((r,n)->requireDescription && !r.getBoolean("has_description")
                ? List.<UUID>of() : Arrays.asList((UUID[])r.getArray(1).getArray())).optional();
        return graph.isPresent() && usesCurrent(graph.orElseThrow(),current,now);
    }
    boolean hasDisplayablePhotos(Root root,List<SharedEnrichmentSourceProfile> current,Instant now){
        return displayablePhotoIds(root,now).stream().anyMatch(id->usesCurrent(List.of(id),current,now));
    }
    @Override public int displayablePhotoCount(Root root,List<SharedEnrichmentSourceProfile> current,Instant now){
        if(root.suppressedAt()!=null)return 0;
        return (int) displayablePhotoIds(root,now).stream().filter(id->usesCurrent(List.of(id),current,now)).count();
    }
    private List<UUID> displayablePhotoIds(Root root, Instant now) {
        return jdbc.sql("""
            select a.source_use_id from pinpop.shared_place_enrichment_roots r
            %s
            join pinpop.shared_place_image_assets a on a.id=m.image_id and a.run_id=m.run_id
            where r.id=:root and a.state='UPLOADED' and (a.display_until is null or a.display_until>:now)
            """.formatted(visiblePhotos())).param("root",root.id()).param("now",at(now)).query(UUID.class).list();
    }
    public Optional<Instant> photoRetryAfter(Root root){
        // The terminal transaction owns this policy decision, including historical values.
        return Optional.ofNullable(root.retryAfter());
    }
    private boolean usesCurrent(List<UUID> ids,List<SharedEnrichmentSourceProfile> current,Instant now){
        if(ids.isEmpty())return false;var values=displayableUses(ids,current,now);
        return values.size()==ids.size()&&ids.stream().allMatch(id->Boolean.TRUE.equals(values.get(id)));
    }
    private Map<UUID,Boolean> displayableUses(List<UUID> ids,List<SharedEnrichmentSourceProfile> current,Instant now){
        if(ids.isEmpty())return Map.of();var values=new HashMap<UUID,Boolean>();
        jdbc.sql("select u.id,u.source_profile::text,u.fields,u.purpose,u.display_until,u.used_at,u.revoked_at,to_jsonb(j)->>'execution_profile' as execution_profile from pinpop.shared_place_enrichment_source_uses u join pinpop.shared_place_enrichment_jobs j on j.id=u.job_id where u.id in (:ids)")
            .param("ids",ids).query((r,n)->{
                boolean allowed=false;
                if(r.getObject("revoked_at")==null&&SharedEnrichmentSourceProfile.before(now,time(r,"display_until"))){
                    var pin=json.readProfiles("["+r.getString("source_profile")+"]").getFirst();
                    var fields=Set.copyOf(Arrays.asList((String[])r.getArray("fields").getArray()));
                    allowed=new SharedEnrichmentPolicy.Use(pin,fields,"IMAGE".equals(r.getString("purpose")),time(r,"used_at"),time(r,"display_until"),false,SharedJointExecution.joint(r.getString("execution_profile"))).displayable(current,now);
                }
                values.put(r.getObject("id",UUID.class),allowed);return true;
            }).list();return values;
    }
    Root root(ResultSet r,int n)throws SQLException{
        return new Root(r.getObject("id",UUID.class),r.getObject("service_data_epoch",UUID.class),r.getObject("public_place_id",UUID.class),r.getString("tuple_digest"),input(r),r.getObject("incarnation_id",UUID.class),
            r.getLong("generation"),r.getLong("publication_revision"),r.getObject("active_job_id",UUID.class),r.getObject("current_snapshot_id",UUID.class),
            r.getObject("current_image_run_id",UUID.class),time(r,"retry_after"),time(r,"suppressed_at"));
    }
    private Job job(ResultSet r,int n)throws SQLException{
        return new Job(r.getObject("id",UUID.class),r.getObject("root_id",UUID.class),r.getObject("service_data_epoch",UUID.class),input(r),
            r.getObject("incarnation_id",UUID.class),r.getLong("generation"),r.getLong("fence"),r.getObject("processing_token",UUID.class),
            r.getString("text_status"),r.getString("image_status"),time(r,"requested_at"),time(r,"processing_deadline"),time(r,"terminal_at"),
            json.readProfiles(r.getString("source_profiles")),legacy.readBudget(r.getString("budget")),optionalString(r,"execution_profile"),optionalString(r,"photo_execution_policy"),optionalString(r,"job_kind"),optionalUuid(r,"reused_snapshot_id"),
            optionalString(r,"origin_traceparent"),r.getString("terminal_reason"),optionalTime(r,"current_retry_after"),optionalTime(r,"current_image_published_at"));
    }
    /** A V35 SELECT j.* has no optional column. It still decodes to the legacy NULL pin. */
    private static String optionalString(ResultSet row,String column)throws SQLException{
        var metadata=row.getMetaData();
        for(int i=1;i<=metadata.getColumnCount();i++)if(metadata.getColumnLabel(i).equals(column))return row.getString(i);
        return null;
    }
    private static Instant optionalTime(ResultSet row,String column)throws SQLException{
        var metadata=row.getMetaData();
        for(int i=1;i<=metadata.getColumnCount();i++)if(metadata.getColumnLabel(i).equals(column))return time(row,i);
        return null;
    }
    private static Instant time(ResultSet row,int column)throws SQLException{
        var value=row.getObject(column,OffsetDateTime.class);
        return value==null?null:value.toInstant();
    }
    private static UUID optionalUuid(ResultSet row,String column)throws SQLException{String value=optionalString(row,column);return value==null?null:UUID.fromString(value);}
    private static ReadSharedPlaceInputUseCase.Input input(ResultSet r)throws SQLException{
        if(r.getString("canonical_name")==null)return null;
        JsonNode pins=JSON.readTree(r.getString("input_rights"));
        return new ReadSharedPlaceInputUseCase.Input(r.getObject("public_place_id",UUID.class),r.getString("tuple_digest"),
            r.getString("canonical_name"),r.getString("canonical_address"),r.getString("address_kind"),binding(pins.get("basic")),queryBinding(pins.get("query")));
    }
    private static ReadSharedPlaceInputUseCase.QueryRights queryBinding(JsonNode n){return new ReadSharedPlaceInputUseCase.QueryRights(n.get("policyDigest").asString(),Instant.parse(n.get("usedAt").asString()),n.get("useUntil").isNull()?null:Instant.parse(n.get("useUntil").asString()),n.get("retentionUntil").isNull()?null:Instant.parse(n.get("retentionUntil").asString()));}
    private static NeutralPlaceContracts.RightsBinding binding(JsonNode rights){
        var fields=new ArrayList<String>();rights.get("effectiveFieldAllowlist").forEach(v->fields.add(v.asString()));
        return new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.NAVER_LOCAL,rights.get("rightsProfileId").asString(),
            rights.get("rightsProfileDigest").asString(),fields,Instant.parse(rights.get("validUntil").asString()),Instant.parse(rights.get("retentionDeadline").asString()));
    }
    private static Map<String,Object> rights(NeutralPlaceContracts.RightsBinding p){
        return Map.of("rightsProfileId",p.rightsProfileId(),"rightsProfileDigest",p.rightsProfileDigest(),
            "effectiveFieldAllowlist",p.effectiveFieldAllowlist(),"validUntil",p.validUntil().toString(),"retentionDeadline",p.retentionDeadline().toString());
    }
    private static String inputRights(ReadSharedPlaceInputUseCase.Input input){
        if(!input.permitted())throw new IllegalArgumentException("shared input requires explicit authority");
        var query=new LinkedHashMap<String,Object>();query.put("policyDigest",input.queryRights().policyDigest());query.put("usedAt",input.queryRights().usedAt().toString());query.put("useUntil",input.queryRights().useUntil()==null?null:input.queryRights().useUntil().toString());query.put("retentionUntil",input.queryRights().retentionUntil()==null?null:input.queryRights().retentionUntil().toString());
        return JSON.writeValueAsString(Map.of("basic",rights(input.rights()),"query",query));
    }
    public static String writeReceipt(Receipt r){
        var map=new LinkedHashMap<String,Object>();map.put("schemaVersion","pinpop-shared-place-refresh.v1");
        map.put("dataEpoch",r.dataEpoch());map.put("cardId",r.cardId());map.put("requestId",r.requestId());map.put("decision",r.decision());map.put("reason",r.reason());
        map.put("publicPlaceId",r.publicPlaceId());map.put("incarnationId",r.incarnationId());map.put("generation",r.generation());map.put("publicationRevision",r.publicationRevision());
        map.put("retryAfter",r.retryAfter()==null?null:r.retryAfter().toString());return JSON.writeValueAsString(map);
    }
    private static Receipt receipt(JsonNode r){return new Receipt(uuid(r,"dataEpoch"),uuid(r,"cardId"),uuid(r,"requestId"),r.get("decision").asString(),
        r.get("reason").isNull()?null:r.get("reason").asString(),uuid(r,"publicPlaceId"),uuid(r,"incarnationId"),r.get("generation").asString(),
        r.get("publicationRevision").asString(),r.get("retryAfter").isNull()?null:Instant.parse(r.get("retryAfter").asString()));}
    private static UUID uuid(JsonNode n,String field){return n.get(field).isNull()?null:UUID.fromString(n.get(field).asString());}
    private static Instant time(ResultSet r,String field)throws SQLException{var v=r.getObject(field,OffsetDateTime.class);return v==null?null:v.toInstant();}
    private static OffsetDateTime at(Instant value){return value==null?null:value.atOffset(ZoneOffset.UTC);}
    public Optional<Job> findJob(UUID id,boolean lock){
        if(lock){transaction();policyLock();jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((r,n)->true).single();}
        return jdbc.sql("select j.*,r.service_data_epoch,r.public_place_id,r.tuple_digest,r.canonical_name,r.canonical_address,r.address_kind,case when r.incarnation_id=j.incarnation_id and r.generation=j.generation then r.retry_after end current_retry_after from pinpop.shared_place_enrichment_jobs j join pinpop.shared_place_enrichment_roots r on r.id=j.root_id where j.id=:id"+(lock?" for update of j":""))
            .param("id",id).query(this::job).optional();
    }
    public Optional<Job> claim(UUID id){
        transaction();
        if (!progressiveReady()) return Optional.empty();
        var found=findJob(id,true);
        if(found.isEmpty() || !(found.get().photoRepair()?"PENDING".equals(found.get().imageStatus()):"PENDING".equals(found.get().textStatus())) || found.get().deadline()!=null&&!now().isBefore(found.get().deadline()))return Optional.empty();
        var job=found.get();UUID token=UUID.randomUUID();
        String firstStart=job.deferredExecution()
            ? ",execution_started_at=:started,execution_deadline=:deadline,processing_deadline=:deadline" : "";
        Instant started=now(),deadline=job.deferredExecution()?started.plus(SharedPhotoExecution.TOTAL):job.deadline();
        int changed=jdbc.sql("update pinpop.shared_place_enrichment_jobs set "+(job.photoRepair()?"":"text_status='PROCESSING',")
            +"fence=fence+1,processing_token=:token,lease_until=:deadline"+firstStart
            +" where id=:id and fence=0 and terminal_at is null and "
            +(job.photoRepair()?"job_kind='PHOTO_REPAIR' and image_status='PENDING'":"text_status='PENDING'")
            +(job.deferredExecution()?" and execution_started_at is null and execution_deadline is null":""))
            .param("id",id).param("token",token).param("started",at(started)).param("deadline",at(deadline)).update();
        if(changed!=1)return Optional.empty();
        jdbc.sql("update pinpop.shared_place_enrichment_roots set publication_revision=publication_revision+1,updated_at=:now where id=:root and active_job_id=:job")
            .param("now",at(now())).param("root",job.rootId()).param("job",id).update();
        return findJob(id,false);
    }
    public boolean owns(Job job){
        if(job.photoRepair()&&!repairSnapshotCurrent(job))return false;
        return jdbc.sql("""
            select exists(select 1 from pinpop.shared_place_enrichment_jobs j join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
              join pinpop.place_runtime_state s on s.singleton and s.epoch=r.service_data_epoch and s.contract_profile='NAVER_V1'
              where j.id=:id and j.fence=:fence and j.processing_token=:token and j.incarnation_id=:incarnation
              and r.incarnation_id=j.incarnation_id and r.generation=j.generation and r.active_job_id=j.id and r.suppressed_at is null
              and j.terminal_at is null and j.processing_deadline>date_trunc('second',clock_timestamp()))
            """).param("id",job.id()).param("fence",job.fence()).param("token",job.token()).param("incarnation",job.incarnation()).query(Boolean.class).single();
    }
    private boolean repairSnapshotCurrent(Job job){
        if(job.reusedSnapshotId()==null)return false;
        var state=new JdbcSharedUsePolicyState(jdbc).read();
        if(state.active()==null||state.pending()!=null)return false;
        var uses=jdbc.sql("select s.source_use_ids from pinpop.shared_place_enrichment_roots r join pinpop.shared_place_enrichment_snapshots s on s.id=r.current_snapshot_id and s.incarnation_id=r.incarnation_id where r.id=:root and s.id=:snapshot and s.fresh_until>clock_timestamp()")
            .param("root",job.rootId()).param("snapshot",job.reusedSnapshotId()).query((r,n)->Arrays.asList((UUID[])r.getArray(1).getArray())).optional();
        return uses.isPresent()&&usesCurrent(uses.get(),state.active().sources(),now());
    }
    public boolean retryableBeforeReservation(Job job){
        var current=findJob(job.id(),true).orElse(null);
        return current!=null&&owns(job)&&current.textStatus().equals(job.textStatus())&&current.imageStatus().equals(job.imageStatus())
            &&jdbc.sql("""
                select not exists(select 1 from pinpop.shared_place_enrichment_attempts where job_id=:job)
                  and not exists(select 1 from pinpop.shared_place_image_runs where job_id=:job)
                  and not exists(select 1 from pinpop.shared_place_enrichment_snapshots where job_id=:job)
                """).param("job",job.id()).query(Boolean.class).single();
    }
    public List<Call> calls(UUID jobId){
        return jdbc.sql("select * from pinpop.shared_place_enrichment_attempts where job_id=:id order by ordinal").param("id",jobId)
            .query((r,n)->new Call(r.getObject("id",UUID.class),r.getInt("ordinal"),NeutralEnrichmentCall.Operation.valueOf(r.getString("operation")),
                r.getString("state"),r.getBigDecimal("reserved_usd"),r.getBigDecimal("actual_usd"),r.getString("observation")==null?null:JSON.readValue(r.getString("observation"),com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess.Observation.class))).list();
    }
    public Optional<Call> reserve(Job job,NeutralEnrichmentCall.Operation operation){
        transaction();findJob(job.id(),true);
        if(!owns(job)||job.photoRepair()&&operation!=NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP)return Optional.empty();
        var calls=calls(job.id());
        if(calls.size()>=16 || calls.stream().filter(c->c.operation()==operation).count()>=operation.maxDispatch() ||
            calls.stream().anyMatch(c->c.operation().paid() && c.observation()!=null && c.observation().outcome()==NeutralEnrichmentCall.Outcome.MISCONFIGURED))return Optional.empty();
        java.math.BigDecimal amount;
        try{amount=job.budget().reservation(operation,now());}catch(IllegalArgumentException denied){return Optional.empty();}
        var spent=calls.stream().map(Call::accounted).reduce(java.math.BigDecimal.ZERO,java.math.BigDecimal::add);
        if(spent.add(amount).compareTo(job.budget().jobMaxUsd())>0)return Optional.empty();
        UUID id=UUID.randomUUID();int ordinal=calls.size()+1;
        jdbc.sql("insert into pinpop.shared_place_enrichment_attempts(id,job_id,ordinal,operation,fence,state,reserved_usd,reserved_at) values(:id,:job,:ordinal,:operation,:fence,'RESERVED',:amount,:now)")
            .param("id",id).param("job",job.id()).param("ordinal",ordinal).param("operation",operation.name()).param("fence",job.fence())
            .param("amount",amount).param("now",at(now())).update();
        return Optional.of(new Call(id,ordinal,operation,"RESERVED",amount,null,null));
    }
    public boolean dispatch(Job job,UUID id){
        transaction();findJob(job.id(),true);if(!owns(job))return false;
        return jdbc.sql("update pinpop.shared_place_enrichment_attempts set state='DISPATCHED',dispatched_at=:now where id=:id and job_id=:job and fence=:fence and state='RESERVED'")
            .param("now",at(now())).param("id",id).param("job",job.id()).param("fence",job.fence()).update()==1;
    }
    public boolean complete(Job job,UUID id,com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess.Observation observation,java.math.BigDecimal actual){
        transaction();findJob(job.id(),true);
        // Usage may settle after a deadline; a fenced executor cannot publish content.
        String state=observation.outcome()==NeutralEnrichmentCall.Outcome.UNKNOWN?"UNKNOWN":observation.outcome()==NeutralEnrichmentCall.Outcome.SUCCEEDED?"SUCCEEDED":"FAILED";
        return jdbc.sql("update pinpop.shared_place_enrichment_attempts set state=:state,actual_usd=:actual,finished_at=:now,observation=cast(:observation as jsonb) where id=:id and job_id=:job and fence=:fence and state in ('RESERVED','DISPATCHED')")
            .param("state",state).param("actual",actual).param("now",at(now())).param("observation",JSON.writeValueAsString(observation))
            .param("id",id).param("job",job.id()).param("fence",job.fence()).update()==1;
    }
    public boolean cancelUndispatchedPermitTimeout(Job job,UUID id,long durationMillis){
        transaction();findJob(job.id(),true);if(!owns(job))return false;
        var observation=new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess.Observation(
            NeutralEnrichmentCall.Outcome.CANCELLED,durationMillis,0,null,null,null,null,null,0,0,0);
        return jdbc.sql("update pinpop.shared_place_enrichment_attempts set state='FAILED',actual_usd=null,finished_at=:now,observation=cast(:observation as jsonb) where id=:id and job_id=:job and fence=:fence and state='RESERVED' and dispatched_at is null")
            .param("now",at(now())).param("observation",JSON.writeValueAsString(observation))
            .param("id",id).param("job",job.id()).param("fence",job.fence()).update()==1;
    }
    private void policyLock(){jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.shared-policy.v1',0))").query((r,n)->true).single();}
    private boolean authoritative(Collection<SharedEnrichmentPolicy.Use> uses,Instant now){
        var state=new JdbcSharedUsePolicyState(jdbc).read();return state.active()!=null&&state.pending()==null&&SharedEnrichmentPolicy.displayable(uses,state.active().sources(),now);
    }
    private Instant anchor(Job job,Instant now){
        jdbc.sql("update pinpop.shared_place_enrichment_jobs set cache_collected_at=:now,cache_fresh_until=:fresh where id=:id and cache_collected_at is null").param("id",job.id()).param("now",at(now)).param("fresh",at(now.plus(SharedEnrichmentPolicy.FRESHNESS))).update();
        return jdbc.sql("select cache_collected_at from pinpop.shared_place_enrichment_jobs where id=:id").param("id",job.id()).query(OffsetDateTime.class).single().toInstant();
    }
    private boolean jointCommitPermitted(NeutralEnrichmentResult result,Collection<SharedEnrichmentPolicy.Use> uses,
            List<SharedEnrichmentSourceProfile> current,Instant now){
        if(uses.stream().noneMatch(SharedEnrichmentPolicy.Use::joint))return true;
        var authorities=new ArrayList<EnrichmentSourceAuthority>();
        for(var use:uses){
            var policy=current.stream().filter(p->p.source()==use.profile().source()).findFirst().orElse(null);
            if(policy==null)return false;
            var authority=new SharedJointSourceAuthority(policy);
            if(!use.authority().permits(EnrichmentSourceProfile.Capability.MODEL_INPUT,use.fields(),now)
                    ||!authority.permits(EnrichmentSourceProfile.Capability.MODEL_INPUT,use.fields(),now))return false;
            authorities.add(authority);
        }
        return NeutralEnrichmentProjectionRights.permits(result,authorities,now);
    }
    private boolean authoritativeGraph(NeutralEnrichmentResult result,Collection<SharedEnrichmentPolicy.Use> uses,Instant now){
        var state=new JdbcSharedUsePolicyState(jdbc).read();
        return state.active()!=null&&state.pending()==null&&SharedEnrichmentPolicy.displayable(uses,state.active().sources(),now)
            &&jointCommitPermitted(result,uses,state.active().sources(),now);
    }
    @Override
    public boolean publishProgress(Job job,
            com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.TextStage stage,
            NeutralEnrichmentResult result, List<SharedEnrichmentSourceProfile> current,
            Map<EnrichmentSourceProfile.Source, Set<String>> descriptionFields) {
        transaction();
        var existing = findJob(job.id(), true).orElse(null);
        if (existing == null || !owns(job) || !progressive(job) || job.photoRepair()) return false;
        lockPublicationRoot(job);
        if (result.facts().isEmpty()) return true;
        int stageNumber = stage.ordinal();
        if (jdbc.sql("select exists(select 1 from pinpop.shared_place_text_publications where job_id=:job and stage>=:stage)")
                .param("job",job.id()).param("stage",stageNumber).query(Boolean.class).single()) return true;

        Instant now = now();
        var uses = graphUses(result, existing.profiles(), now, true, descriptionFields);
        if (!SharedEnrichmentPolicy.displayable(uses, current, now) || !jointCommitPermitted(result, uses, current, now)
                || !authoritativeGraph(result, uses, now)
                || !NeutralEnrichmentProjectionRights.permits(result, uses.stream().map(SharedEnrichmentPolicy.Use::authority).toList(), now)) {
            return true;
        }
        var known = changedComponents(job, stage, result);
        if (known.isEmpty()) return true;
        String graph;
        try { graph = json.writeGraph(result); }
        catch (SharedEnrichmentJsonCodec.ResultTooLarge tooLarge) { return true; }
        UUID naver = null, web = null;
        for (var use : uses) {
            UUID id = sourceUse(job, use, now);
            if (use.profile().source() == EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML) naver = id;
            else web = id;
        }
        Instant collected = anchor(job, now);
        jdbc.sql("""
            insert into pinpop.shared_place_text_publications
              (job_id,root_id,incarnation_id,stage,graph,field_summaries,practical_details,naver_use,web_use,researched_at,fresh_until,display_until)
            values(:job,:root,:incarnation,:stage,cast(:graph as jsonb),cast(:summaries as jsonb),cast(:details as jsonb),
              :naver,:web,:researched,:fresh,:display)
            """).param("job",job.id()).param("root",job.rootId()).param("incarnation",job.incarnation())
            .param("stage",stageNumber).param("graph",graph).param("summaries",NeutralFieldSummaryJsonCodec.write(result))
            .param("details",NeutralPracticalDetailsJsonCodec.write(result)).param("naver",naver).param("web",web)
            .param("researched",at(collected)).param("fresh",at(SharedEnrichmentPolicy.freshUntil(collected,uses)))
            .param("display",at(SharedEnrichmentPolicy.displayUntil(uses))).update();
        // Initial adoption keeps the original ownership, timestamps and source uses for missing fields.
        jdbc.sql("""
            insert into pinpop.shared_place_text_memberships(root_id,incarnation_id,component,legacy_snapshot_id)
            select r.id,r.incarnation_id,c.component,r.current_snapshot_id
            from pinpop.shared_place_enrichment_roots r
            cross join (values ('MENU'),('PRICE'),('PARKING'),('BUSINESS_HOURS'),('KEYWORDS'),('DESCRIPTION')) c(component)
            where r.id=:root and r.current_snapshot_id is not null
              and not exists(select 1 from pinpop.shared_place_text_memberships where root_id=r.id)
            """).param("root",job.rootId()).update();
        for (String component : known) {
            // Replacing a component must not make a past source use current again.
            jdbc.sql("delete from pinpop.shared_place_text_memberships where root_id=:root and component=:component")
                .param("root",job.rootId()).param("component",component).update();
            jdbc.sql("""
                insert into pinpop.shared_place_text_memberships(root_id,incarnation_id,component,job_id,stage)
                values(:root,:incarnation,:component,:job,:stage)
                """).param("root",job.rootId()).param("incarnation",job.incarnation()).param("component",component)
                .param("job",job.id()).param("stage",stageNumber).update();
        }
        advancePublication(job, now);
        return true;
    }

    private List<String> changedComponents(Job job,
            com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.TextStage stage,
            NeutralEnrichmentResult result) {
        if (stage == com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.TextStage.DESCRIPTION) {
            return result.description()==null?List.of():List.of("DESCRIPTION");
        }
        var earlier = stage==com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.TextStage.WEB
            ? jdbc.sql("""
                select graph::text,field_summaries::text,practical_details::text
                from pinpop.shared_place_text_publications where job_id=:job and stage=0
                """).param("job",job.id()).query((row,n)->NeutralPracticalDetailsJsonCodec.read(
                    NeutralFieldSummaryJsonCodec.read(json.readGraph(row.getString(1)),row.getString(2)),row.getString(3)))
                .optional().orElse(null)
            : null;
        var known = new ArrayList<String>();
        result.fields().forEach((field,value)->{
            boolean changed = earlier==null || !value.equals(earlier.fields().get(field))
                || !Objects.equals(result.fieldSummaries().get(field),earlier.fieldSummaries().get(field))
                || !Objects.equals(result.practicalDetails().fields().get(field),earlier.practicalDetails().fields().get(field));
            if (changed && value.status()!=NeutralEnrichmentResult.FieldStatus.UNKNOWN) known.add(field.name());
        });
        if (!result.keywords().isEmpty() && (earlier==null || !result.keywords().equals(earlier.keywords()))) known.add("KEYWORDS");
        return known;
    }

    private void lockPublicationRoot(Job job) {
        boolean present = jdbc.sql("""
            select id from pinpop.shared_place_enrichment_roots
            where id=:root and incarnation_id=:incarnation and generation=:generation
              and active_job_id=:job and suppressed_at is null for update
            """).param("root",job.rootId()).param("incarnation",job.incarnation())
            .param("generation",job.generation()).param("job",job.id()).query(UUID.class).optional().isPresent();
        if (!present) throw new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.Interrupted();
    }

    private void advancePublication(Job job, Instant now) {
        int count = jdbc.sql("""
            update pinpop.shared_place_enrichment_roots set publication_revision=publication_revision+1,updated_at=:now
            where id=:root and incarnation_id=:incarnation and active_job_id=:job and generation=:generation
            """).param("now",at(now)).param("root",job.rootId()).param("incarnation",job.incarnation())
            .param("job",job.id()).param("generation",job.generation()).update();
        if (count != 1) throw new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.Interrupted();
    }

    public boolean publishText(Job job,NeutralEnrichmentResult result,List<SharedEnrichmentSourceProfile> current){
        return publishText(job,result,current,Map.of());
    }
    @Override public boolean publishText(Job job,NeutralEnrichmentResult result,List<SharedEnrichmentSourceProfile> current,
            Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields){
        try (var span = com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.persist(traces)) {
            boolean written = persistText(job,result,current,descriptionFields); span.written(written); return written;
        }
    }
    private boolean persistText(Job job,NeutralEnrichmentResult result,List<SharedEnrichmentSourceProfile> current,
            Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields){
        transaction();var stored=findJob(job.id(),true).orElse(null);if(stored==null||stored.photoRepair()||!owns(job))return false;
        String status=result.status().name(),reason=result.reason()==null?null:result.reason().name();UUID snapshot=null;Instant now=now();
        if(Set.of("READY","PARTIAL").contains(status)){
            var uses=graphUses(result,stored.profiles(),now,SharedJointExecution.joint(stored.executionProfile()),descriptionFields);
            if(!SharedEnrichmentPolicy.displayable(uses,current,now) || !jointCommitPermitted(result,uses,current,now)
                || !authoritativeGraph(result,uses,now) ||
                !NeutralEnrichmentProjectionRights.permits(result,uses.stream().map(SharedEnrichmentPolicy.Use::authority).toList(),now)){
                status="SKIPPED";reason="CAPABILITY_EXPIRED";
            }else{
                String graph=null;
                try{graph=json.writeGraph(result);}catch(SharedEnrichmentJsonCodec.ResultTooLarge tooLarge){status="FAILED";reason="RESULT_TOO_LARGE";}
                if(graph!=null){
                    var ids=new ArrayList<UUID>();
                    UUID naver=null,tavily=null;
                    for(var use:uses){UUID used=sourceUse(job,use,now);ids.add(used);if(use.profile().source()==EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML)naver=used;else tavily=used;}
                    Instant anchor=anchor(job,now);snapshot=UUID.randomUUID();
                    boolean summaries=SharedJointExecution.version(stored.executionProfile()).reviewSummaries();
                    var insert=jdbc.sql("""
                        insert into pinpop.shared_place_enrichment_snapshots(id,root_id,incarnation_id,job_id,graph,source_use_ids,naver_source_use_id,tavily_source_use_id,researched_at,fresh_until,display_until%s)
                        values(:id,:root,:incarnation,:job,cast(:graph as jsonb),cast(:uses as uuid[]),:naver,:tavily,:researched,:fresh,:display%s)
                        """.formatted(summaries?",field_summaries,practical_details":"",summaries?",cast(:summaries as jsonb),cast(:practical as jsonb)":"")).param("id",snapshot).param("root",job.rootId()).param("incarnation",job.incarnation()).param("job",job.id())
                        .param("graph",graph).param("uses","{"+String.join(",",ids.stream().map(UUID::toString).toList())+"}")
                        .param("naver",naver).param("tavily",tavily).param("researched",at(anchor)).param("fresh",at(SharedEnrichmentPolicy.freshUntil(anchor,uses))).param("display",at(SharedEnrichmentPolicy.displayUntil(uses)));
                    if(summaries)insert.param("summaries",NeutralFieldSummaryJsonCodec.write(result)).param("practical",NeutralPracticalDetailsJsonCodec.write(result));
                    insert.update();
                }
            }
        }
        if("FAILED".equals(status) && result.reason()==NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE &&
            !calls(job.id()).isEmpty() && calls(job.id()).stream().allMatch(c->c.observation()!=null && c.observation().outcome()==NeutralEnrichmentCall.Outcome.SUCCEEDED)){
            status="EMPTY";reason=null;
        }
        if (snapshot != null && ProgressiveEnrichmentCatalog.available(jdbc) && !progressive(job)) {
            jdbc.sql("delete from pinpop.shared_place_text_memberships where root_id=:root")
                .param("root",job.rootId()).update();
        }
        jdbc.sql("update pinpop.shared_place_enrichment_jobs set text_status=:status,terminal_reason=:reason where id=:job")
            .param("status",status).param("reason",reason).param("job",job.id()).update();
        jdbc.sql("update pinpop.shared_place_enrichment_roots set current_snapshot_id=coalesce(:snapshot,current_snapshot_id),publication_revision=publication_revision+1,updated_at=:now where id=:root and active_job_id=:job and incarnation_id=:incarnation")
            .param("snapshot",snapshot).param("now",at(now)).param("root",job.rootId()).param("job",job.id()).param("incarnation",job.incarnation()).update();
        return true;
    }
    private List<SharedEnrichmentPolicy.Use> graphUses(NeutralEnrichmentResult graph,List<SharedEnrichmentSourceProfile> profiles,Instant now,
            boolean joint,Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields){
        var citationSources=new HashMap<UUID,EnrichmentSourceProfile.Source>();
        for(var c:graph.citations())citationSources.put(c.id(),c.sourceKind()==NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION?EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML:EnrichmentSourceProfile.Source.TAVILY_WEB);
        var fields=new EnumMap<EnrichmentSourceProfile.Source,Set<String>>(EnrichmentSourceProfile.Source.class);
        for(var f:graph.facts())for(var citation:f.citationIds())fields.computeIfAbsent(citationSources.get(citation),k->new TreeSet<>()).add(sharedField(f.field()));
        for(var k:graph.keywords())for(var citation:k.citationIds())fields.computeIfAbsent(citationSources.get(citation),source->new TreeSet<>()).add("keywords");
        if(joint){
            for(var conflict:graph.conflicts())for(var alternative:conflict.alternatives())for(var citation:alternative.citationIds())
                fields.computeIfAbsent(citationSources.get(citation),source->new TreeSet<>()).add(sharedField(conflict.field()));
            var descriptionSources=new HashSet<EnrichmentSourceProfile.Source>();
            if(graph.description()!=null)for(var citation:graph.description().citationIds())descriptionSources.add(citationSources.get(citation));
            if(!descriptionSources.equals(descriptionFields.keySet())||descriptionFields.values().stream().anyMatch(f->f.isEmpty()||f.size()>10))return List.of();
            descriptionFields.forEach((source,used)->fields.computeIfAbsent(source,key->new TreeSet<>()).addAll(used));
            if(!fields.keySet().containsAll(citationSources.values()))return List.of();
        }else{
            if(!descriptionFields.isEmpty())return List.of();
            // Historical NULL jobs retain their original source-use interpretation.
            for(var source:citationSources.values())fields.computeIfAbsent(source,key->new TreeSet<>()).add("name");
        }
        return fields.entrySet().stream().map(entry->{
            var profile=profiles.stream().filter(p->p.source()==entry.getKey()).findFirst().orElseThrow();
            return new SharedEnrichmentPolicy.Use(profile,entry.getValue(),false,now,profile.information().displayUntil(now),false,joint);
        }).toList();
    }
    private static String sharedField(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field field){
        return switch(field){case MENU->"menus";case PRICE->"prices";case PARKING->"parking";case BUSINESS_HOURS->"businessHours";default->throw new IllegalArgumentException("invalid shared field");};
    }
    private UUID sourceUse(Job job,SharedEnrichmentPolicy.Use use,Instant now){
        UUID id=UUID.randomUUID();var p=use.profile().pin(now);var grant=use.image()?p.images():p.information();String profile=json.writeProfiles(List.of(p));profile=profile.substring(1,profile.length()-1);
        jdbc.sql("""
            insert into pinpop.shared_place_enrichment_source_uses(id,job_id,source,profile_id,revision_digest,source_profile,fields,purpose,used_at,display_until,retention_until)
            values(:id,:job,:source,:profile,:revision,cast(:metadata as jsonb),cast(:fields as text[]),:purpose,:now,:display,:retention)
            """).param("id",id).param("job",job.id()).param("source",p.source().name()).param("profile",p.profileId()).param("revision",p.revisionDigest())
            .param("metadata",profile).param("fields","{"+String.join(",",new TreeSet<>(use.fields()))+"}").param("purpose",use.image()?"IMAGE":"GRAPH")
            .param("now",at(now)).param("display",at(grant.displayUntil(now))).param("retention",at(grant.retentionLimit().deadline(now))).update();return id;
    }
    public boolean finishImages(Job job,String status){
        return finishImages(job,status,null);
    }
    public boolean finishImages(Job job,String status,NeutralEnrichmentResult.Reason terminalReason){
        transaction();var current=findJob(job.id(),true).orElse(null);
        if(current==null || !owns(job) || !Set.of("READY","EMPTY","FAILED","SKIPPED").contains(status) ||
            Set.of("PENDING","PROCESSING","RETRY_WAIT").contains(current.textStatus()))return false;
        Instant now=now();String reason=terminalReason!=null?terminalReason.name():"FAILED".equals(status) && current.textStatus().equals("EMPTY")?"PROVIDER_UNAVAILABLE":null;
        if (progressive(job)) {
            if (!status.equals("READY")) jdbc.sql("""
                update pinpop.shared_place_image_runs set state=:status,terminal_at=:now
                where job_id=:job and fence=:fence and state='PROCESSING'
                """).param("status",status).param("now",at(now)).param("job",job.id()).param("fence",job.fence()).update();
            clearPhotoBaseline(job);
        }
        jdbc.sql("update pinpop.shared_place_enrichment_jobs set image_status=:status,terminal_at=:now,terminal_reason=coalesce(:reason,terminal_reason),processing_token=null,lease_until=null where id=:id")
            .param("status",status).param("now",at(now)).param("reason",reason).param("id",job.id()).update();
        Instant retry=SharedEnrichmentPolicy.cooldown(current.textStatus(),status,now);
        jdbc.sql("update pinpop.shared_place_enrichment_roots set active_job_id=null,publication_revision=publication_revision+1,retry_after=:retry,updated_at=:now where id=:root and active_job_id=:job")
            .param("retry",at(retry)).param("now",at(now)).param("root",job.rootId()).param("job",job.id()).update();return true;
    }
    public int supervise(){return supervise(job->{});}
    public int supervise(java.util.function.Consumer<Job> terminal){
        transaction();policyLock();
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((r,n)->true).single();
        // No provider restart: candidates are memory-only. Terminal text survives a worker crash.
        var expired=jdbc.sql("""
            select id from pinpop.shared_place_enrichment_jobs where terminal_at is null and processing_deadline<=date_trunc('second',clock_timestamp())
            order by processing_deadline limit 100 for update skip locked
            """).query(UUID.class).list();
        for(UUID id:expired){
            var job=findJob(id,false).orElseThrow();Instant now=now();
            clearPhotoBaseline(job);
            jdbc.sql("update pinpop.shared_place_image_runs set state='FAILED',terminal_at=:now where job_id=:id and state='PROCESSING'").param("now",at(now)).param("id",id).update();
            jdbc.sql("update pinpop.shared_place_enrichment_attempts set state='UNKNOWN',finished_at=:now where job_id=:id and state in ('RESERVED','DISPATCHED')")
                .param("now",at(now)).param("id",id).update();
            jdbc.sql("""
                update pinpop.shared_place_enrichment_jobs set text_status=case when text_status in ('PENDING','PROCESSING','RETRY_WAIT') then 'FAILED' else text_status end,
                  image_status=case when image_status in ('PENDING','PROCESSING') then 'FAILED' else image_status end,
                  terminal_reason='DEADLINE',terminal_at=:now,processing_token=null,lease_until=null,fence=fence+1 where id=:id
                """).param("now",at(now)).param("id",id).update();
            jdbc.sql("update pinpop.shared_place_enrichment_roots set active_job_id=null,publication_revision=publication_revision+1,retry_after=:retry,updated_at=:now where id=:root and active_job_id=:job")
                .param("retry",at(SharedEnrichmentPolicy.cooldown(Set.of("PENDING","PROCESSING","RETRY_WAIT").contains(job.textStatus())?"FAILED":job.textStatus(),
                    Set.of("PENDING","PROCESSING").contains(job.imageStatus())?"FAILED":job.imageStatus(),now))).param("now",at(now)).param("root",job.rootId()).param("job",id).update();
        }
        for(UUID id:expired)terminal.accept(findJob(id,false).orElseThrow());
        return expired.size();
    }
    public Map<UUID,Material> readBatch(UUID epoch,Collection<UUID> publicIds){
        if(publicIds.isEmpty())return Map.of();if(publicIds.size()>50)throw new IllegalArgumentException("shared batch bound");
        var roots=jdbc.sql("select * from pinpop.shared_place_enrichment_roots where service_data_epoch=:epoch and public_place_id in (:ids) and algorithm_version=:algorithm")
            .param("epoch",epoch).param("ids",publicIds).param("algorithm",SharedEnrichmentPolicy.ALGORITHM).query(this::root).list();
        if(roots.isEmpty())return Map.of();
        var rootIds=roots.stream().map(Root::id).toList();
        var jobs=jdbc.sql("""
            select j.*,r.service_data_epoch,r.public_place_id,r.tuple_digest,r.canonical_name,r.canonical_address,r.address_kind
            from pinpop.shared_place_enrichment_jobs j join pinpop.shared_place_enrichment_roots r on r.id=j.root_id and r.generation=j.generation
            where r.id in (:ids)
            """).param("ids",rootIds).query(this::job).list();
        var graphs=new HashMap<UUID,Graph>();
        jdbc.sql("""
            select s.*,to_jsonb(s)->'field_summaries' optional_field_summaries,to_jsonb(s)->'practical_details' optional_practical_details from pinpop.shared_place_enrichment_snapshots s join pinpop.shared_place_enrichment_roots r on r.current_snapshot_id=s.id and r.incarnation_id=s.incarnation_id
            where r.id in (:ids)
            """).param("ids",rootIds).query((row,n)->{
                graphs.put(row.getObject("root_id",UUID.class),new Graph(NeutralPracticalDetailsJsonCodec.read(NeutralFieldSummaryJsonCodec.read(json.readGraph(row.getString("graph")),row.getString("optional_field_summaries")),row.getString("optional_practical_details")),time(row,"fresh_until"),time(row,"display_until"),time(row,"researched_at"),
                    Arrays.asList((UUID[])row.getArray("source_use_ids").getArray())));return true;
            }).list();
        var assets=new HashMap<UUID,List<Image>>();
        jdbc.sql("""
            select a.*,m.display_order,r.id root from pinpop.shared_place_enrichment_roots r
            %s
            join pinpop.shared_place_image_assets a on a.id=m.image_id and a.run_id=m.run_id
            where r.id in (:ids) and a.state='UPLOADED' order by r.id,m.display_order
            """.formatted(visiblePhotos())).param("ids",rootIds).query((row,n)->{
                assets.computeIfAbsent(row.getObject("root",UUID.class),k->new ArrayList<>()).add(new Image(row.getObject("id",UUID.class),row.getObject("run_id",UUID.class),
                    row.getObject("source_use_id",UUID.class),row.getString("object_key"),row.getString("object_version"),row.getInt("width"),row.getInt("height"),row.getInt("output_bytes"),
                    row.getInt("display_order"),time(row,"cache_collected_at"),time(row,"display_until"),time(row,"retention_until"),time(row,"cache_fresh_until")));return true;
            }).list();
        var components = new HashMap<UUID,Map<String,DisplayComponent>>();
        if (ProgressiveEnrichmentCatalog.available(jdbc)) jdbc.sql("""
            select m.root_id,m.component,j.generation,coalesce(t.graph,s.graph) graph,
                   coalesce(t.field_summaries,s.field_summaries) summaries,
                   coalesce(t.practical_details,s.practical_details) details,
                   coalesce(t.researched_at,s.researched_at) researched_at,
                   coalesce(t.fresh_until,s.fresh_until) fresh_until,
                   coalesce(t.display_until,s.display_until) display_until,
                   coalesce(s.source_use_ids,array_remove(array[t.naver_use,t.web_use],null)) source_use_ids
            from pinpop.shared_place_text_memberships m
            left join pinpop.shared_place_text_publications t on t.job_id=m.job_id and t.stage=m.stage
            left join pinpop.shared_place_enrichment_snapshots s on s.id=m.legacy_snapshot_id
            join pinpop.shared_place_enrichment_jobs j on j.id=coalesce(t.job_id,s.job_id)
            where m.root_id in (:ids)
            """).param("ids",rootIds).query((row,n)-> {
                var graph = NeutralPracticalDetailsJsonCodec.read(
                    NeutralFieldSummaryJsonCodec.read(json.readGraph(row.getString("graph")),row.getString("summaries")),
                    row.getString("details"));
                var component = new Graph(graph,time(row,"fresh_until"),time(row,"display_until"),time(row,"researched_at"),
                    Arrays.asList((UUID[]) row.getArray("source_use_ids").getArray()));
                components.computeIfAbsent(row.getObject("root_id",UUID.class),unused->new HashMap<>())
                    .put(row.getString("component"),new DisplayComponent(component,row.getLong("generation")));
                return true;
            }).list();
        var used=new HashSet<UUID>();graphs.values().forEach(g->used.addAll(g.sourceUses()));assets.values().forEach(as->as.forEach(a->used.add(a.sourceUse())));
        components.values().forEach(values -> values.values().forEach(component -> used.addAll(component.graph().sourceUses())));
        var uses=new HashMap<UUID,SharedEnrichmentPolicy.Use>();
        if(!used.isEmpty())jdbc.sql("select u.id,u.source_profile::text,u.fields,u.purpose,u.used_at,u.display_until,u.revoked_at,to_jsonb(j)->>'execution_profile' as execution_profile from pinpop.shared_place_enrichment_source_uses u join pinpop.shared_place_enrichment_jobs j on j.id=u.job_id where u.id in (:ids)")
            .param("ids",used).query((row,n)->{
                uses.put(row.getObject(1,UUID.class),new SharedEnrichmentPolicy.Use(json.readProfiles("["+row.getString(2)+"]").getFirst(),
                    Set.copyOf(Arrays.asList((String[])row.getArray(3).getArray())),"IMAGE".equals(row.getString(4)),time(row,"used_at"),time(row,"display_until"),row.getObject("revoked_at")!=null,SharedJointExecution.joint(row.getString("execution_profile"))));return true;
            }).list();
        var byRoot=new HashMap<UUID,Job>();jobs.forEach(j->byRoot.put(j.rootId(),j));var result=new LinkedHashMap<UUID,Material>();
        for(var root:roots)result.put(root.publicPlaceId(),new Material(root,byRoot.get(root.id()),graphs.get(root.id()),
            List.copyOf(assets.getOrDefault(root.id(),List.of())),Map.copyOf(uses),
            Map.copyOf(components.getOrDefault(root.id(),Map.of()))));
        return Map.copyOf(result);
    }
    public List<Message> claimMessages(UUID token){
        transaction();
        // Reconcile only never-started v3 jobs. Duplicate delivery remains fenced by the first claim.
        jdbc.sql("""
            update pinpop.shared_place_enrichment_outbox o set published_at=null
            where o.id in (select q.id from pinpop.shared_place_enrichment_outbox q
              join pinpop.shared_place_enrichment_jobs j on j.id=q.job_id
              where (to_jsonb(j)->>'photo_execution_policy')='shared-photo-reliability.v3' and j.processing_deadline is null
                and j.terminal_at is null and q.published_at<clock_timestamp()-interval '5 minutes'
                and q.lease_token is null order by q.published_at limit 5 for update of q skip locked)
            """).update();
        // Five messages bound the 5-second confirm window inside the 30-second claim lease.
        return jdbc.sql("""
            with selected as (
              select o.id from pinpop.shared_place_enrichment_outbox o join pinpop.shared_place_enrichment_jobs j on j.id=o.job_id
              where o.published_at is null and (o.lease_until is null or o.lease_until<=clock_timestamp())
                and j.terminal_at is null and (j.processing_deadline>clock_timestamp() or (to_jsonb(j)->>'photo_execution_policy')='shared-photo-reliability.v3' and j.processing_deadline is null)
              order by o.created_at limit 5 for update of o skip locked
            ), claimed as (
              update pinpop.shared_place_enrichment_outbox o set lease_token=:token,lease_until=clock_timestamp()+interval '30 seconds'
              from selected s where s.id=o.id returning o.id,o.job_id
            ) select c.id,c.job_id,j.requested_at,to_jsonb(j)->>'origin_traceparent' as origin_traceparent from claimed c join pinpop.shared_place_enrichment_jobs j on j.id=c.job_id
            """).param("token",token).query((r,n)->new Message(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,OffsetDateTime.class).toInstant(),r.getString("origin_traceparent"))).list();
    }
    public boolean messagePublished(UUID id,UUID token){
        transaction();
        return jdbc.sql("update pinpop.shared_place_enrichment_outbox set published_at=date_trunc('second',clock_timestamp()),lease_token=null,lease_until=null where id=:id and lease_token=:token and lease_until>clock_timestamp() and published_at is null")
            .param("id",id).param("token",token).update()==1;
    }
    @Override
    public Optional<UUID> beginProgressiveImages(Job job) {
        var run = beginImages(job, true);
        if (run.isEmpty()) return run;
        lockPublicationRoot(job);
        jdbc.sql("""
            insert into pinpop.shared_place_photo_publications(root_id,incarnation_id,publication_job_id,
                image_id,image_run_id,image_job_id,baseline,display_order,normal_resolution)
            select r.id,r.incarnation_id,:job,a.id,a.run_id,a.job_id,true,m.display_order,
                coalesce((select p.normal_resolution from pinpop.shared_place_photo_publications p
                    where p.root_id=r.id and p.image_id=a.id and not p.baseline),least(a.width,a.height)>=320)
            from pinpop.shared_place_enrichment_roots r
            %s
            join pinpop.shared_place_image_assets a on a.id=m.image_id and a.run_id=m.run_id
            where r.id=:root and a.state='UPLOADED'
            """.formatted(ProgressiveEnrichmentCatalog.VISIBLE_PHOTOS))
            .param("job",job.id()).param("root",job.rootId()).update();
        return run;
    }

    @Override
    public boolean alreadyDisplayable(Job job, String hash, List<SharedEnrichmentSourceProfile> current) {
        return baselineDisplayable(job,hash,current);
    }

    @Override
    public boolean hasDisplayableNormal(Job job,List<SharedEnrichmentSourceProfile> current) {
        return baselineDisplayable(job,null,current);
    }

    private boolean baselineDisplayable(Job job,String hash,List<SharedEnrichmentSourceProfile> current) {
        var sources=jdbc.sql("""
            select a.source_use_id from pinpop.shared_place_photo_publications p
            join pinpop.shared_place_image_assets a on a.id=p.image_id and a.run_id=p.image_run_id
            where p.publication_job_id=:job and p.root_id=:root and p.baseline
              and (case when cast(:hash as text) is null then p.normal_resolution else a.content_hash=:hash end)
              and a.state='UPLOADED' and (a.display_until is null or a.display_until>clock_timestamp())
            """).param("job",job.id()).param("root",job.rootId()).param("hash",hash,java.sql.Types.VARCHAR).query(UUID.class).list();
        Instant now=now();
        var state=new JdbcSharedUsePolicyState(jdbc).read();
        return state.active()!=null && state.pending()==null && sources.stream().anyMatch(id->
            usesCurrent(List.of(id),current,now) && usesCurrent(List.of(id),state.active().sources(),now));
    }

    private record DisplayAsset(ProgressivePhotoMembership.Image photo, UUID run, UUID job) {}

    @Override
    public void publishProgressiveImages(Job job, UUID run, List<UUID> ids, boolean normal,
            List<SharedEnrichmentSourceProfile> current) {
        transaction();
        findJob(job.id(),true);
        if (!owns(job) || !progressive(job)) throw new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.Interrupted();
        lockPublicationRoot(job);
        Instant now=now();
        var policy=new JdbcSharedUsePolicyState(jdbc).read();
        if(policy.active()==null || policy.pending()!=null) throw new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.Interrupted();

        var previous=jdbc.sql("""
            select a.id,a.run_id,a.job_id,a.content_hash,a.source_use_id,p.normal_resolution
            from pinpop.shared_place_photo_publications p
            join pinpop.shared_place_image_assets a on a.id=p.image_id and a.run_id=p.image_run_id
            where p.root_id=:root and p.baseline and p.publication_job_id=:job
              and a.state='UPLOADED' and (a.display_until is null or a.display_until>:now)
            order by p.display_order for update of a
            """).param("root",job.rootId()).param("job",job.id()).param("now",at(now))
            .query(this::displayAsset).list();
        var uploaded=jdbc.sql("""
            select a.id,a.run_id,a.job_id,a.content_hash,a.source_use_id,:normal normal_resolution
            from pinpop.shared_place_image_assets a join pinpop.shared_place_image_runs r on r.id=a.run_id
            where a.id in (:ids) and a.job_id=:job and r.id=:run and r.fence=:fence and r.state='PROCESSING'
              and a.state='UPLOADED' and (a.display_until is null or a.display_until>:now)
            order by array_position(cast(:ordered as uuid[]),a.id)
            """).param("normal",normal).param("ids",ids).param("ordered","{"+String.join(",", ids.stream().map(UUID::toString).toList())+"}")
            .param("job",job.id()).param("run",run).param("fence",job.fence()).param("now",at(now))
            .query(this::displayAsset).list();
        var all=new HashMap<UUID,DisplayAsset>();
        previous.forEach(value->all.put(value.photo().id(),value));
        uploaded.forEach(value->all.put(value.photo().id(),value));
        var authorized=all.values().stream().map(value->value.photo().sourceUseId()).distinct().toList();
        var allowed=displayableUses(authorized,current,now);
        var effective=displayableUses(authorized,policy.active().sources(),now);
        java.util.function.Predicate<DisplayAsset> visible=value->
            Boolean.TRUE.equals(allowed.get(value.photo().sourceUseId()))
                && Boolean.TRUE.equals(effective.get(value.photo().sourceUseId()));
        var sourceInfo=new HashMap<UUID,SharedEnrichmentSourceProfile>();
        if (!authorized.isEmpty()) jdbc.sql("""
            select id,source_profile::text from pinpop.shared_place_enrichment_source_uses where id in (:ids)
            """).param("ids",authorized).query((row,n)->{
                sourceInfo.put(row.getObject(1,UUID.class),json.readProfiles("["+row.getString(2)+"]").getFirst());
                return true;
            }).list();
        var selected=ProgressivePhotoMembership.choose(previous.stream().filter(visible).map(DisplayAsset::photo).toList(),
            uploaded.stream().filter(visible).map(DisplayAsset::photo).toList(),
            (left,right)->combineImages(sourceInfo.get(left),sourceInfo.get(right),current,policy.active().sources()));
        List<UUID> before=currentPhotoIds(job.rootId());
        var after=selected.stream().map(ProgressivePhotoMembership.Image::id).toList();
        if (before.equals(after) || selected.isEmpty()) return;

        jdbc.sql("delete from pinpop.shared_place_photo_publications where root_id=:root and not baseline")
            .param("root",job.rootId()).update();
        for (int order=0;order<selected.size();order++) {
            var photo=selected.get(order);
            var asset=all.get(photo.id());
            jdbc.sql("""
                insert into pinpop.shared_place_photo_publications(root_id,incarnation_id,publication_job_id,image_id,
                    image_run_id,image_job_id,baseline,display_order,normal_resolution)
                values(:root,:incarnation,:job,:asset,:run,:asset_job,false,:ordinal,:normal)
                """).param("root",job.rootId()).param("incarnation",job.incarnation()).param("job",job.id())
                .param("asset",photo.id()).param("run",asset.run()).param("asset_job",asset.job())
                .param("ordinal",order).param("normal",photo.normalResolution()).update();
        }
        Instant collected=anchor(job,now);
        jdbc.sql("""
            update pinpop.shared_place_image_assets set cache_collected_at=:collected,cache_fresh_until=:fresh
            where id in (:ids) and job_id=:job and cache_collected_at is null
            """).param("collected",at(collected)).param("fresh",at(collected.plus(SharedEnrichmentPolicy.FRESHNESS)))
            .param("ids",after).param("job",job.id()).update();
        jdbc.sql("""
            update pinpop.shared_place_enrichment_cleanup c set due_at=a.retention_until
            from pinpop.shared_place_image_assets a where a.id=c.image_id and a.id in (:ids) and c.completed_at is null
            """).param("ids",after).update();
        retirePhotos(before.stream().filter(id->!after.contains(id)).toList(),now);
        jdbc.sql("update pinpop.shared_place_enrichment_roots set current_image_run_id=null where id=:root")
            .param("root",job.rootId()).update();
        advancePublication(job,now);
    }

    private static boolean combineImages(SharedEnrichmentSourceProfile a, SharedEnrichmentSourceProfile b,
            List<SharedEnrichmentSourceProfile> configured, List<SharedEnrichmentSourceProfile> applied) {
        if (a.source()==b.source()) return true;
        var capability=EnrichmentSourceProfile.Capability.COMBINE_SOURCES;
        return a.capabilities().contains(capability) && b.capabilities().contains(capability)
            && configured.stream().filter(p->p.source()==a.source() || p.source()==b.source()).allMatch(p->p.capabilities().contains(capability))
            && applied.stream().filter(p->p.source()==a.source() || p.source()==b.source()).allMatch(p->p.capabilities().contains(capability));
    }

    private DisplayAsset displayAsset(ResultSet row,int index) throws SQLException {
        return new DisplayAsset(new ProgressivePhotoMembership.Image(row.getObject("id",UUID.class),
            row.getString("content_hash"),row.getBoolean("normal_resolution"),row.getObject("source_use_id",UUID.class)),
            row.getObject("run_id",UUID.class),row.getObject("job_id",UUID.class));
    }

    private List<UUID> currentPhotoIds(UUID root) {
        return jdbc.sql("""
            select m.image_id from pinpop.shared_place_enrichment_roots r %s
            where r.id=:root order by m.display_order
            """.formatted(visiblePhotos())).param("root",root).query(UUID.class).list();
    }

    private void retirePhotos(List<UUID> images,Instant now) {
        if (!images.isEmpty()) jdbc.sql("""
            update pinpop.shared_place_enrichment_cleanup set due_at=least(due_at,:retire)
            where image_id in (:ids) and completed_at is null
            """).param("retire",at(now.plusSeconds(7*86400))).param("ids",images).update();
    }

    @Override
    public int finishProgressiveImages(Job job, UUID run) {
        transaction();
        findJob(job.id(),true);
        if(!owns(job)) return -1;
        lockPublicationRoot(job);
        int published = jdbc.sql("""
            select count(*) from pinpop.shared_place_photo_publications
            where root_id=:root and publication_job_id=:job and image_run_id=:run and not baseline
            """).param("root",job.rootId()).param("job",job.id()).param("run",run).query(Integer.class).single();
        int changed=jdbc.sql("""
            update pinpop.shared_place_image_runs set state=:state,terminal_at=:now
            where id=:run and job_id=:job and fence=:fence and state='PROCESSING'
            """).param("state",published==0?"EMPTY":"READY").param("now",at(now()))
            .param("run",run).param("job",job.id()).param("fence",job.fence()).update();
        clearPhotoBaseline(job);
        return changed==1 ? published : -1;
    }

    private void clearPhotoBaseline(Job job) {
        if (ProgressiveEnrichmentCatalog.available(jdbc)) jdbc.sql("""
            delete from pinpop.shared_place_photo_publications where root_id=:root and publication_job_id=:job and baseline
            """).param("root",job.rootId()).param("job",job.id()).update();
    }

    public Optional<UUID> beginImages(Job job){
        return beginImages(job, false);
    }

    private Optional<UUID> beginImages(Job job, boolean progressive){
        transaction();var current=findJob(job.id(),true).orElse(null);
        if(current==null||!owns(job)||!current.imageStatus().equals("PENDING")
                || (progressive ? !progressive(job) : Set.of("PENDING","PROCESSING","RETRY_WAIT").contains(current.textStatus())))return Optional.empty();
        UUID run=UUID.randomUUID();Instant now=now();
        jdbc.sql("insert into pinpop.shared_place_image_runs(id,job_id,root_id,incarnation_id,fence,state,created_at) values(:run,:job,:root,:incarnation,:fence,'PROCESSING',:now)")
            .param("run",run).param("job",job.id()).param("root",job.rootId()).param("incarnation",job.incarnation()).param("fence",job.fence()).param("now",at(now)).update();
        jdbc.sql("update pinpop.shared_place_enrichment_jobs set image_status='PROCESSING' where id=:job").param("job",job.id()).update();
        jdbc.sql("update pinpop.shared_place_enrichment_roots set publication_revision=publication_revision+1,updated_at=:now where id=:root and active_job_id=:job")
            .param("now",at(now)).param("root",job.rootId()).param("job",job.id()).update();return Optional.of(run);
    }
    public boolean reserveImage(Job job,Asset asset){
        transaction();findJob(job.id(),true);if(!owns(job))return false;
        if(asset.id().version()!=4||asset.bytes()<12||asset.bytes()>1048576||asset.width()<1||asset.height()<1||asset.width()>1280||asset.height()>1280||
            asset.hash()==null||!asset.hash().matches("[0-9a-f]{64}")||asset.pageDigest()==null||!asset.pageDigest().matches("[0-9a-f]{64}"))throw new IllegalArgumentException("invalid shared asset");
        boolean run=jdbc.sql("select exists(select 1 from pinpop.shared_place_image_runs where id=:run and job_id=:job and fence=:fence and state='PROCESSING')")
            .param("run",asset.runId()).param("job",job.id()).param("fence",job.fence()).query(Boolean.class).single();
        if(!run)return false;
        Instant now=now();var use=new SharedEnrichmentPolicy.Use(asset.source(),Set.of("photoCandidates"),true,now,asset.source().images().displayUntil(now),false);
        if(!asset.source().permits(use.fields(),true,now)||!authoritative(List.of(use),now))return false;
        UUID source=sourceUse(job,use,now);String key="shared-place-images/v1/"+asset.id()+".webp";
        jdbc.sql("""
            insert into pinpop.shared_place_image_assets(id,job_id,run_id,source_use_id,object_key,content_hash,source_origin,page_digest,width,height,output_bytes,state,created_at,display_until,retention_until)
            values(:id,:job,:run,:use,:key,:hash,:origin,:page,:width,:height,:bytes,'RESERVED',:now,:display,:retention)
            """).param("id",asset.id()).param("job",job.id()).param("run",asset.runId()).param("use",source).param("key",key).param("hash",asset.hash())
            .param("origin",asset.origin()).param("page",asset.pageDigest()).param("width",asset.width()).param("height",asset.height()).param("bytes",asset.bytes())
            .param("now",at(now)).param("display",at(asset.source().images().displayUntil(now))).param("retention",at(asset.source().images().retentionLimit().deadline(now))).update();
        Instant due=SharedEnrichmentSourceProfile.min(now.plusSeconds(7*86400),asset.source().images().retentionLimit().deadline(now));
        jdbc.sql("insert into pinpop.shared_place_enrichment_cleanup(id,image_id,object_key,due_at) values(:id,:image,:key,:due)")
            .param("id",UUID.randomUUID()).param("image",asset.id()).param("key",key).param("due",at(due)).update();return true;
    }
    public boolean imageUploaded(Job job,UUID id,String version){
        transaction();findJob(job.id(),true);if(!owns(job))return false;
        return jdbc.sql("update pinpop.shared_place_image_assets set state='UPLOADED',object_version=:version where id=:id and job_id=:job and state='RESERVED'")
            .param("version",version).param("id",id).param("job",job.id()).update()==1;
    }
    public boolean publishImages(Job job,UUID run,List<UUID> ids,List<SharedEnrichmentSourceProfile> current){
        return publishImagesObserved(job,run,ids,current).saved();
    }
    public com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Publication publishImagesObserved(
            Job job,UUID run,List<UUID> ids,List<SharedEnrichmentSourceProfile> current){
        var notPublished=new com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Publication(false,null);
        transaction();findJob(job.id(),true);if(!owns(job)||ids.isEmpty()||ids.size()>3||new HashSet<>(ids).size()!=ids.size())return notPublished;
        Instant now=now();
        var sources=jdbc.sql("select source_use_id from pinpop.shared_place_image_assets where id in (:ids) and job_id=:job and run_id=:run and state='UPLOADED' and (display_until is null or display_until>:now)")
            .param("ids",ids).param("job",job.id()).param("run",run).param("now",at(now)).query(UUID.class).list();
        if(sources.size()!=ids.size()||!usesCurrent(sources,current,now))return notPublished;
        var state=new JdbcSharedUsePolicyState(jdbc).read();if(state.active()==null||state.pending()!=null||!usesCurrent(sources,state.active().sources(),now))return notPublished;
        if(jdbc.sql("update pinpop.shared_place_image_runs set state='READY',terminal_at=:now where id=:run and job_id=:job and fence=:fence and state='PROCESSING'")
            .param("now",at(now)).param("run",run).param("job",job.id()).param("fence",job.fence()).update()!=1)return notPublished;
        Instant anchor=anchor(job,now);
        jdbc.sql("update pinpop.shared_place_image_assets set cache_collected_at=:anchor,cache_fresh_until=:fresh where id in (:ids) and cache_collected_at is null").param("anchor",at(anchor)).param("fresh",at(anchor.plus(SharedEnrichmentPolicy.FRESHNESS))).param("ids",ids).update();
        for(int i=0;i<ids.size();i++)jdbc.sql("insert into pinpop.shared_place_image_memberships(run_id,image_id,display_order) values(:run,:image,:order)")
            .param("run",run).param("image",ids.get(i)).param("order",i).update();
        jdbc.sql("""
            update pinpop.shared_place_enrichment_cleanup c set due_at=least(c.due_at,:replacement)
            from pinpop.shared_place_image_assets a join pinpop.shared_place_enrichment_roots r on r.current_image_run_id=a.run_id
            where r.id=:root and c.image_id=a.id and c.completed_at is null
            """).param("replacement",at(now.plusSeconds(7*86400))).param("root",job.rootId()).update();
        // Current assets remain until their real source retention boundary.
        jdbc.sql("update pinpop.shared_place_enrichment_cleanup c set due_at=a.retention_until from pinpop.shared_place_image_assets a where a.id=c.image_id and a.id in (:ids)")
            .param("ids",ids).update();
        if (ProgressiveEnrichmentCatalog.available(jdbc)) {
            retirePhotos(currentPhotoIds(job.rootId()),now);
            jdbc.sql("delete from pinpop.shared_place_photo_publications where root_id=:root")
                .param("root",job.rootId()).update();
        }
        int published=jdbc.sql("update pinpop.shared_place_enrichment_roots set current_image_run_id=:run,publication_revision=publication_revision+1,updated_at=:now where id=:root and active_job_id=:job and incarnation_id=:incarnation")
            .param("run",run).param("now",at(now)).param("root",job.rootId()).param("job",job.id()).param("incarnation",job.incarnation()).update();
        if(published!=1)throw new IllegalStateException("image publication fence lost");
        return new com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Publication(true,now);
    }
    public void abandonImages(Job job,UUID run,String state){
        transaction();findJob(job.id(),true);
        if(!owns(job)||!Set.of("EMPTY","FAILED","SKIPPED").contains(state))return;
        clearPhotoBaseline(job);
        jdbc.sql("update pinpop.shared_place_image_runs set state=:state,terminal_at=:now where id=:run and job_id=:job and fence=:fence and state='PROCESSING'")
            .param("state",state).param("now",at(now())).param("run",run).param("job",job.id()).param("fence",job.fence()).update();
    }
    // Older supported local schemas have no telemetry column. Never attempt a failing INSERT
    // and retry inside the business transaction. Deployments still migrate before app rollout.
    private Boolean traceOriginColumn;
    private synchronized String persistableOrigin(String captured) {
        if (captured == null) return null;
        if (traceOriginColumn == null) {
            traceOriginColumn = jdbc.sql("""
                select exists(select 1 from pg_catalog.pg_attribute
                  where attrelid = 'pinpop.shared_place_enrichment_jobs'::regclass
                    and attname = 'origin_traceparent' and attnum > 0 and not attisdropped)
                """).query(Boolean.class).single();
        }
        return traceOriginColumn ? captured : null;
    }
}
