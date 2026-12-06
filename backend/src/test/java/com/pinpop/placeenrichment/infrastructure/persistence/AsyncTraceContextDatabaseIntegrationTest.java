package com.pinpop.placeenrichment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentDatabaseFixture.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;

/** Existing disposable JDBC fixture, with one complete V41 chain and no providers. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AsyncTraceContextDatabaseIntegrationTest {
    static final String FIRST="00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
    static final String NEXT="00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-00";
    final NeutralEnrichmentDatabaseFixture db=new NeutralEnrichmentDatabaseFixture(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage());
    @BeforeAll void start()throws Exception{db.start(41);}
    @AfterAll void stop(){db.close();}
    static PlaceEnrichmentTraceContext context(String value){return new PlaceEnrichmentTraceContext(){public String capture(){return value;}};}
    String origin(String table,UUID id){return db.runtime.sql("select origin_traceparent from pinpop."+table+" where id=:id").param("id",id).query(String.class).single();}
    void immutable(String table,UUID id){assertThatThrownBy(()->db.runtime.sql("update pinpop."+table+" set origin_traceparent=:value where id=:id").param("value",NEXT).param("id",id).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);}

    @Test void legacyReadinessAcceptsExactV41AndRejectsItsChecksumDrift(){
        var readiness=com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentCatalogReadiness.mapFirst(db.runtime);
        assertThat(readiness.isReady()).isTrue();
        try {
            db.admin.sql("update public.flyway_schema_history set checksum=checksum+1 where version='41'").update();
            assertThat(readiness.isReady()).isFalse();
        } finally {
            db.admin.sql("update public.flyway_schema_history set checksum=1728226108 where version='41'").update();
        }
        assertThat(readiness.isReady()).isTrue();
    }

    @Test void extractionAdmissionReplayAndTheExistingOutboxJoinKeepTheFirstOrigin(){
        var seed=db.seed();UUID owner=seed.scope().ownerId(),request=UUID.randomUUID();String url="https://www.instagram.com/p/ABCde/";
        var caller=new ExtractionJobRequestDigests.CallerInput(owner,request,ExtractionJobOperation.HOST_CREATE,null,url,null,null,null);
        var effective=new ExtractionJobRequestDigests.EffectiveInput(owner,request,ExtractionJobOperation.HOST_CREATE,null,url,null,null,null,null);
        var command=new ExtractionJobStore.AdmissionCommand(owner,UUID.randomUUID(),request,ExtractionJobOperation.HOST_CREATE,null,url,url,null,null,null,null,caller,effective,Instant.now(),true);
        byte[] key=new byte[32];Arrays.fill(key,(byte)27);
        var cipher=new AesGcmExtractionDataCipher(Map.of("fixture",key),"fixture",new SecureRandom());
        var keys=new InMemoryExtractionDigestKeys(Map.of("fixture",key),"fixture");
        var trace=new ExtractionJobTraceContext(){public String capture(){return FIRST;}};
        var store=new JdbcExtractionJobStore(db.runtime,db.tx,cipher,keys,ExtractionBacklogPolicy.off(),trace);
        var accepted=(ExtractionJobStore.Accepted)store.admit(command);UUID job=accepted.job().jobId();
        var replacement=new JdbcExtractionJobStore(db.runtime,db.tx,cipher,keys,ExtractionBacklogPolicy.off(),new ExtractionJobTraceContext(){public String capture(){return NEXT;}});
        assertThat(replacement.admit(command)).isInstanceOf(ExtractionJobStore.Replay.class);
        assertThat(origin("extraction_jobs",job)).isEqualTo(FIRST);
        var worker=new JdbcExtractionJobWorkerStore(db.runtime,db.tx,cipher,keys,tools.jackson.databind.json.JsonMapper.builder().build(),true);
        assertThat(worker.claim(1)).singleElement().extracting(ExtractionJobOutboxStore.Lease::originTraceparent).isEqualTo(FIRST);
        immutable("extraction_jobs",job);
    }

    @Test void legacySchedulingConflictAndRenewalKeepTheFirstOrigin(){
        UUID place=UUID.randomUUID(),snapshot=UUID.randomUUID();
        db.adminTx.executeWithoutResult(tx->{
            db.admin.sql("insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at) values(:place,'KAKAO','1234567',:snapshot,date_trunc('second',clock_timestamp()),date_trunc('second',clock_timestamp()))").param("place",place).param("snapshot",snapshot).update();
            db.admin.sql("insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,observation_digest,recorded_at,place_name,longitude,latitude,place_url) values(:snapshot,:place,date_trunc('second',clock_timestamp()),1,:digest,date_trunc('second',clock_timestamp()),'Synthetic',126.978,37.5665,'https://place.map.kakao.com/1234567')").param("snapshot",snapshot).param("place",place).param("digest",new byte[32]).update();
        });
        var store=new JdbcPlaceEnrichmentPersistenceAdapter(db.runtime,context(FIRST));
        var command=new PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand(place,UUID.randomUUID(),UUID.randomUUID());
        var first=db.inTx(()->store.schedule(command));
        var replacement=new JdbcPlaceEnrichmentPersistenceAdapter(db.runtime,context(NEXT));
        var replay=db.inTx(()->replacement.schedule(new PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand(place,UUID.randomUUID(),UUID.randomUUID())));
        assertThat(replay.jobId()).isEqualTo(first.jobId());assertThat(origin("place_enrichment_jobs",first.jobId())).isEqualTo(FIRST);
        UUID token=UUID.randomUUID();var claimed=db.inTx(()->store.claimBatch(token)).getFirst();
        assertThat(claimed.originTraceparent()).isEqualTo(FIRST);
        assertThat(db.inTx(()->store.renewForPublish(claimed.outboxId(),token)).claim().originTraceparent()).isEqualTo(FIRST);
        immutable("place_enrichment_jobs",first.jobId());
    }

    @Test void neutralReplayAndRenewalKeepTheFirstOrigin(){
        var seed=db.seed();var store=new JdbcNeutralEnrichmentRepository(db.runtime,context(FIRST));
        var command=new NeutralEnrichmentSchedulingPort.ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins(),false);
        var job=db.inTx(()->store.schedule(command)).job();
        var replacement=new JdbcNeutralEnrichmentRepository(db.runtime,context(NEXT));
        assertThat(db.inTx(()->replacement.schedule(new NeutralEnrichmentSchedulingPort.ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins(),false))).job().id()).isEqualTo(job.id());
        assertThat(origin("neutral_place_enrichment_jobs",job.id())).isEqualTo(FIRST);
        UUID token=UUID.randomUUID();var claim=db.inTx(()->store.claimBatch(token)).stream().filter(c->c.jobId().equals(job.id())).findFirst().orElseThrow();
        assertThat(db.inTx(()->store.renew(claim.outboxId(),token)).orElseThrow().originTraceparent()).isEqualTo(FIRST);
        immutable("neutral_place_enrichment_jobs",job.id());
    }

    @Test void sharedActiveJobReadAndOutboxKeepTheFirstOrigin()throws Exception{
        var tuple=new NaverPublicPlaceIdentity.Tuple("Synthetic Cafe",NaverPublicPlaceIdentity.AddressKind.ROAD,"서울 성동구 합성로 7");
        var rights=NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress"));
        var input=new ReadSharedPlaceInputUseCase.Input(tuple.publicId().value(),tuple.digest(),tuple.title(),tuple.fullAddress(),"ROAD",rights,
                new ReadSharedPlaceInputUseCase.QueryRights("a".repeat(64),Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS),null,null));
        var store=new JdbcSharedEnrichmentStore(db.runtime,context(FIRST));
        var root=db.inTx(()->store.createRoot(UUID.randomUUID(),input));
        var policy=new SharedEnrichmentJsonCodec().readPolicy(new String(getClass().getResourceAsStream("/place-enrichment/shared-v1/presets/team-shared-v1.json").readAllBytes(),StandardCharsets.UTF_8));
        var job=db.inTx(()->store.schedule(root,policy.sources(),pins().budget()));
        var replacement=new JdbcSharedEnrichmentStore(db.runtime,context(NEXT));
        assertThat(replacement.active(input.publicPlaceId()).orElseThrow().id()).isEqualTo(job.id());
        assertThat(origin("shared_place_enrichment_jobs",job.id())).isEqualTo(FIRST);
        assertThat(db.inTx(()->store.claimMessages(UUID.randomUUID()))).singleElement().extracting(SharedEnrichmentOutboxStore.Message::originTraceparent).isEqualTo(FIRST);
        immutable("shared_place_enrichment_jobs",job.id());
    }
}
