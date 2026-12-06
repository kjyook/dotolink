package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class NaverServicePolicyPublicationIntegrationTest {
    @Test void fixedPolicyPublishesAndReadsAfterProducerOffWithoutRemovingTheRealResultExpiry() throws Exception {
        try(var db=new MapVisitPostgresFixture(32)) {
            UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID();db.reset(owner);
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1,producer_enabled=true where singleton").param("epoch",epoch).update();
            // The authority's clock is far beyond the old artificial license deadline.
            var access=new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(new JdbcTemplate(db.runtimeData)),()->true,
                Clock.fixed(Instant.parse("2099-01-01T00:00:00Z"),ZoneOffset.UTC));
            var beans=new StaticListableBeanFactory();beans.addBean("access",access);
            var authority=NaverExtractionAuthorityFactory.create(beans.getBeanProvider(NeutralPlaceAccessUseCase.class));
            byte[] key=new byte[32];Arrays.fill(key,(byte)39);
            var cipher=new AesGcmExtractionDataCipher(Map.of("naver-test",key),"naver-test",new SecureRandom());
            var keys=new InMemoryExtractionDigestKeys(Map.of("digest-test",key),"digest-test");
            var json=JsonMapper.builder().build();var lease=processing(db,owner,epoch);
            var bound=access.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name"));
            var right=new ExtractionJobWorkerStore.Right("NAVER_LOCAL",bound.rightsProfileId(),bound.rightsProfileDigest(),bound.effectiveFieldAllowlist(),bound.validUntil(),bound.retentionDeadline());
            byte[] payload="{\"schemaVersion\":\"naver-source-durable.v2\",\"fixture\":\"fixed-policy-publication\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var data=new ExtractionJobWorkerStore.NaverData(epoch,payload,1,false,List.of(right));
            var worker=new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,json,true).withNaverAuthority(authority).withNaverBudget(()->true);
            assertThat(worker.complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,null,null,data,null))).isTrue();
            assertThat(db.admin.sql("select valid_until from pinpop.place_observation_rights").query(OffsetDateTime.class).single().toInstant()).isEqualTo(Instant.EPOCH);
            db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            // New service instances use the real authority and decrypt the durable result.
            var results=new JdbcExtractionJobResultService(db.jdbc,cipher,json,true).withNaverAuthority(authority);
            var stored=(ExtractionJobResultStore.StoredNaver)results.loadV3(owner,lease.jobId(),epoch);
            assertThat(stored.naver().payload()).containsExactly(payload);assertThat(stored.naver().rightsBindings()).containsExactly(right);
            assertThat(stored.expiresAt()).isEqualTo(lease.expiresAt()).isAfter(Instant.now()).isBefore(Instant.now().plusSeconds(86401));
            new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).withNaverAuthority(authority).requireNaverReader(owner,epoch,lease.jobId());
            assertThatThrownBy(()->access.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name")))
                .isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
            assertThat(results.loadV3(UUID.randomUUID(),lease.jobId(),epoch)).isNotInstanceOf(ExtractionJobResultStore.StoredNaver.class);
            assertThat(db.count("place_enrichment_jobs")).isZero();
        }
    }
    private static ExtractionJobWorkerStore.Lease processing(MapVisitPostgresFixture db,UUID owner,UUID epoch) {
        UUID job=UUID.randomUUID(),token=UUID.randomUUID();
        db.admin.sql("""
            insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,
                status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,
                created_at,updated_at,attempt_count,processing_fence,lease_token,lease_until,provider_dispatch_started_at,result_profile,data_epoch)
            values(:job,:owner,:request,'HOST_CREATE','digest-test',decode(repeat('11',32),'hex'),'digest-test',decode(repeat('22',32),'hex'),
                'PROCESSING',false,2,1,'naver-test',decode(repeat('33',12),'hex'),decode(repeat('44',16),'hex'),
                transaction_timestamp(),transaction_timestamp()+interval '15 minutes',transaction_timestamp()+interval '24 hours',transaction_timestamp()+interval '48 hours',
                transaction_timestamp(),transaction_timestamp(),1,1,:token,transaction_timestamp()+interval '140 seconds',transaction_timestamp(),'NAVER_V1',:epoch)
            """).param("job",job).param("owner",owner).param("request",UUID.randomUUID()).param("token",token).param("epoch",epoch).update();
        db.admin.sql("insert into pinpop.extraction_job_notifications(job_id,owner_id,notification_revision,kind,read_revision,occurred_at,created_at,expires_at) select id,owner_id,1,'PROCESSING',0,accepted_at,accepted_at,tombstone_expires_at from pinpop.extraction_jobs where id=:job").param("job",job).update();
        return db.jdbc.sql("select accepted_at,processing_deadline_at,expires_at from pinpop.extraction_jobs where id=:job").param("job",job)
            .query((row,n)->new ExtractionJobWorkerStore.Lease(job,owner,"https://www.instagram.com/p/NaverPolicy1/",1,token,row.getObject(2,OffsetDateTime.class).toInstant(),row.getObject(3,OffsetDateTime.class).toInstant(),ExtractionResultProfile.NAVER_V1,row.getObject(1,OffsetDateTime.class).toInstant(),Instant.now(),epoch)).single();
    }
}
