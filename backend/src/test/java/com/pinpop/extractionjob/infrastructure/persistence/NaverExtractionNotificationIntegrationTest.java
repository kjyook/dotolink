package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

class NaverExtractionNotificationIntegrationTest {
    static MapVisitPostgresFixture db;static final UUID OWNER=UUID.randomUUID();
    @BeforeAll static void start()throws Exception{db=new MapVisitPostgresFixture(27);}
    @AfterAll static void stop(){db.close();}
    @BeforeEach void reset(){db.reset(OWNER);}
    @Test void profileAndEpochAreAppliedBeforeCountsPagingAndCursorAuthenticationAndReadMutation(){
        UUID epoch=UUID.randomUUID(),old=UUID.randomUUID();var current=new AtomicReference<>(epoch);var denied=new AtomicBoolean();
        var keys=new InMemoryExtractionDigestKeys(Map.of("test",new byte[32]),"test");
        var legacy=new JdbcExtractionNotificationService(db.jdbc,db.tx,keys,new ExtractionJobCursorCodec(keys,ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT),Clock.systemUTC(),(a,b)->com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,true);
        var authority=new NaverResultAuthority(){public UUID currentEpoch(UUID owner,boolean producer){assertThat(owner).isEqualTo(OWNER);assertThat(producer).isFalse();if(denied.get())throw new IllegalStateException("synthetic current rights denied");return current.get();}public void requireMetadata(UUID owner,UUID epoch){assertThat(epoch).isEqualTo(currentEpoch(owner,false));}public void require(UUID a,UUID b,List<ExtractionJobWorkerStore.Right> rights,boolean producer){throw new AssertionError("no result was stored");}};
        var service=new JdbcNaverExtractionNotificationService(db.jdbc,legacy,authority);
        UUID first=seed("NAVER_V1",epoch,1),second=seed("NAVER_V1",epoch,2),retired=seed("NAVER_V1",old,3);seed("LEGACY_V1",null,4);seed("QUALITY_V2",null,5);
        assertThat(legacy.summary(OWNER).processingCount()).isEqualTo(2);assertThat(service.summary(OWNER).value().processingCount()).isEqualTo(2);
        var page=service.list(OWNER,1,null);assertThat(page.dataEpoch()).isEqualTo(epoch);assertThat(page.value().failure()).isNull();assertThat(page.value().items()).extracting(ExtractionNotificationUseCase.Item::jobId).containsExactly(first);assertThat(page.value().nextCursor()).isNotNull();
        var next=service.list(OWNER,1,page.value().nextCursor());assertThat(next.value().items()).extracting(ExtractionNotificationUseCase.Item::jobId).containsExactly(second);assertThat(next.value().nextCursor()).isNull();
        assertThat(legacy.list(OWNER,1,page.value().nextCursor()).failure()).isEqualTo(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
        var oldCursor=legacy.list(OWNER,1,null).nextCursor();assertThat(service.list(OWNER,1,oldCursor).value().failure()).isEqualTo(ExtractionNotificationUseCase.Reason.PLACE_DATA_EPOCH_EXPIRED);
        assertThat(service.markRead(OWNER,first,1)).isEqualTo(ExtractionNotificationUseCase.Reason.OK);assertThat(service.summary(OWNER).value().unreadCount()).isEqualTo(1);
        assertThat(service.markRead(OWNER,retired,1)).isEqualTo(ExtractionNotificationUseCase.Reason.PLACE_DATA_EPOCH_EXPIRED);assertThat(legacy.markRead(OWNER,second,1)).isEqualTo(ExtractionNotificationUseCase.Reason.NOT_FOUND);
        current.set(old);assertThat(service.list(OWNER,1,page.value().nextCursor()).value().failure()).isEqualTo(ExtractionNotificationUseCase.Reason.PLACE_DATA_EPOCH_EXPIRED);assertThat(service.summary(OWNER).value().processingCount()).isOne();
        denied.set(true);assertThat(service.list(OWNER,50,null).value().failure()).isEqualTo(ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);assertThat(service.summary(OWNER).value().highlight()).isNull();assertThat(service.markRead(OWNER,retired,1)).isEqualTo(ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);
        assertThat(db.count("provider_places")).isZero();assertThat(db.count("place_enrichment_jobs")).isZero();
    }
    @Test void epochOrRightsChangeBetweenPrecheckAndReadTransactionCannotMutateNotification(){
        for(boolean epochChange:List.of(true,false)){
            UUID epoch=UUID.randomUUID(),next=UUID.randomUUID(),job=seed("NAVER_V1",epoch,1);var current=new AtomicReference<>(epoch);var arm=new AtomicBoolean(true);var denied=new AtomicBoolean();
            var keys=new InMemoryExtractionDigestKeys(Map.of("test",new byte[32]),"test");
            var template=new JdbcExtractionNotificationService(db.jdbc,db.tx,keys,new ExtractionJobCursorCodec(keys,ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT),Clock.systemUTC(),(a,b)->com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,true);
            var authority=new NaverResultAuthority(){
                public UUID currentEpoch(UUID owner,boolean producer){return current.get();}
                public void requireMetadata(UUID owner,UUID expected){
                    if(denied.get())throw new NaverResultAuthority.Unavailable();assertThat(expected).isEqualTo(current.get());
                    if(arm.getAndSet(false)){if(epochChange)current.set(next);else denied.set(true);}
                }
                public void require(UUID owner,UUID expected,List<ExtractionJobWorkerStore.Right> rights,boolean producer){throw new AssertionError("QUEUED has no provider result");}
            };
            var service=new JdbcNaverExtractionNotificationService(db.jdbc,template,authority);
            assertThat(service.markRead(OWNER,job,1)).isEqualTo(epochChange?ExtractionNotificationUseCase.Reason.PLACE_DATA_EPOCH_EXPIRED:ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);
            assertThat(db.admin.sql("select read_revision from pinpop.extraction_job_notifications where job_id=:job").param("job",job).query(Long.class).single()).isZero();
        }
    }
    private static UUID seed(String profile,UUID epoch,int age){UUID job=UUID.randomUUID();
        db.admin.sql("""
            insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,created_at,updated_at,result_profile,data_epoch)
            values(:job,:owner,:request,'HOST_CREATE','test',decode(repeat('11',32),'hex'),'test',decode(repeat('22',32),'hex'),'QUEUED',false,1,1,'test',decode(repeat('33',12),'hex'),decode(repeat('44',16),'hex'),transaction_timestamp()-make_interval(secs=>:age),transaction_timestamp()-make_interval(secs=>:age)+interval '15 minutes',transaction_timestamp()-make_interval(secs=>:age)+interval '24 hours',transaction_timestamp()-make_interval(secs=>:age)+interval '48 hours',transaction_timestamp()-make_interval(secs=>:age),transaction_timestamp()-make_interval(secs=>:age),:profile,:epoch)
            """).param("job",job).param("owner",OWNER).param("request",UUID.randomUUID()).param("age",age).param("profile",profile).param("epoch",epoch).update();
        db.admin.sql("insert into pinpop.extraction_job_notifications(job_id,owner_id,notification_revision,kind,read_revision,occurred_at,created_at,expires_at) select id,owner_id,1,'PROCESSING',0,accepted_at,accepted_at,tombstone_expires_at from pinpop.extraction_jobs where id=:job").param("job",job).update();return job;
    }
}
