package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.placeresolution.application.port.in.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

class QualityExtractionJobIntegrationTest {
    static PostgreSQLContainer postgres;
    static JdbcClient jdbc;
    static TransactionTemplate tx;
    static ExtractionDataCipher cipher;
    static ExtractionDigestKeys keys;
    static JdbcExtractionJobStore jobs;
    static JdbcExtractionJobWorkerStore worker;
    static final UUID OWNER=UUID.randomUUID();
    static final String URL="https://www.instagram.com/p/Daegu123/";
    @BeforeAll static void start() throws Exception {
        String image=new org.testcontainers.images.builder.ImageFromDockerfile("pinpop-postgres:18.4-pgvector0.8.2",false)
                .withFileFromPath("Dockerfile",Path.of("..","infra","postgresql","Dockerfile")).get();
        postgres=new PostgreSQLContainer(org.testcontainers.utility.DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString());
        postgres.start();var ds=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        jdbc=JdbcClient.create(ds);tx=new TransactionTemplate(new JdbcTransactionManager(ds));
        // Use the actual migration chain and checksums, including predecessor guards.
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:"+postgres.getContainerId())
                .withCopyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(Path.of("..","infra","postgresql","sql").toAbsolutePath()),"/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user="+postgres.getUsername(),"-password="+postgres.getPassword(),"-outOfOrder=false","-cleanDisabled=true","-target=40","migrate")
                .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(java.time.Duration.ofSeconds(90)))){flyway.start();}
        cipher=new AesGcmExtractionDataCipher(Map.of("test",new byte[32]),"test",new SecureRandom());
        keys=new InMemoryExtractionDigestKeys(Map.of("test",new byte[32]),"test");
        jobs=new JdbcExtractionJobStore(jdbc,tx,cipher,keys);
        worker=new JdbcExtractionJobWorkerStore(jdbc,tx,cipher,keys,new ObjectMapper(),true);
    }
    @AfterAll static void stop(){if(postgres!=null)postgres.stop();}
    @BeforeEach void reset(){worker.withObservation(ExtractionJobObservation.noOp());jdbc.sql("truncate pinpop.auth_users cascade").update();jdbc.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:owner,'ACTIVE',now(),now())").param("owner",OWNER).update();}
    @Test void terminalTimingRequiresCommitAndIgnoresRollbackAndStaleFence() {
        var outcomes = new ArrayList<ExtractionJobObservation.Outcome>();
        var correlations = new ArrayList<UUID>();
        worker.withObservation(new ExtractionJobObservation() {
            @Override public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long nanos) {
                assertThat(stage).isEqualTo(Stage.ACCEPT_TO_TERMINAL);
                assertThat(profile).isEqualTo(ExtractionResultProfile.QUALITY_V2);
                assertThat(nanos).isGreaterThanOrEqualTo(0);
                outcomes.add(outcome);
            }
            @Override public void committed(UUID jobId, ExtractionResultProfile profile, Outcome outcome, long nanos) {
                correlations.add(jobId);
                ExtractionJobObservation.super.committed(jobId, profile, outcome, nanos);
            }
        });
        UUID id=((ExtractionJobStore.Accepted)jobs.admit(command(UUID.randomUUID(),null,ExtractionResultProfile.QUALITY_V2,true))).job().jobId();
        var lease=((ExtractionJobWorkerStore.Execute)worker.claim(id)).lease();
        worker.markProviderDispatchStarted(lease);
        var completion = new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,false,null,null);
        tx.executeWithoutResult(status -> {
            assertThat(worker.complete(lease, completion)).isTrue();
            assertThat(outcomes).isEmpty();
            status.setRollbackOnly();
        });
        assertThat(outcomes).isEmpty();
        assertThat(correlations).isEmpty();
        assertThat(worker.complete(lease, completion)).isTrue();
        assertThat(outcomes).containsExactly(ExtractionJobObservation.Outcome.NO_CANDIDATE);
        assertThat(worker.complete(lease, completion)).isFalse();
        worker.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, true);
        assertThat(outcomes).hasSize(1);
        assertThat(correlations).containsExactly(id);
    }
    @Test void queuedExpiryIsCorrelatedOnlyAfterItsTransactionCommits() {
        var correlations = new ArrayList<UUID>();
        worker.withObservation(new ExtractionJobObservation() {
            @Override public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long nanos) { }
            @Override public void committed(UUID jobId, ExtractionResultProfile profile, Outcome outcome, long nanos) {
                assertThat(profile).isEqualTo(ExtractionResultProfile.QUALITY_V2);
                assertThat(outcome).isEqualTo(Outcome.FAILED);
                assertThat(nanos).isGreaterThanOrEqualTo(0);
                correlations.add(jobId);
            }
        });
        UUID id = ((ExtractionJobStore.Accepted) jobs.admit(command(UUID.randomUUID(), null,
                ExtractionResultProfile.QUALITY_V2, true))).job().jobId();
        jdbc.sql("update pinpop.extraction_jobs set accepted_at=accepted_at-interval '16 minutes', "
                + "created_at=created_at-interval '16 minutes', "
                + "processing_deadline_at=processing_deadline_at-interval '16 minutes', "
                + "expires_at=expires_at-interval '16 minutes', "
                + "tombstone_expires_at=tombstone_expires_at-interval '16 minutes' where id=:id").param("id", id).update();
        tx.executeWithoutResult(status -> {
            assertThat(worker.failOverdue()).isOne();
            assertThat(correlations).isEmpty();
            status.setRollbackOnly();
        });
        assertThat(correlations).isEmpty();
        assertThat(worker.failOverdue()).isOne();
        assertThat(correlations).containsExactly(id);
        assertThat(jdbc.sql("select provider_dispatch_started_at is null and attempt_count=0 "
                + "from pinpop.extraction_jobs where id=:id").param("id", id).query(Boolean.class).single()).isTrue();
        assertThat(worker.failOverdue()).isZero();
        assertThat(correlations).hasSize(1);
    }
    private static ExtractionJobStore.AdmissionCommand command(UUID request,UUID parent,ExtractionResultProfile routeProfile,boolean qualityEnabled) {
        var operation=parent==null?ExtractionJobOperation.HOST_CREATE:ExtractionJobOperation.RETRY;
        String input=parent==null?URL:null;
        return new ExtractionJobStore.AdmissionCommand(OWNER,UUID.randomUUID(),request,operation,parent,input,input,null,null,null,null,
            new ExtractionJobRequestDigests.CallerInput(OWNER,request,operation,parent,input,null,null,null,routeProfile),null,Instant.now(),true,qualityEnabled);
    }
    @Test void durableZeroResultSurvivesProducerOffAndWithdrawalClosesItsReader() {
        var command=command(UUID.randomUUID(),null,ExtractionResultProfile.QUALITY_V2,true);
        var accepted=(ExtractionJobStore.Accepted)jobs.admit(command);
        UUID id=accepted.job().jobId();
        assertThat(jobs.admit(command(command.clientRequestId(),null,ExtractionResultProfile.LEGACY_V1,false)))
            .isEqualTo(new ExtractionJobStore.Rejected(ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT));
        assertThat(jobs.admit(command(command.clientRequestId(),null,ExtractionResultProfile.QUALITY_V2,false)))
            .isInstanceOf(ExtractionJobStore.Replay.class);
        var lease=((ExtractionJobWorkerStore.Execute)worker.claim(id)).lease();
        assertThat(lease.resultProfile()).isEqualTo(ExtractionResultProfile.QUALITY_V2);
        assertThat(worker.markProviderDispatchStarted(lease)).isTrue();
        var selection=new QualityPlaceSelection(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",URL,"POST",null,"게시글",List.of()),List.of(),new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE","SEARCH"));
        var quality=new ExtractionJobWorkerStore.QualityData(selection,new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null),List.of());
        assertThat(worker.complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,false,null,null,quality))).isTrue();
        var reader=new JdbcExtractionJobResultService(jdbc,cipher,new ObjectMapper(),true);
        assertThat(reader.load(OWNER,id)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROFILE_UNSUPPORTED));
        assertThat(reader.loadV2(OWNER,id)).isInstanceOfSatisfying(ExtractionJobResultStore.StoredQuality.class, stored -> {
            assertThat(stored.quality().selection().places()).isEmpty();
            assertThat(stored.quality().selection().recovery().nextAction()).isEqualTo("SEARCH");
        });
        var disabled=new JdbcExtractionJobWorkerStore(jdbc,tx,cipher,keys,new ObjectMapper(),false);
        assertThat(disabled.reconcileRetentionWithdrawal()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from pinpop.extraction_job_results").query(Integer.class).single()).isZero();
        assertThat(reader.load(OWNER,id)).isInstanceOf(ExtractionJobResultStore.Rejected.class);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"NO_CANDIDATE","FAILED","TIMED_OUT","RATE_LIMITED","NOT_STARTED"})
    void workerPersistsAcceptedDescriptionWithoutDisguisingLookupFailure(String lookupStatus) {
        UUID id=((ExtractionJobStore.Accepted)jobs.admit(command(UUID.randomUUID(),null,ExtractionResultProfile.QUALITY_V2,true))).job().jobId();
        var prepared=com.pinpop.placeresolution.application.service.PlaceCandidateResolutionV2ServiceTest.qualityPrepared(OWNER,id.toString(),URL,lookupStatus.equals("NOT_STARTED") ? "TIMED_OUT" : lookupStatus,true);
        var response=((ResolveQualityPlaceCandidatesUseCase.Resolved)prepared.result()).response();
        if(lookupStatus.equals("NOT_STARTED")) {
            var row=response.places().getFirst();
            var lookup=new PlaceCandidateResolutionResponseV4.Lookup(PlaceCandidateResolutionResponse.PlaceLookupStatus.NOT_STARTED,null,List.of(),false,0,0,0,
                row.lookup().regionPolicyVersion(),row.lookup().rejectionReasonCounts(),false,List.of());
            var pending=new PlaceCandidateResolutionResponseV4.Place(row.placeContextId(),row.placeName(),row.branchHint(),row.regionHint(),row.addressHint(),row.contextHint(),
                row.effectiveRegion(),row.regionStatus(),lookup,row.identityKind(),row.recovery(),row.sourceInformation());
            response=new PlaceCandidateResolutionResponseV4(response.schemaVersion(),response.requestId(),response.processingPolicy(),response.input(),response.access(),
                response.document(),response.acquisition(),response.cleanup(),response.contextExtraction(),response.collectionContext(),response.sourcePresentation(),List.of(pending),
                null,"TIMED_OUT","REQUEST_DEADLINE_EXCEEDED",response.warningCodes(),true,response.recovery());
        }
        var result=new ResolveQualityPlaceCandidatesUseCase.Resolved(response);
        // No inventory/proof is issued: the encrypted recovery carrier does not require a cache FK.
        var service=new com.pinpop.extractionjob.application.service.ExtractionJobWorkerService(worker,
            ignored -> { throw new AssertionError("legacy provider path"); },java.time.Clock.systemUTC())
            .withQuality((owner, request) -> new PrepareQualityPlaceCandidatesUseCase.Prepared(result,List.of(),null));
        assertThat(service.run(id)).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);
        boolean failed=!lookupStatus.equals("NO_CANDIDATE");
        assertThat(jdbc.sql("select status from pinpop.extraction_jobs where id=:id").param("id",id).query(String.class).single()).isEqualTo(failed?"FAILED":"NO_CANDIDATE");
        assertThat(jdbc.sql("select retryable from pinpop.extraction_jobs where id=:id").param("id",id).query(Boolean.class).single()).isEqualTo(failed);
        assertThat(jdbc.sql("select kind from pinpop.extraction_job_notifications where job_id=:id").param("id",id).query(String.class).single()).isEqualTo(failed?"FAILED":"NO_CANDIDATE");
        var reader=new JdbcExtractionJobResultService(jdbc,cipher,new ObjectMapper(),true);
        assertThat(reader.loadV2(OWNER,id)).isInstanceOfSatisfying(ExtractionJobResultStore.StoredQuality.class,stored -> {
            var row=stored.quality().selection().places().getFirst();
            assertThat(row.lookup().status().name()).isEqualTo(lookupStatus);
            assertThat(row.identityKind()).isEqualTo("ADDRESS_ONLY");
            assertThat(row.sourceInformation().summary()).isEqualTo("작업하기 좋은 공간이에요");
            assertThat(row.sourceInformation().keywords()).containsExactly("콘센트");
            assertThat(stored.quality().inventory()).isEmpty();
            if(failed)assertThat(row.recovery()).isEqualTo(PlaceCandidateResolutionResponseV4.Recovery.NONE);
        });
        assertThat(reader.loadV2(UUID.randomUUID(),id)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.NOT_FOUND));
        assertThat(reader.load(OWNER,id)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROFILE_UNSUPPORTED));
        var unauthorized=new JdbcExtractionJobResultService(jdbc,cipher,new ObjectMapper(),false);
        assertThat(unauthorized.loadV2(OWNER,id)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.FEATURE_UNAVAILABLE));
        var disabled=new JdbcExtractionJobWorkerStore(jdbc,tx,cipher,keys,new ObjectMapper(),false);
        assertThat(disabled.reconcileRetentionWithdrawal()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from pinpop.extraction_job_results where job_id=:id").param("id",id).query(Integer.class).single()).isZero();
        assertThat(reader.loadV2(OWNER,id)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_FAILED));
        jdbc.sql("delete from pinpop.auth_users where id=:owner").param("owner",OWNER).update();
        assertThat(reader.loadV2(OWNER,id)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.NOT_FOUND));
    }
    @Test void retryUsesParentProfileAndCannotBypassQualityGateViaLegacyRoute() {
        UUID parent=((ExtractionJobStore.Accepted)jobs.admit(command(UUID.randomUUID(),null,ExtractionResultProfile.QUALITY_V2,true))).job().jobId();
        var lease=((ExtractionJobWorkerStore.Execute)worker.claim(parent)).lease();
        worker.markProviderDispatchStarted(lease);worker.failAfterDispatch(lease,ExtractionJobFailureCode.INFRASTRUCTURE_UNAVAILABLE,true);
        UUID request=UUID.randomUUID();
        assertThat(jobs.admit(command(request,parent,ExtractionResultProfile.LEGACY_V1,false)))
            .isEqualTo(new ExtractionJobStore.Rejected(ExtractionJobUseCase.Reason.FEATURE_UNAVAILABLE));
        var retry=(ExtractionJobStore.Accepted)jobs.admit(command(request,parent,ExtractionResultProfile.LEGACY_V1,true));
        var retryLease=((ExtractionJobWorkerStore.Execute)worker.claim(retry.job().jobId())).lease();
        assertThat(retryLease.resultProfile()).isEqualTo(ExtractionResultProfile.QUALITY_V2);
        assertThat(retryLease.normalizedUrl()).isEqualTo(URL);
    }
    @Test void saveAuthorityLocksCheckedOwnerStateUntilCommitAndRejectsLaterRevocation() throws Exception {
        UUID id=((ExtractionJobStore.Accepted)jobs.admit(command(UUID.randomUUID(),null,ExtractionResultProfile.QUALITY_V2,true))).job().jobId();
        var lease=((ExtractionJobWorkerStore.Execute)worker.claim(id)).lease();worker.markProviderDispatchStarted(lease);
        var selection=new QualityPlaceSelection(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",URL,"POST",null,"게시글",List.of()),List.of(),new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE","SEARCH"));
        worker.complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,false,null,null,new ExtractionJobWorkerStore.QualityData(selection,new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null),List.of())));
        // Authority-only fixture: encrypted result decoding is covered separately. These columns exercise row locks.
        jdbc.sql("update pinpop.extraction_jobs set status='READY',candidate_count=1 where id=:id").param("id",id).update();
        byte[] digest=jdbc.sql("select result_digest from pinpop.extraction_job_results where job_id=:id").param("id",id).query(byte[].class).single();
        long expiry=jdbc.sql("select floor(extract(epoch from expires_at))::bigint from pinpop.extraction_job_results where job_id=:id").param("id",id).query(Long.class).single();
        var authority=new JdbcExtractionSelectionAuthority(jdbc,()->true,tx);
        assertThat(authority.permits(OWNER,id,1,digest,expiry,750)).isTrue();
        assertThat(authority.permits(UUID.randomUUID(),id,1,digest,expiry,750)).isFalse();
        assertThat(authority.permits(OWNER,id,2,digest,expiry,750)).isFalse();
        assertThat(authority.lockForSave(OWNER,id,1,digest,expiry,expiry)).isFalse();
        try(var other=java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword())) {
            other.createStatement().execute("set lock_timeout='100ms'");
            tx.executeWithoutResult(status->{
                assertThat(authority.lockForSave(OWNER,id,1,digest,expiry,expiry)).isTrue();
                assertThatThrownBy(()->other.createStatement().executeUpdate("update pinpop.auth_users set status='SUSPENDED' where id='"+OWNER+"'"))
                    .isInstanceOfSatisfying(java.sql.SQLException.class,e->assertThat(e.getSQLState()).isEqualTo("55P03"));
            });
            assertThat(other.createStatement().executeUpdate("update pinpop.auth_users set status='SUSPENDED' where id='"+OWNER+"'")).isEqualTo(1);
        }
        assertThat(authority.permits(OWNER,id,1,digest,expiry,750)).isFalse();
    }

}
