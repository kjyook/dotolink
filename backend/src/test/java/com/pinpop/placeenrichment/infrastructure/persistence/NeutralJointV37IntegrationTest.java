package com.pinpop.placeenrichment.infrastructure.persistence;

import java.time.Instant;
import java.util.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.ScheduleCommand;
import com.pinpop.placeimage.application.port.out.NeutralImageRepository;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;

/** Actual disposable JDBC/catalog/storage tests; provider/model/HTTP composition is tested separately. */
class NeutralJointV37IntegrationTest {
    static EnrichmentSourceProfile introProfile(){
        var p=NeutralEnrichmentDatabaseFixture.profile(Source.NAVER_PUBLIC_HTML);var fields=new ArrayList<>(p.fieldAllowlist());fields.add("introduction");fields.add("htmlDocument");
        return new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),p.capabilities(),fields.stream().sorted().toList(),p.queryInputFieldAllowlist(),p.derivedOutputFieldAllowlist());
    }
    static NeutralEnrichmentPins pins(String parser,boolean intro){
        boolean joint=NaverParserVersion.fromPin(parser).joint();
        return new NeutralEnrichmentPins(POLICY,parser,joint?NeutralEnrichmentPins.CURRENT_IMAGE:NeutralEnrichmentPins.IMAGE,
            joint?NeutralEnrichmentPins.CURRENT_DESCRIPTION:NeutralEnrichmentPins.DESCRIPTION,Instant.parse("2080-01-01T00:00:00Z"),
            List.of(intro?introProfile():NeutralEnrichmentDatabaseFixture.profile(Source.NAVER_PUBLIC_HTML)),NeutralEnrichmentDatabaseFixture.budget(new BigDecimal("0.5"),new BigDecimal("0.01")));
    }
    static NeutralEnrichmentJob schedule(NeutralEnrichmentDatabaseFixture db,NeutralEnrichmentPins pins){
        var seed=db.seed();return db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins,false))).job();
    }
    @Test void populatedV36UpgradePreservesLegacyPrivatePinsAndExistingHistory()throws Exception{
        try(var db=new NeutralEnrichmentDatabaseFixture()){
            db.start(36);var old=schedule(db,pins(NeutralEnrichmentPins.PARSER,false));var v2=schedule(db,pins(NeutralEnrichmentPins.LEGACY_V2_PARSER,false));
            String rows=db.admin.sql("select jsonb_agg(to_jsonb(j) order by id)::text from pinpop.neutral_place_enrichment_jobs j").query(String.class).single();
            var history=db.admin.sql("select version||':'||checksum from public.flyway_schema_history where success order by installed_rank").query(String.class).list();
            var ready=new NeutralEnrichmentCatalogReadiness(db.runtime);assertThat(ready.isReady()).isTrue();assertThat(ready.isCurrentParserReady()).isFalse();
            db.flyway(37,"migrate");db.provision();db.flyway(37,"validate");db.flyway(37,"migrate");
            assertThat(db.admin.sql("select jsonb_agg(to_jsonb(j) order by id)::text from pinpop.neutral_place_enrichment_jobs j").query(String.class).single()).isEqualTo(rows);
            assertThat(db.admin.sql("select version||':'||checksum from public.flyway_schema_history where success and version::int<=36 order by installed_rank").query(String.class).list()).isEqualTo(history);
            assertThat(db.repository.find(old.id(),false).orElseThrow().pins()).isEqualTo(old.pins());assertThat(db.repository.find(v2.id(),false).orElseThrow().pins()).isEqualTo(v2.pins());
            assertThat(ready.isReady()).isTrue();assertThat(ready.isCurrentParserReady()).isFalse();assertThat(new JdbcSharedEnrichmentStore(db.runtime).minimalReady()).isTrue();
        }
    }
    @Test void freshV37PersistsLongDescriptionAndUsesSavedV2ImagePolicy()throws Exception{
        try(var db=new NeutralEnrichmentDatabaseFixture()){
            db.start(37);var scheduled=schedule(db,pins(NeutralEnrichmentPins.LEGACY_V4_PARSER,true));var job=db.claim(scheduled);
            assertThat(job.pins().imagePolicyVersion()).isEqualTo("naver-direct-images.v2");
            var profile=job.pins().profile(Source.NAVER_PUBLIC_HTML).orElseThrow();
            db.inTx(()->db.repository.reserveCall(job.id(),job.processingFence(),job.processingToken(),NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,List.of(profile)));
            Instant now=db.repository.databaseNow();UUID citation=UUID.randomUUID(),fact=UUID.randomUUID();
            var fields=new EnumMap<MapFirstTypes.Field,FieldState>(MapFirstTypes.Field.class);PRACTICAL.forEach(f->fields.put(f,FieldState.unknown()));
            fields.put(MapFirstTypes.Field.PARKING,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,List.of(fact)));
            var graph=new NeutralEnrichmentResult(Status.PARTIAL,POLICY,now,Reason.SOURCE_INCOMPLETE,fields,
                List.of(new MapFirstSnapshot.Fact(fact,MapFirstTypes.Field.PARKING,"주차 불가",List.of(citation))),
                List.of(new Citation(citation,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://m.place.naver.com","a".repeat(64),now,null)),
                List.of(),List.of(),List.of(),new Description("😀".repeat(500),List.of(citation)));
            assertThat(db.inTx(()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),graph))).isTrue();
            assertThat(db.repository.snapshot(job.id()).orElseThrow().result().description().text()).isEqualTo("😀".repeat(500));
            var scope=new NeutralImageRepository.Scope(job.scope().ownerId(),job.scope().dataEpoch(),job.scope().ownerBindingId());
            var claim=db.inTx(()->db.images.claim(scope,job.id())).orElseThrow();assertThat(claim.policyVersion()).isEqualTo("naver-direct-images.v2");
            UUID id=UUID.randomUUID();var asset=new NeutralImageRepository.PendingAsset(id,db.repository.sourceUses(job.id()).getFirst().id(),"place-images/v1/"+id+".webp","https://m.place.naver.com","a".repeat(64),"b".repeat(64),1,640,480,1024,20,"naver-direct-images.v2");
            var forged=new NeutralImageRepository.Claim(claim.id(),claim.jobId(),claim.scope(),claim.fence(),claim.expiresAt(),"naver-direct-images.v1");
            assertThat(db.inTx(()->db.images.reserve(forged,asset))).isFalse();assertThat(db.inTx(()->db.images.reserve(claim,asset))).isTrue();
            assertThat(db.admin.sql("select policy_version from pinpop.neutral_place_images where id=:id").param("id",id).query(String.class).single()).isEqualTo("naver-direct-images.v2");
        }
    }
    @Test void databaseRejectsMixedTupleUnknownProfileFieldAndPinMutationByRuntime()throws Exception{
        try(var db=new NeutralEnrichmentDatabaseFixture()){
            db.start(37);var job=schedule(db,pins(NeutralEnrichmentPins.LEGACY_V4_PARSER,true));
            assertThatThrownBy(()->db.admin.sql("update pinpop.neutral_place_enrichment_jobs set image_policy_version='naver-direct-images.v1' where id=:id").param("id",job.id()).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->db.admin.sql("update pinpop.neutral_place_enrichment_jobs set prospective_authorizations=jsonb_set(prospective_authorizations,'{0,fieldAllowlist}','[\"inventedField\"]') where id=:id").param("id",job.id()).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->db.runtime.sql("update pinpop.neutral_place_enrichment_jobs set parser_version='naver-public-html.v2' where id=:id").param("id",job.id()).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(db.repository.find(job.id(),false).orElseThrow().pins()).isEqualTo(job.pins());
        }
    }
}
