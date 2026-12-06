package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.json.JsonMapper;

class NaverExtractionJobPersistenceIntegrationTest {
    static MapVisitPostgresFixture db;static ExtractionDataCipher cipher;static ExtractionDigestKeys keys;
    static final UUID OWNER=UUID.fromString("e20e3e5c-714a-4ee7-9195-ae247a8585cd"),EPOCH=UUID.fromString("1352509a-98e3-46c1-aeb5-c91ad53206c7");
    static final JsonMapper JSON=JsonMapper.builder().build();
    static NaverResultAuthority authority=new NaverResultAuthority(){
        public UUID currentEpoch(UUID owner,boolean producer){assertThat(owner).isEqualTo(OWNER);return EPOCH;}
        public void requireMetadata(UUID owner,UUID epoch){assertThat(owner).isEqualTo(OWNER);assertThat(epoch).isEqualTo(EPOCH);}
        public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){assertThat(owner).isEqualTo(OWNER);assertThat(epoch).isEqualTo(EPOCH);assertThat(rights).hasSize(1);}
    };
    @BeforeAll static void start()throws Exception{db=new MapVisitPostgresFixture(30);byte[] key=new byte[32];Arrays.fill(key,(byte)27);cipher=new AesGcmExtractionDataCipher(Map.of("naver-test",key),"naver-test",new SecureRandom());keys=new InMemoryExtractionDigestKeys(Map.of("digest-test",key),"digest-test");}
    @AfterAll static void stop(){if(db!=null)db.close();}
    @BeforeEach void clear(){db.reset(OWNER);}
    @Test void actualCheckoutAndStatementTimeoutReturn503ThenSameJobReturnsReadyWithoutRedispatch() throws Exception {
        var lease=ready();UUID job=lease.jobId();
        var cfg=new com.zaxxer.hikari.HikariConfig();cfg.setDataSource(db.runtimeData);
        cfg.setMaximumPoolSize(1);cfg.setMinimumIdle(1);cfg.setConnectionTimeout(250);
        try(var pool=new com.zaxxer.hikari.HikariDataSource(cfg)) {
            var jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(pool);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(pool));
            var store=new JdbcExtractionJobStore(jdbc,tx,cipher,keys).withNaverAuthority(authority);
            var normalizer=org.mockito.Mockito.mock(com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase.class);
            var service=new com.pinpop.extractionjob.application.service.ExtractionJobService(store,normalizer,
                    new com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec(keys,
                            com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),java.time.Clock.systemUTC(),false,true)
                    .forNaver(authority,()->false);
            @SuppressWarnings("unchecked") org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase> jobs=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
            @SuppressWarnings("unchecked") org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase> results=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
            org.mockito.Mockito.when(jobs.getIfAvailable()).thenReturn(service);
            var controller=new com.pinpop.extractionjob.api.ExtractionJobController(jobs,results,java.time.Clock.systemUTC());
            var request=new org.springframework.mock.web.MockHttpServletRequest("GET","/api/v1/extraction-jobs/"+job);
            var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                    com.pinpop.auth.application.port.in.session.RequestPrincipal.user(OWNER,UUID.randomUUID()),null,List.of());
            var before=reader().findNaver(OWNER,EPOCH,job).orElseThrow();
            try(var held=pool.getConnection()) {
                for(boolean progress:new boolean[]{false,true}) {
                    if(progress)request.addHeader("X-PinPop-Extraction-Progress","stages-v1");
                    var unavailable=controller.get(job.toString(),request,auth);
                    assertThat(unavailable.getStatusCode().value()).isEqualTo(503);
                    assertThat(unavailable.getHeaders().getCacheControl()).contains("no-store");
                    assertThat(new String(unavailable.getBody(),java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("Hikari","jdbc:","password");
                }
                var resultStore=new JdbcExtractionJobResultService(jdbc,cipher,JSON,true).withNaverAuthority(authority);
                assertThat(resultStore.loadV3(OWNER,job,EPOCH)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.INTERNAL_RETRYABLE));
                held.createStatement().execute("set statement_timeout='100ms'");
            }
            // The actual database blocks the read, so its driver supplies SQLState 57014.
            try(var blocker=db.postgres.createConnection("")) {
                blocker.setAutoCommit(false);
                blocker.createStatement().execute("lock table pinpop.extraction_jobs in access exclusive mode");
                assertThat(controller.get(job.toString(),request,auth).getStatusCode().value()).isEqualTo(503);
                blocker.rollback();
            }
            var recovered=controller.get(job.toString(),request,auth);
            assertThat(recovered.getStatusCode().value()).isEqualTo(200);
            assertThat(new String(recovered.getBody(),java.nio.charset.StandardCharsets.UTF_8)).contains("READY",job.toString());
            var after=reader().findNaver(OWNER,EPOCH,job).orElseThrow();
            assertThat(after.revision()).isEqualTo(before.revision());
            assertThat(after.notificationRevision()).isEqualTo(before.notificationRevision());
            assertThat(db.count("extraction_jobs")).isOne();assertThat(db.count("extraction_job_results")).isOne();
            org.mockito.Mockito.verifyNoInteractions(normalizer,results);
        }
    }
    @Test void authenticLegacyEnvelopeKeepsItsOwnReaderWithoutIssuingSuccessorAuthority() throws Exception {
        var lease=ready();var job=lease.jobId();
        byte[] payload=com.pinpop.placeresolution.application.service.proof.LegacyNaverResultTestFixture.payload(EPOCH);
        var root=JSON.readTree(payload);
        var rights=List.of(JSON.treeToValue(root.get("rightsBindings").get(0),ExtractionJobWorkerStore.Right.class));
        var data=new ExtractionJobWorkerStore.NaverData(EPOCH,payload,1,false,rights);
        var observed=db.admin.sql("select original_observed_at from pinpop.extraction_job_results where job_id=:job").param("job",job).query(OffsetDateTime.class).single().toInstant();
        byte[] plaintext=JSON.writeValueAsBytes(new NaverResultEnvelopeCodec.Envelope("extraction-job-result-envelope.naver.v1","NAVER_V1",data,null,null,null,observed));
        byte[] digest=NaverResultEnvelopeCodec.digest(plaintext);
        var encrypted=cipher.encrypt(plaintext,ExtractionEnvelopeAad.naverResult(OWNER,job,1,digest,null,EPOCH));
        byte[] rightsDigest=java.security.MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(rights));
        db.adminTx.executeWithoutResult(tx->{
            db.admin.sql("update pinpop.place_observation_rights set bindings=cast(:rights as jsonb),binding_digest=:digest,valid_until=:valid,retention_deadline=:retention where id=(select neutral_rights_id from pinpop.extraction_job_results where job_id=:job)")
                .param("rights",JSON.writeValueAsString(rights)).param("digest",rightsDigest).param("valid",rights.getFirst().validUntil().atOffset(java.time.ZoneOffset.UTC)).param("retention",rights.getFirst().retentionDeadline().atOffset(java.time.ZoneOffset.UTC)).param("job",job).update();
            db.admin.sql("update pinpop.extraction_job_results set result_digest=:digest,result_key_id=:kid,result_nonce=:nonce,result_ciphertext=:cipher where job_id=:job")
                .param("digest",digest).param("kid",encrypted.keyId()).param("nonce",encrypted.nonce()).param("cipher",encrypted.ciphertext()).param("job",job).update();
        });
        var access=org.mockito.Mockito.mock(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.class);
        var currentProofs=org.mockito.Mockito.mock(com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.class);
        var proofKeys=com.pinpop.placeresolution.application.service.proof.PlaceSaveProofKeyring.parse("legacy="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"legacy");
        var projections=new com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService(access,()->currentProofs,java.time.Clock.systemUTC(),()->proofKeys,new SecureRandom());
        // A fresh authenticated storage service, followed by the actual public API serializer.
        var results=new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority);
        var service=new com.pinpop.extractionjob.application.service.ExtractionJobResultService(results).withNaver(projections,authority,reader());
        var old=service.readV3(OWNER,job,"neutral-v1");assertThat(old).isInstanceOf(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.NaverFound.class);
        var found=(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.NaverFound)old;
        assertThat(found.schemaVersion()).isEqualTo("extraction-job-selection.v3");assertThat(found.saveProof()).isNotNull();
        assertThat(service.readV3(OWNER,job,"neutral-v2")).isEqualTo(new com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Rejected(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Reason.RESULT_PROFILE_UNSUPPORTED));
        assertThat(service.readV3(OWNER,job,null)).isEqualTo(new com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Rejected(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Reason.PLACE_CONTRACT_REQUIRED));
        @SuppressWarnings("unchecked") org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase> unavailable=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        @SuppressWarnings("unchecked") org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase> provider=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(service);
        var controller=new com.pinpop.extractionjob.api.ExtractionJobController(unavailable,provider,java.time.Clock.systemUTC());
        var request=new org.springframework.mock.web.MockHttpServletRequest("GET","/api/v3/extraction-jobs/"+job+"/result");request.addHeader("X-PinPop-Place-Contract","neutral-v1");
        var authentication=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(com.pinpop.auth.application.port.in.session.RequestPrincipal.user(OWNER,UUID.randomUUID()),null,List.of());
        var response=controller.result(job.toString(),request,authentication);assertThat(response.getStatusCode().value()).isEqualTo(200);
        var body=JSON.readTree(response.getBody());assertThat(body.get("schemaVersion").asString()).isEqualTo("extraction-job-selection.v3");assertThat(body.get("result").get("schemaVersion").asString()).isEqualTo("extraction-job-selection.v3");
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("build/test-output"));java.nio.file.Files.write(java.nio.file.Path.of("build/test-output/naver-legacy-selection.json"),response.getBody());
        org.mockito.Mockito.doThrow(new com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE)).when(access).require(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.eq(false));
        assertThat(service.readV3(OWNER,job,"neutral-v1")).isEqualTo(new com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Rejected(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE));
        assertThat(db.count("naver_public_places")).isZero();assertThat(db.count("place_identities")).isZero();assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("provider_places")).isZero();
        org.mockito.Mockito.verifyNoInteractions(currentProofs);
    }
    @Test void causalFailureWithoutResultSurvivesNewReaderAndPreservesAuthenticationFalse() {
        var lease=processing();var diagnostic=new NaverFailureDiagnostic(NaverFailureDiagnostic.Stage.NAVER_LOCAL,NaverFailureDiagnostic.Code.AUTHENTICATION_FAILED,false);
        assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.PLACE_PROVIDER_UNAVAILABLE,false,null,null,null,null,diagnostic))).isTrue();
        var view=reader().findNaver(OWNER,EPOCH,lease.jobId()).orElseThrow().project(Instant.now());
        assertThat(view.status()).isEqualTo(ExtractionJobStatus.FAILED);assertThat(view.retryable()).isFalse();assertThat(view.failureDiagnostic()).isEqualTo(diagnostic);
        assertThat(view.revision()).isEqualTo(3);assertThat(view.notificationRevision()).isEqualTo(2);assertThat(db.count("extraction_job_results")).isZero();
        assertThat(db.jdbc.sql("select notification_revision=2 and kind='FAILED' from pinpop.extraction_job_notifications where job_id=:job").param("job",lease.jobId()).query(Boolean.class).single()).isTrue();
        assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.EXTRACTION_UNAVAILABLE,true,null,null))).isFalse();
        assertThat(reader().findNaver(OWNER,EPOCH,lease.jobId()).orElseThrow().failureDiagnostic()).isEqualTo(diagnostic);
    }
    @Test void terminalDiagnosisAndNotificationRollbackTogether() {
        var lease=processing();var diagnostic=new NaverFailureDiagnostic(NaverFailureDiagnostic.Stage.NAVER_GEOCODE,NaverFailureDiagnostic.Code.RATE_LIMITED,true);
        db.tx.executeWithoutResult(status->{assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.PLACE_PROVIDER_UNAVAILABLE,true,null,null,null,null,diagnostic))).isTrue();status.setRollbackOnly();});
        var job=reader().findNaver(OWNER,EPOCH,lease.jobId()).orElseThrow();assertThat(job.status()).isEqualTo(ExtractionJobStatus.PROCESSING);assertThat(job.revision()).isEqualTo(2);assertThat(job.failureDiagnostic()).isNull();
        assertThat(db.jdbc.sql("select notification_revision from pinpop.extraction_job_notifications where job_id=:job").param("job",lease.jobId()).query(Integer.class).single()).isOne();
    }
    @Test void encryptedResultAndRightsRoundTripThroughFreshMinimumPrivilegeReader() {
        var lease=processing();var now=Instant.now();var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","offline-rights","a".repeat(64),List.of("name"),now.plusSeconds(3600),now.plusSeconds(3600));
        byte[] payload="{\"schemaVersion\":\"naver-source-durable.v2\",\"quoteFreeSyntheticProjection\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var data=new ExtractionJobWorkerStore.NaverData(EPOCH,payload,1,false,List.of(right));
        assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,null,null,data,null))).isTrue();
        var results=new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority);
        var result=results.loadV3(OWNER,lease.jobId(),EPOCH);assertThat(result).isInstanceOf(ExtractionJobResultStore.StoredNaver.class);
        var loaded=(ExtractionJobResultStore.StoredNaver)result;assertThat(loaded.naver().payload()).containsExactly(payload);assertThat(loaded.naver().rightsBindings()).containsExactly(right);
        assertThat(results.load(OWNER,lease.jobId())).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROFILE_UNSUPPORTED));
        assertThat(results.loadV2(OWNER,lease.jobId())).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROFILE_UNSUPPORTED));
        assertThat(db.count("place_observation_rights")).isOne();assertThat(db.count("place_identities")).isZero();assertThat(db.count("provider_places")).isZero();
    }
    @Test void processingDeadlineKeepsRetainedRecoveryAndNullJobDiagnosticAcrossRestart() {
        var lease=processing();var now=Instant.now();
        var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","offline-rights","a".repeat(64),List.of("name"),now.plusSeconds(3600),now.plusSeconds(3600));
        byte[] payload="{\"schemaVersion\":\"naver-source-durable.v2\",\"acceptedRowsRetained\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var data=new ExtractionJobWorkerStore.NaverData(EPOCH,payload,0,true,List.of(right));
        var completion=new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.PROCESSING_DEADLINE_EXCEEDED,true,null,null,null,data,null);
        assertThat(worker().complete(lease,completion)).isTrue();
        var view=reader().findNaver(OWNER,EPOCH,lease.jobId()).orElseThrow().project(Instant.now());
        assertThat(view.status()).isEqualTo(ExtractionJobStatus.FAILED);assertThat(view.failureCode()).isEqualTo(ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED);
        assertThat(view.retryable()).isTrue();assertThat(view.failureDiagnostic()).isNull();assertThat(view.revision()).isEqualTo(3);
        var results=new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority);
        var loaded=(ExtractionJobResultStore.StoredNaver)results.loadV3(OWNER,lease.jobId(),EPOCH);
        assertThat(loaded.naver().payload()).containsExactly(payload);assertThat(loaded.naver().candidateCount()).isZero();assertThat(loaded.naver().partial()).isTrue();
        assertThat(results.load(OWNER,lease.jobId())).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROFILE_UNSUPPORTED));
        assertThat(results.loadV2(OWNER,lease.jobId())).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_PROFILE_UNSUPPORTED));
        assertThat(db.count("extraction_job_results")).isOne();assertThat(db.count("place_observation_rights")).isOne();assertThat(db.count("place_identities")).isZero();
        assertThatThrownBy(()->new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.PROCESSING_DEADLINE_EXCEEDED,true,null,null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.PROCESSING_DEADLINE_EXCEEDED,true,null,null,null,data,new NaverFailureDiagnostic(NaverFailureDiagnostic.Stage.NAVER_LOCAL,NaverFailureDiagnostic.Code.AUTHENTICATION_FAILED,false))).isInstanceOf(IllegalArgumentException.class);
        db.admin.sql("delete from pinpop.place_observation_rights where id=(select neutral_rights_id from pinpop.extraction_job_results where job_id=:job)").param("job",lease.jobId()).update();
        assertThat(results.loadV3(OWNER,lease.jobId(),EPOCH)).isEqualTo(new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_FAILED));
    }
    @Test void readyResultRightsPurgeCannotSilentlyTurnIntoAnAuthorizedMetadataRead() {
        var lease=processing();var now=Instant.now();var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","offline-rights","a".repeat(64),List.of("name"),now.plusSeconds(3600),now.plusSeconds(3600));
        var data=new ExtractionJobWorkerStore.NaverData(EPOCH,"{\"schemaVersion\":\"naver-source-durable.v2\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),1,false,List.of(right));
        assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,null,null,data,null))).isTrue();
        reader().requireNaverReader(OWNER,EPOCH,lease.jobId());
        db.admin.sql("delete from pinpop.place_observation_rights where id=(select neutral_rights_id from pinpop.extraction_job_results where job_id=:job)").param("job",lease.jobId()).update();
        assertThat(db.count("extraction_job_results")).isZero();assertThat(reader().findNaver(OWNER,EPOCH,lease.jobId()).orElseThrow().status()).isEqualTo(ExtractionJobStatus.READY);
        assertThatThrownBy(()->reader().requireNaverReader(OWNER,EPOCH,lease.jobId())).isInstanceOf(NaverResultAuthority.Unavailable.class);
        assertThatThrownBy(()->reader().requireNaverReader(OWNER,EPOCH,null)).isInstanceOf(NaverResultAuthority.Unavailable.class);
        var results=new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority);
        assertThatThrownBy(()->results.loadV3(OWNER,lease.jobId(),EPOCH)).isInstanceOf(NaverResultAuthority.Unavailable.class);
    }
    @Test void dismissedRevokedResultCannotPoisonVisibleListsButDirectAccessStillChecksRights(){
        var hidden=ready();var visible=ready();
        var cursors=new com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec(keys,com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT);
        var template=new JdbcExtractionNotificationService(db.jdbc,db.tx,keys,cursors,java.time.Clock.systemUTC(),(a,b)->com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,true);
        var notifications=new JdbcNaverExtractionNotificationService(db.jdbc,template,authority);
        db.admin.sql("delete from pinpop.place_observation_rights where id=(select neutral_rights_id from pinpop.extraction_job_results where job_id=:job)").param("job",hidden.jobId()).update();
        assertThatThrownBy(()->reader().requireNaverReader(OWNER,EPOCH,null)).isInstanceOf(NaverResultAuthority.Unavailable.class);
        assertThat(notifications.list(OWNER,1,null).value().failure()).isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);
        db.admin.sql("update pinpop.extraction_jobs set dismissed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where id=:job").param("job",hidden.jobId()).update();
        reader().requireNaverReader(OWNER,EPOCH,null);
        assertThat(notifications.list(OWNER,1,null).value().items()).extracting(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Item::jobId).containsExactly(visible.jobId());
        var summary=notifications.summary(OWNER).value();assertThat(summary.failure()).isNull();assertThat(summary.readyCount()).isOne();
        assertThatThrownBy(()->reader().requireNaverReader(OWNER,EPOCH,hidden.jobId())).isInstanceOf(NaverResultAuthority.Unavailable.class);
        var results=new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority);
        assertThatThrownBy(()->results.loadV3(OWNER,hidden.jobId(),EPOCH)).isInstanceOf(NaverResultAuthority.Unavailable.class);
        assertThat(notifications.markRead(OWNER,hidden.jobId(),2)).isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);
        assertThat(db.admin.sql("select read_revision from pinpop.extraction_job_notifications where job_id=:job").param("job",hidden.jobId()).query(Long.class).single()).isZero();
        assertThat(notifications.markRead(OWNER,visible.jobId(),2)).isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.OK);
        var resolver=org.mockito.Mockito.mock(JdbcExtractionNotificationService.class);
        org.mockito.Mockito.when(resolver.forNaver(EPOCH)).thenReturn(resolver);
        org.mockito.Mockito.when(resolver.resolve(OWNER,"opaque-fixture")).thenReturn(new com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Resolution(hidden.jobId(),null));
        assertThat(new JdbcNaverExtractionNotificationService(db.jdbc,resolver,authority).resolve(OWNER,"opaque-fixture").value().failure()).isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);
    }
    @Test void dismissalRechecksEpochAndRightsInsideTheMutationTransaction(){
        var lease=ready();var current=new java.util.concurrent.atomic.AtomicReference<>(EPOCH);var mutation=new java.util.concurrent.atomic.AtomicBoolean();
        var dynamic=new NaverResultAuthority(){
            public UUID currentEpoch(UUID owner,boolean producer){return current.get();}
            public void requireMetadata(UUID owner,UUID expected){
                if(mutation.get())assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                if(!expected.equals(current.get()))throw new com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
            }
            public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){authority.require(owner,epoch,rights,producer);}
        };
        var store=reader().withNaverAuthority(dynamic);store.requireNaverReader(OWNER,EPOCH,lease.jobId());mutation.set(true);current.set(UUID.randomUUID());
        assertThatThrownBy(()->store.dismissNaver(OWNER,EPOCH,lease.jobId(),Instant.now())).isInstanceOfSatisfying(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED));
        current.set(EPOCH);db.admin.sql("delete from pinpop.place_observation_rights where id=(select neutral_rights_id from pinpop.extraction_job_results where job_id=:job)").param("job",lease.jobId()).update();
        assertThatThrownBy(()->store.dismissNaver(OWNER,EPOCH,lease.jobId(),Instant.now())).isInstanceOf(NaverResultAuthority.Unavailable.class);
        assertThat(db.admin.sql("select dismissed_at is null from pinpop.extraction_jobs where id=:job").param("job",lease.jobId()).query(Boolean.class).single()).isTrue();
    }
    private static ExtractionJobWorkerStore.Lease ready(){
        var lease=processing();var now=Instant.now();var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","offline-rights","a".repeat(64),List.of("name"),now.plusSeconds(3600),now.plusSeconds(3600));
        var data=new ExtractionJobWorkerStore.NaverData(EPOCH,"{\"schemaVersion\":\"naver-source-durable.v2\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),1,false,List.of(right));
        assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,null,null,data,null))).isTrue();return lease;
    }
    @Test void sourceSaveLocksTheActualLiveNaverResultUnderMinimumRuntimePrivileges(){
        db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",EPOCH).update();
        var lease=processing();var now=Instant.now();var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","offline-rights","a".repeat(64),List.of("name"),now.plusSeconds(3600),now.plusSeconds(3600));
        var data=new ExtractionJobWorkerStore.NaverData(EPOCH,"{\"schemaVersion\":\"naver-source-durable.v2\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),1,false,List.of(right));
        assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,null,null,data,null))).isTrue();
        var results=new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority);var stored=(ExtractionJobResultStore.StoredNaver)results.loadV3(OWNER,lease.jobId(),EPOCH);
        var locks=new JdbcExtractionSelectionAuthority(db.jdbc,()->false,db.tx);long expiry=stored.expiresAt().getEpochSecond(),proofExpiry=now.plusSeconds(600).getEpochSecond();
        assertThat(locks.lockNaverForSave(OWNER,EPOCH,lease.jobId(),stored.resultRevision(),stored.resultDigest(),expiry,proofExpiry)).isFalse();
        assertThat(db.tx.<Boolean>execute(tx->locks.lockNaverForSave(OWNER,EPOCH,lease.jobId(),stored.resultRevision(),stored.resultDigest(),expiry,proofExpiry))).isTrue();
        assertThat(db.tx.<Boolean>execute(tx->locks.lockNaverForSave(OWNER,UUID.randomUUID(),lease.jobId(),stored.resultRevision(),stored.resultDigest(),expiry,proofExpiry))).isFalse();
        byte[] changed=stored.resultDigest().clone();changed[0]^=1;assertThat(db.tx.<Boolean>execute(tx->locks.lockNaverForSave(OWNER,EPOCH,lease.jobId(),stored.resultRevision(),changed,expiry,proofExpiry))).isFalse();
        assertThat(db.tx.<Boolean>execute(tx->locks.lockNaverForSave(OWNER,EPOCH,lease.jobId(),stored.resultRevision(),stored.resultDigest(),expiry,now.minusSeconds(1).getEpochSecond()))).isFalse();
        db.admin.sql("update pinpop.extraction_jobs set retention_revoked_at=clock_timestamp(),notification_revision=3,revision=revision+1,updated_at=clock_timestamp() where id=:job").param("job",lease.jobId()).update();
        assertThat(db.tx.<Boolean>execute(tx->locks.lockNaverForSave(OWNER,EPOCH,lease.jobId(),stored.resultRevision(),stored.resultDigest(),expiry,proofExpiry))).isFalse();
    }
    @Test void cutoverExclusiveFencePreventsAnOldWorkerFromPublishingAfterTheEpochChanges() throws Exception {
        var lease=processing();var current=new java.util.concurrent.atomic.AtomicReference<>(EPOCH);
        var dynamic=new NaverResultAuthority(){public UUID currentEpoch(UUID owner,boolean producer){return current.get();}public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){assertThat(epoch).isEqualTo(current.get());}};
        var worker=worker().withNaverAuthority(dynamic);var now=Instant.now();var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL","offline-rights","a".repeat(64),List.of("name"),now.plusSeconds(3600),now.plusSeconds(3600));
        var completion=new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,null,null,new ExtractionJobWorkerStore.NaverData(EPOCH,"{\"schemaVersion\":\"naver-source-durable.v2\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),1,false,List.of(right)),null);
        var future=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Boolean>>();var started=new java.util.concurrent.CountDownLatch(1);
        db.adminTx.executeWithoutResult(status->{
            db.admin.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.place-runtime-state.v1',0))").query((r,n)->true).single();
            future.set(java.util.concurrent.CompletableFuture.supplyAsync(()->{started.countDown();return worker.complete(lease,completion);}));
            try{assertThat(started.await(1,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThatThrownBy(()->future.get().get(200,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
            current.set(UUID.randomUUID());
        });
        assertThat(future.get().get(3,java.util.concurrent.TimeUnit.SECONDS)).isFalse();assertThat(db.count("extraction_job_results")).isZero();assertThat(db.count("place_observation_rights")).isZero();
        assertThat(reader().findNaver(OWNER,EPOCH,lease.jobId()).orElseThrow().status()).isEqualTo(ExtractionJobStatus.PROCESSING);
    }
    @Test void tombstoneRemovesAllThreeDiagnosticColumns() {
        var lease=processing();var diagnostic=new NaverFailureDiagnostic(NaverFailureDiagnostic.Stage.NAVER_LOCAL,NaverFailureDiagnostic.Code.TRANSPORT_TIMEOUT,true);
        assertThat(worker().complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.PLACE_PROVIDER_UNAVAILABLE,true,null,null,null,null,diagnostic))).isTrue();
        db.admin.sql("""
            update pinpop.extraction_jobs set accepted_at=accepted_at-interval '25 hours',processing_deadline_at=processing_deadline_at-interval '25 hours',
                expires_at=expires_at-interval '25 hours',tombstone_expires_at=tombstone_expires_at-interval '25 hours',completed_at=completed_at-interval '25 hours',
                created_at=created_at-interval '25 hours',updated_at=updated_at-interval '25 hours',provider_dispatch_started_at=provider_dispatch_started_at-interval '25 hours'
            where id=:job
            """).param("job",lease.jobId()).update();
        worker().sweepExpired();
        assertThat(db.jdbc.sql("select tombstoned_at is not null and failure_diagnostic_stage is null and failure_diagnostic_code is null and failure_diagnostic_retryable is null from pinpop.extraction_jobs where id=:job").param("job",lease.jobId()).query(Boolean.class).single()).isTrue();
    }
    static JdbcExtractionJobWorkerStore worker(){return new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JSON,true).withNaverAuthority(authority).withNaverBudget(()->true);}
    static JdbcExtractionJobStore reader(){return new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).withNaverAuthority(authority);}
    static ExtractionJobWorkerStore.Lease processing(){
        UUID job=UUID.randomUUID(),token=UUID.randomUUID();
        db.admin.sql("""
            insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,
                status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,
                created_at,updated_at,attempt_count,processing_fence,lease_token,lease_until,provider_dispatch_started_at,result_profile,data_epoch)
            values(:job,:owner,:request,'HOST_CREATE','digest-test',decode(repeat('11',32),'hex'),'digest-test',decode(repeat('22',32),'hex'),
                'PROCESSING',false,2,1,'naver-test',decode(repeat('33',12),'hex'),decode(repeat('44',16),'hex'),transaction_timestamp(),transaction_timestamp()+interval '15 minutes',transaction_timestamp()+interval '24 hours',transaction_timestamp()+interval '48 hours',
                transaction_timestamp(),transaction_timestamp(),1,1,:token,transaction_timestamp()+interval '140 seconds',transaction_timestamp(),'NAVER_V1',:epoch)
            """).param("job",job).param("owner",OWNER).param("request",UUID.randomUUID()).param("token",token).param("epoch",EPOCH).update();
        // Use one DB expression for the exact retention fractions required by the public contract.
        db.admin.sql("update pinpop.extraction_jobs set processing_deadline_at=accepted_at+interval '15 minutes',expires_at=accepted_at+interval '24 hours',tombstone_expires_at=accepted_at+interval '48 hours' where id=:job").param("job",job).update();
        db.admin.sql("insert into pinpop.extraction_job_notifications(job_id,owner_id,notification_revision,kind,read_revision,occurred_at,created_at,expires_at) select id,owner_id,1,'PROCESSING',0,accepted_at,accepted_at,tombstone_expires_at from pinpop.extraction_jobs where id=:job").param("job",job).update();
        return db.jdbc.sql("select accepted_at,processing_deadline_at,expires_at from pinpop.extraction_jobs where id=:job").param("job",job).query((r,n)->new ExtractionJobWorkerStore.Lease(job,OWNER,"https://www.instagram.com/p/NaverOffline1/",1,token,r.getObject(2,OffsetDateTime.class).toInstant(),r.getObject(3,OffsetDateTime.class).toInstant(),ExtractionResultProfile.NAVER_V1,r.getObject(1,OffsetDateTime.class).toInstant(),Instant.now(),EPOCH)).single();
    }
}
