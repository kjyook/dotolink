package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;

import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeidentity.application.port.in.PlaceRightsProfile;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Real V30, runtime role, snapshot FK, encryption and production reader; no provider calls. */
class NaverExtractionJobPublicationTimeIntegrationTest {
    private static final UUID OWNER=UUID.fromString("ec5743db-4a57-4ae4-8d2f-8e536d9cd2ec");
    private static final UUID EPOCH=UUID.fromString("e885b17c-ad8c-41c4-b07b-4e064de08ea4");
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final byte[] PAYLOAD="{\"schemaVersion\":\"naver-source-durable.v2\",\"fixture\":\"publication-time\"}".getBytes(StandardCharsets.UTF_8);
    private static MapVisitPostgresFixture db;
    private static ExtractionDataCipher cipher;
    private static ExtractionDigestKeys keys;
    private PlaceRightsProfile profile;
    private NeutralPlaceAccessService access;
    private NaverResultAuthority authority;

    @BeforeAll static void start() throws Exception {
        db=new MapVisitPostgresFixture(30);
        byte[] key=new byte[32];Arrays.fill(key,(byte)41);
        cipher=new AesGcmExtractionDataCipher(Map.of("publication-test",key),"publication-test",new SecureRandom());
        keys=new InMemoryExtractionDigestKeys(Map.of("digest-test",key),"digest-test");
    }
    @AfterAll static void stop(){if(db!=null)db.close();}
    @BeforeEach void reset() throws Exception {
        db.reset(OWNER);
        db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1,producer_enabled=true where singleton")
            .param("epoch",EPOCH).update();
        Instant now=databaseNow();setRights(now.plusSeconds(3600),now.plusSeconds(3600));
        access=new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(new JdbcTemplate(db.runtimeData)),
            ()->Map.of(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,new NeutralPlaceAccessService.Configuration(profile,"fixture-account","fixture-app")),
            ()->true,Clock.systemUTC());
        // Exercise the unchanged production authority bridge without widening its visibility.
        var beans=new StaticListableBeanFactory();beans.addBean("access",access);
        var factory=Class.forName("com.pinpop.extractionjob.bootstrap.NaverExtractionAuthorityFactory")
            .getDeclaredMethod("create",ObjectProvider.class);
        factory.setAccessible(true);
        authority=(NaverResultAuthority)factory.invoke(null,beans.getBeanProvider(NeutralPlaceAccessUseCase.class));
    }

    @Test void futureObservationPublishesWithoutChangingOriginalTimeOrActualCompletionTime() throws Exception {
        var lease=processing();Instant observed=databaseNow().plusSeconds(30).plusNanos(999);
        var prepared=completion(observed,1);
        assertThat(observed).isAfter(databaseNow());
        assertThat(worker(true).complete(lease,prepared)).isTrue();
        Instant canonical=observed.truncatedTo(ChronoUnit.MICROS);
        assertThat(resultTime(lease,"created_at")).isEqualTo(canonical);
        assertThat(resultTime(lease,"original_observed_at")).isEqualTo(canonical);
        assertThat(resultTime(lease,"expires_at")).isEqualTo(lease.expiresAt());
        Instant completed=jobTime(lease,"completed_at");
        assertThat(completed).isBefore(canonical).isEqualTo(jobTime(lease,"updated_at"));
        assertThat(db.admin.sql("select created_at from pinpop.place_observation_rights").query(OffsetDateTime.class).single().toInstant()).isEqualTo(completed);
        assertThat(db.admin.sql("select occurred_at from pinpop.extraction_job_notifications where job_id=:job and kind='READY'")
            .param("job",lease.jobId()).query(OffsetDateTime.class).single().toInstant()).isEqualTo(completed);
        assertRoundTrip(lease,prepared,canonical);
    }

    @Test void pastObservationAndReferenceNullKeepActualDatabasePublication() throws Exception {
        var pastLease=processing();var past=databaseNow().minusSeconds(5).plusNanos(999);
        var prepared=completion(past,1);
        assertThat(worker(true).complete(pastLease,prepared)).isTrue();
        assertThat(resultTime(pastLease,"created_at")).isEqualTo(jobTime(pastLease,"completed_at")).isAfter(past);
        assertRoundTrip(pastLease,prepared,past.truncatedTo(ChronoUnit.MICROS));
        var nullLease=processing();var withoutReference=completion(null,1);
        assertThat(worker(true).complete(nullLease,withoutReference)).isTrue();
        Instant completed=jobTime(nullLease,"completed_at");
        assertThat(resultTime(nullLease,"created_at")).isEqualTo(completed);
        assertThat(resultTime(nullLease,"original_observed_at")).isEqualTo(completed);
        assertRoundTrip(nullLease,withoutReference,completed);
    }

    @Test void emptyResultAlsoPreservesFutureSnapshotWithoutIssuingReadyNotification() throws Exception {
        var lease=processing();var prepared=completion(databaseNow().plusSeconds(30),0);
        assertThat(worker(true).complete(lease,prepared)).isTrue();
        assertThat(status(lease)).isEqualTo("NO_CANDIDATE");
        assertThat(resultTime(lease,"created_at")).isEqualTo(prepared.snapshotIdentity().providerSnapshotObservedAt());
        assertRoundTrip(lease,prepared,prepared.snapshotIdentity().providerSnapshotObservedAt());
        assertThat(readyNotifications(lease)).isZero();
        assertThat(db.count("place_observation_rights")).isOne();
    }

    @ParameterizedTest @ValueSource(longs={-1,0,1})
    void maximumUsesMicrosecondOrderingWithoutChangingEitherInput(long observedOffset) {
        Instant database=Instant.parse("2026-10-18T00:00:00Z"),observed=database.plus(observedOffset,ChronoUnit.MICROS);
        Instant upper=database.plusSeconds(60);
        var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","fixture","a".repeat(64),List.of("name"),upper,upper);
        assertThat(JdbcExtractionJobWorkerStore.naverPublicationTime(database,observed,upper,upper,List.of(right)))
            .isEqualTo(observedOffset>0?observed:database);
    }

    @ParameterizedTest @CsvSource({
        "DEADLINE,-1,true","DEADLINE,0,false","DEADLINE,1,false",
        "EXPIRY,-1,true","EXPIRY,0,false","EXPIRY,1,false",
        "VALID,-1,true","VALID,0,false","VALID,1,false",
        "RETENTION,-1,true","RETENTION,0,false","RETENTION,1,false"})
    void everyIndependentUpperBoundIsStrict(String bound,long publicationOffset,boolean accepted) {
        Instant upper=Instant.parse("2026-10-18T00:01:00Z"),database=upper.minusSeconds(30);
        Instant observed=upper.plus(publicationOffset,ChronoUnit.MICROS),later=upper.plusSeconds(60);
        var broad=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","broad","a".repeat(64),List.of("name"),later,later);
        var narrow=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","narrow","b".repeat(64),List.of("name"),
            bound.equals("VALID")?upper:later,bound.equals("RETENTION")?upper:later);
        Instant actual=JdbcExtractionJobWorkerStore.naverPublicationTime(database,observed,
            bound.equals("DEADLINE")?upper:later,bound.equals("EXPIRY")?upper:later,List.of(broad,narrow));
        if(accepted)assertThat(actual).isEqualTo(observed);else assertThat(actual).isNull();
    }

    @ParameterizedTest @CsvSource({"VALID,-1","VALID,0","VALID,1","RETENTION,-1","RETENTION,0","RETENTION,1"})
    void actualRightsBoundaryAcceptsOnlyBeforePublicationAndNeverPartiallyWrites(String bound,long offset) throws Exception {
        var lease=processing();Instant upper=databaseNow().plusSeconds(30),later=upper.plusSeconds(60);
        setRights(bound.equals("VALID")?upper:later,bound.equals("RETENTION")?upper:later);
        var prepared=completion(upper.plus(offset,ChronoUnit.MICROS),1);
        assertThat(worker(true).complete(lease,prepared)).isEqualTo(offset<0);
        if(offset<0)assertRoundTrip(lease,prepared,prepared.snapshotIdentity().providerSnapshotObservedAt());
        else assertNoPublication(lease);
    }

    @ParameterizedTest @ValueSource(longs={-1,0,1})
    void actualLeaseDeadlineIsNotExtendedByLogicalPublication(long offset) throws Exception {
        var lease=processing();Instant upper=jobTime(lease,"lease_until");
        var prepared=completion(upper.plus(offset,ChronoUnit.MICROS),1);
        assertThat(worker(true).complete(lease,prepared)).isEqualTo(offset<0);
        if(offset<0)assertRoundTrip(lease,prepared,prepared.snapshotIdentity().providerSnapshotObservedAt());
        else assertNoPublication(lease);
    }

    @ParameterizedTest @ValueSource(strings={"OWNER","EPOCH","FENCE","STORAGE_AUTHORIZATION"})
    void existingPublicationAuthorityStillRejectsWithoutWrites(String rejectedAuthority) throws Exception {
        var lease=processing();var prepared=completion(databaseNow().plusSeconds(30),1);
        var selected=lease;
        switch(rejectedAuthority) {
            case "OWNER" -> selected=new ExtractionJobWorkerStore.Lease(lease.jobId(),UUID.randomUUID(),lease.normalizedUrl(),
                lease.processingFence(),lease.leaseToken(),lease.processingDeadlineAt(),lease.expiresAt(),lease.resultProfile(),lease.acceptedAt(),lease.claimedAt(),lease.dataEpoch());
            case "EPOCH" -> db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();
            case "FENCE" -> db.admin.sql("update pinpop.extraction_jobs set processing_fence=processing_fence+1 where id=:job").param("job",lease.jobId()).update();
            case "STORAGE_AUTHORIZATION" -> { }
            default -> throw new IllegalArgumentException();
        }
        assertThat(worker(!rejectedAuthority.equals("STORAGE_AUTHORIZATION")).complete(selected,prepared)).isFalse();
        assertNoPublication(lease);
    }

    @Test void revokedReadyResultCannotBeRepublishedOrCreateAdditionalRows() throws Exception {
        var lease=processing();var prepared=completion(databaseNow().plusSeconds(30),1);
        assertThat(worker(true).complete(lease,prepared)).isTrue();
        Instant published=resultTime(lease,"created_at"),completed=jobTime(lease,"completed_at");
        var durableBefore=publicationRows();
        db.admin.sql("update pinpop.extraction_jobs set retention_revoked_at=clock_timestamp(),notification_revision=3,revision=revision+1,updated_at=clock_timestamp() where id=:job")
            .param("job",lease.jobId()).update();
        assertThat(worker(true).complete(lease,prepared)).isFalse();
        assertThat(db.count("extraction_job_results")).isOne();
        assertThat(db.count("place_observation_rights")).isOne();
        assertThat(readyNotifications(lease)).isOne();
        assertThat(resultTime(lease,"created_at")).isEqualTo(published);
        assertThat(jobTime(lease,"completed_at")).isEqualTo(completed);
        assertThat(publicationRows()).isEqualTo(durableBefore);
        assertThat(load(lease)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_FAILED));
    }

    @Test void originalDatabaseConstraintAndReaderBindingsRemainEnforced() throws Exception {
        var lease=processing();var prepared=completion(databaseNow().plusSeconds(30),1);
        assertThat(worker(true).complete(lease,prepared)).isTrue();
        Throwable rejected=catchThrowable(()->db.admin.sql("update pinpop.extraction_job_results set created_at=original_observed_at-interval '1 microsecond' where job_id=:job")
            .param("job",lease.jobId()).update());
        assertThat(rejected).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        Throwable root=rejected;while(root.getCause()!=null)root=root.getCause();
        var sql=(java.sql.SQLException)root;
        assertThat(sql.getSQLState()).isEqualTo("23514");
        assertThat(sql.getMessage()).contains("extraction_job_results_time_check");
        assertThat(resultTime(lease,"created_at")).isEqualTo(prepared.snapshotIdentity().providerSnapshotObservedAt());
        UUID snapshot=prepared.snapshotIdentity().snapshotId();byte[] digest=prepared.snapshotIdentity().extractionOutputSha256();
        byte[] changed=digest.clone();changed[0]^=1;
        db.admin.sql("update pinpop.source_context_snapshots set extraction_output_sha256=:digest where id=:id").param("digest",changed).param("id",snapshot).update();
        assertThat(load(lease)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROJECTION_INVALID));
        db.admin.sql("update pinpop.source_context_snapshots set extraction_output_sha256=:digest where id=:id").param("digest",digest).param("id",snapshot).update();
        db.admin.sql("update pinpop.extraction_job_results set original_observed_at=original_observed_at-interval '1 microsecond' where job_id=:job").param("job",lease.jobId()).update();
        assertThat(load(lease)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROJECTION_INVALID));
    }

    @Test void actualDatabaseDeadlineBeforeCommitRollsBackResultRightsAndReadyNotification() throws Exception {
        var lease=processing();var prepared=completion(databaseNow().minusSeconds(1),1);
        java.util.concurrent.CompletableFuture<Boolean> pending;
        try(var held=db.runtimeData.getConnection()) {
            held.setAutoCommit(false);
            try(var statement=held.prepareStatement("select job_id from pinpop.extraction_job_notifications where job_id=? for update")) {
                statement.setObject(1,lease.jobId());statement.executeQuery().close();
            }
            db.admin.sql("update pinpop.extraction_jobs set lease_until=clock_timestamp()+interval '2 seconds' where id=:job").param("job",lease.jobId()).update();
            Instant deadline=jobTime(lease,"lease_until");
            pending=java.util.concurrent.CompletableFuture.supplyAsync(()->worker(true).complete(lease,prepared));
            try {
                await(()->db.admin.sql("select count(*) from pg_stat_activity where usename='pinpop_auth_runtime' and wait_event_type='Lock' and query like 'update pinpop.extraction_job_notifications%'")
                    .query(Long.class).single()>0);
                await(()->!databaseNow().isBefore(deadline));
            } finally {held.rollback();}
            assertThatThrownBy(()->pending.get(5,java.util.concurrent.TimeUnit.SECONDS)).hasRootCauseMessage("result publication deadline elapsed");
        }
        assertNoPublication(lease);
    }

    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while(!condition.getAsBoolean()) {
            if(System.nanoTime()>=until)throw new AssertionError("owned database condition was not observed");
            Thread.sleep(10);
        }
    }
    private String status(ExtractionJobWorkerStore.Lease lease){return db.admin.sql("select status from pinpop.extraction_jobs where id=:job").param("job",lease.jobId()).query(String.class).single();}
    private long readyNotifications(ExtractionJobWorkerStore.Lease lease){return db.admin.sql("select count(*) from pinpop.extraction_job_notifications where job_id=:job and kind='READY'").param("job",lease.jobId()).query(Long.class).single();}
    private List<List<String>> publicationRows() {
        return List.of(db.admin.sql("select to_jsonb(r)::text from pinpop.extraction_job_results r order by job_id").query(String.class).list(),
            db.admin.sql("select to_jsonb(r)::text from pinpop.place_observation_rights r order by id").query(String.class).list(),
            db.admin.sql("select to_jsonb(r)::text from pinpop.extraction_job_notifications r order by job_id").query(String.class).list());
    }
    private void assertNoPublication(ExtractionJobWorkerStore.Lease lease) {
        assertThat(status(lease)).isEqualTo("PROCESSING");
        assertThat(db.count("extraction_job_results")).isZero();
        assertThat(db.count("place_observation_rights")).isZero();
        assertThat(readyNotifications(lease)).isZero();
        assertThat(db.count("extraction_job_push_deliveries")).isZero();
    }

    private void setRights(Instant valid,Instant retention) {
        profile=new PlaceRightsProfile(NeutralPlaceContracts.Source.NAVER_LOCAL,"publication-fixture","fixture-account","fixture-app",
            "synthetic-fixture","a".repeat(64),EnumSet.allOf(NeutralPlaceContracts.Capability.class),List.of("name"),
            databaseNow().minusSeconds(60),valid,retention,"fixture-delete",false,false);
    }
    private ExtractionJobWorkerStore.Right right() {
        var bound=access.bind(OWNER,EPOCH,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name"));
        return new ExtractionJobWorkerStore.Right(bound.source().name(),bound.rightsProfileId(),bound.rightsProfileDigest(),
            bound.effectiveFieldAllowlist(),bound.validUntil(),bound.retentionDeadline());
    }
    private ExtractionJobWorkerStore.Completion completion(Instant observed,int candidates) throws Exception {
        ExtractionJobWorkerStore.SnapshotIdentity reference=observed==null?null:snapshot(observed,candidates);
        var data=new ExtractionJobWorkerStore.NaverData(EPOCH,PAYLOAD,candidates,false,List.of(right()));
        return new ExtractionJobWorkerStore.Completion(candidates>0?ExtractionJobWorkerStore.Outcome.READY:ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,
            false,null,reference,null,data,null);
    }
    private ExtractionJobWorkerStore.SnapshotIdentity snapshot(Instant observed,int candidates) throws Exception {
        UUID id=UUID.randomUUID();byte[] digest=MessageDigest.getInstance("SHA-256").digest(id.toString().getBytes(StandardCharsets.UTF_8));
        String context="{\"status\":\"SUCCEEDED\",\"reasonCode\":null,\"retryable\":false,\"warningCodes\":[],\"counts\":{\"rawPlaceItemCount\":"+candidates+",\"namedPlaceCount\":"+candidates+",\"duplicatePlaceCount\":0,\"evidenceMismatchFieldCount\":0}}";
        db.admin.sql("""
            insert into pinpop.source_context_snapshots(id,source_content_sha256,extraction_contract_sha256,extraction_output_sha256,
                schema_version,model_id,profile_version,policy_version,prompt_sha256,schema_sha256,mapper_contract_version,
                context_extraction,collection_context,source_presentation,shared_place_claims,recorded_at)
            values(:id,:digest,:digest,:digest,'source-context-snapshot.v1','fixture','fixture','fixture',:digest,:digest,'fixture',
                cast(:context as jsonb),
                '{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}'::jsonb,
                '{"status":"NOT_STATED","title":{"value":null,"evidenceRefs":[]},"tags":[]}'::jsonb,'[]'::jsonb,clock_timestamp())
            """).param("id",id).param("digest",digest).param("context",context).update();
        return new ExtractionJobWorkerStore.SnapshotIdentity(id,digest,digest,digest,observed);
    }
    private JdbcExtractionJobWorkerStore worker(boolean retentionAuthorized) {
        return new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JSON,retentionAuthorized)
            .withNaverAuthority(authority).withNaverBudget(()->true);
    }
    private ExtractionJobResultStore.Load load(ExtractionJobWorkerStore.Lease lease) {
        return new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority).loadV3(OWNER,lease.jobId(),EPOCH);
    }
    private void assertRoundTrip(ExtractionJobWorkerStore.Lease lease,ExtractionJobWorkerStore.Completion prepared,Instant observed) {
        var stored=(ExtractionJobResultStore.StoredNaver)load(lease);
        assertThat(stored.naver().payload()).containsExactly(PAYLOAD);
        assertThat(stored.naver().rightsBindings()).isEqualTo(prepared.naver().rightsBindings());
        assertThat(stored.expiresAt()).isEqualTo(lease.expiresAt());
        if(prepared.snapshotIdentity()==null)assertThat(stored.snapshotReference()).isNull();
        else {
            assertThat(stored.snapshotReference().providerSnapshotObservedAt()).isEqualTo(observed);
            assertThat(stored.snapshotReference().snapshotId()).isEqualTo(prepared.snapshotIdentity().snapshotId());
            assertThat(stored.snapshotReference().sourceContentSha256()).containsExactly(prepared.snapshotIdentity().sourceContentSha256());
            assertThat(stored.snapshotReference().extractionContractSha256()).containsExactly(prepared.snapshotIdentity().extractionContractSha256());
            assertThat(stored.snapshotReference().extractionOutputSha256()).containsExactly(prepared.snapshotIdentity().extractionOutputSha256());
        }
    }
    private static Instant databaseNow(){return db.admin.sql("select clock_timestamp()").query(OffsetDateTime.class).single().toInstant();}
    private Instant resultTime(ExtractionJobWorkerStore.Lease lease,String column){return time("extraction_job_results","job_id",lease.jobId(),column);}
    private Instant jobTime(ExtractionJobWorkerStore.Lease lease,String column){return time("extraction_jobs","id",lease.jobId(),column);}
    private Instant time(String table,String idColumn,UUID id,String column) {
        if(!Set.of("extraction_job_results","extraction_jobs").contains(table)||!Set.of("id","job_id").contains(idColumn)
            ||!Set.of("created_at","original_observed_at","expires_at","completed_at","updated_at","lease_until").contains(column))throw new IllegalArgumentException();
        return db.admin.sql("select "+column+" from pinpop."+table+" where "+idColumn+"=:id").param("id",id).query(OffsetDateTime.class).single().toInstant();
    }
    private ExtractionJobWorkerStore.Lease processing() {
        UUID job=UUID.randomUUID(),token=UUID.randomUUID();
        db.admin.sql("""
            insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,
                status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,
                created_at,updated_at,attempt_count,processing_fence,lease_token,lease_until,provider_dispatch_started_at,result_profile,data_epoch)
            values(:job,:owner,:request,'HOST_CREATE','digest-test',decode(repeat('11',32),'hex'),'digest-test',decode(repeat('22',32),'hex'),
                'PROCESSING',false,2,1,'publication-test',decode(repeat('33',12),'hex'),decode(repeat('44',16),'hex'),
                transaction_timestamp(),transaction_timestamp()+interval '15 minutes',transaction_timestamp()+interval '24 hours',transaction_timestamp()+interval '48 hours',
                transaction_timestamp(),transaction_timestamp(),1,1,:token,transaction_timestamp()+interval '140 seconds',transaction_timestamp(),'NAVER_V1',:epoch)
            """).param("job",job).param("owner",OWNER).param("request",UUID.randomUUID()).param("token",token).param("epoch",EPOCH).update();
        db.admin.sql("insert into pinpop.extraction_job_notifications(job_id,owner_id,notification_revision,kind,read_revision,occurred_at,created_at,expires_at) select id,owner_id,1,'PROCESSING',0,accepted_at,accepted_at,tombstone_expires_at from pinpop.extraction_jobs where id=:job")
            .param("job",job).update();
        return db.jdbc.sql("select accepted_at,processing_deadline_at,expires_at,clock_timestamp() from pinpop.extraction_jobs where id=:job")
            .param("job",job).query((r,n)->new ExtractionJobWorkerStore.Lease(job,OWNER,"https://www.instagram.com/p/PublicationFixture1/",1,token,
                r.getObject(2,OffsetDateTime.class).toInstant(),r.getObject(3,OffsetDateTime.class).toInstant(),ExtractionResultProfile.NAVER_V1,
                r.getObject(1,OffsetDateTime.class).toInstant(),r.getObject(4,OffsetDateTime.class).toInstant(),EPOCH)).single();
    }
}
