package com.pinpop.placeenrichment.infrastructure.persistence;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import static org.assertj.core.api.Assertions.*;

/** Disposable real Flyway/JDBC upgrade, not a live provider-quality test. */
class NeutralReviewMenuV40IntegrationTest {
    static NeutralEnrichmentResult graph(java.time.Instant now) {
        UUID citation=UUID.randomUUID();var fields=new EnumMap<MapFirstTypes.Field,FieldState>(MapFirstTypes.Field.class);
        var details=new EnumMap<MapFirstTypes.Field,List<NeutralPracticalDetails.Detail>>(MapFirstTypes.Field.class);
        var facts=new ArrayList<MapFirstSnapshot.Fact>();var summaries=new EnumMap<MapFirstTypes.Field,NeutralFieldSummary>(MapFirstTypes.Field.class);
        for(var field:List.of(MapFirstTypes.Field.MENU,MapFirstTypes.Field.PRICE,MapFirstTypes.Field.PARKING,MapFirstTypes.Field.BUSINESS_HOURS)){
            var ids=new ArrayList<UUID>();var rows=new ArrayList<NeutralPracticalDetails.Detail>();int count=field==MapFirstTypes.Field.MENU?3:field==MapFirstTypes.Field.PRICE?5:2;
            for(int i=0;i<count;i++){
                var id=UUID.randomUUID();ids.add(id);String value;
                if(field==MapFirstTypes.Field.MENU){value="메뉴"+i;rows.add(new NeutralPracticalDetails.Menu(id,value));}
                else if(field==MapFirstTypes.Field.PRICE){String price=List.of("6,000원","시가","변동","L 7.5","추가 옵션 별도").get(i);value=i==4?price:"메뉴"+i+" - "+price;if(i<4)rows.add(new NeutralPracticalDetails.Price(id,"메뉴"+i,price));}
                else {String label=field==MapFirstTypes.Field.PARKING?"주차 조건"+i:"요일"+i;String plain=field==MapFirstTypes.Field.PARKING?"식사 시 1시간 무료":"11:00~21:00 (휴일 변동)";value=label+": "+plain;rows.add(new NeutralPracticalDetails.Line(id,label,plain));}
                facts.add(new MapFirstSnapshot.Fact(id,field,value,List.of(citation)));
            }
            details.put(field,rows);
            fields.put(field,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,ids));summaries.put(field,new NeutralFieldSummary(field.name()+" 전체 조건 요약",ids));
        }
        var keywords=new ArrayList<MapFirstSnapshot.Keyword>();for(int i=0;i<16;i++)keywords.add(new MapFirstSnapshot.Keyword(UUID.randomUUID(),"특징"+i,List.of(citation)));
        return new NeutralEnrichmentResult(Status.READY,POLICY,now,null,fields,facts,List.of(new Citation(citation,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://m.place.naver.com","a".repeat(64),now,null)),keywords,List.of(),List.of(),null,summaries).withPracticalDetails(new NeutralPracticalDetails(details));
    }
    static NeutralEnrichmentJob persist(NeutralEnrichmentDatabaseFixture db,String parser){
        var job=db.claim(NeutralJointV37IntegrationTest.schedule(db,NeutralJointV37IntegrationTest.pins(parser,true)));
        db.inTx(()->db.repository.reserveCall(job.id(),job.processingFence(),job.processingToken(),NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,List.of(job.pins().profile(Source.NAVER_PUBLIC_HTML).orElseThrow())));
        assertThat(db.inTx(()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),graph(db.repository.databaseNow())))).isTrue();return job;
    }
    @ParameterizedTest @ValueSource(ints={0,37,39})
    void freshAndPopulatedForwardChainsPreserveOldSnapshotsAndStoreBothSidecars(int baseline)throws Exception{
        try(var db=new NeutralEnrichmentDatabaseFixture(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage())){
            db.start(baseline==0?40:baseline);
            NeutralEnrichmentJob legacy=null;String before=null;List<String> history=List.of();
            if(baseline>0){
                legacy=persist(db,NeutralEnrichmentPins.LEGACY_V4_PARSER);
                before=db.admin.sql("select result_json::text from pinpop.neutral_place_enrichment_snapshots where job_id=:id").param("id",legacy.id()).query(String.class).single();
                assertThat(new NeutralEnrichmentCatalogReadiness(db.runtime).isCurrentParserReady()).isFalse();
                assertThat(db.repository.snapshot(legacy.id()).orElseThrow().result().fieldSummaries()).isEmpty();
                assertThat(db.repository.snapshot(legacy.id()).orElseThrow().result().practicalDetails().fields()).isEmpty();
                history=db.admin.sql("select version||':'||checksum from public.flyway_schema_history order by installed_rank").query(String.class).list();
                if(baseline==37){db.flyway(38,"migrate");db.flyway(39,"migrate");}
                db.flyway(40,"migrate");db.provision();
            }
            db.flyway(40,"validate");db.flyway(40,"migrate");db.provision();
            assertThat(db.admin.sql("select count(*) from public.flyway_schema_history where success and version::int between 1 and 40").query(Integer.class).single()).isEqualTo(40);
            if(legacy!=null){
                assertThat(db.admin.sql("select result_json::text from pinpop.neutral_place_enrichment_snapshots where job_id=:id").param("id",legacy.id()).query(String.class).single()).isEqualTo(before);
                assertThat(db.repository.snapshot(legacy.id()).orElseThrow().result().fieldSummaries()).isEmpty();
                assertThat(db.repository.snapshot(legacy.id()).orElseThrow().result().practicalDetails().fields()).isEmpty();
                assertThat(db.admin.sql("select version||':'||checksum from public.flyway_schema_history where version::int<=:baseline order by installed_rank").param("baseline",baseline).query(String.class).list()).isEqualTo(history);
            }
            assertThat(new NeutralEnrichmentCatalogReadiness(db.runtime).isCurrentParserReady()).isTrue();assertThat(new JdbcSharedEnrichmentStore(db.runtime).reviewReady()).isTrue();
            var current=persist(db,NeutralEnrichmentPins.CURRENT_PARSER);var result=db.repository.snapshot(current.id()).orElseThrow().result();
            assertThat(result.fieldSummaries()).hasSize(4);assertThat(result.facts()).hasSize(12);assertThat(result.keywords()).hasSize(16);assertThat(result.keywords().get(15).text()).isEqualTo("특징15");
            assertThat(result.practicalDetails().fields()).hasSize(4);assertThat(result.practicalDetails().fields().get(MapFirstTypes.Field.PRICE)).hasSize(4);
            assertThat((NeutralPracticalDetails.Price)result.practicalDetails().fields().get(MapFirstTypes.Field.PRICE).get(3)).extracting(NeutralPracticalDetails.Price::menuName,NeutralPracticalDetails.Price::priceText).containsExactly("메뉴3","L 7.5");
            assertThat(db.admin.sql("select jsonb_array_length(practical_details->'PRICE') from pinpop.neutral_place_enrichment_snapshots where job_id=:id").param("id",current.id()).query(Integer.class).single()).isEqualTo(4);
            for(String invalid:List.of("[]","{\"OTHER\":[]}","{\"MENU\":[{\"factId\":\"00000000-0000-4000-8000-000000000001\",\"menuName\":\"없는 참조\"}]}"))
                assertThatThrownBy(()->db.admin.sql("update pinpop.neutral_place_enrichment_snapshots set practical_details=cast(:value as jsonb) where job_id=:id").param("value",invalid).param("id",current.id()).update()).isInstanceOf(DataAccessException.class);
            for(var entry:result.fieldSummaries().entrySet())assertThat(entry.getValue().factIds()).containsExactlyElementsOf(result.fields().get(entry.getKey()).factIds());
            for(String invalid:List.of("{\"PRICE\":{\"text\":\"요약\",\"factIds\":[\"00000000-0000-4000-8000-000000000001\"]}}","{\"OTHER\":{}}","[]","{\"MENU\":7}"))
                assertThatThrownBy(()->db.admin.sql("update pinpop.neutral_place_enrichment_snapshots set field_summaries=cast(:value as jsonb) where job_id=:id").param("value",invalid).param("id",current.id()).update()).isInstanceOf(DataAccessException.class);
            assertThatThrownBy(()->db.runtime.sql("update pinpop.neutral_place_enrichment_jobs set parser_version='naver-public-html.v4' where id=:id").param("id",current.id()).update()).isInstanceOf(DataAccessException.class);
            assertThat(db.repository.snapshot(current.id()).orElseThrow().result().fieldSummaries()).hasSize(4);
            for(String version:List.of("38","39","40")){
                int checksum=db.admin.sql("select checksum from public.flyway_schema_history where version=:version").param("version",version).query(Integer.class).single();
                db.admin.sql("update public.flyway_schema_history set checksum=0 where version=:version").param("version",version).update();assertThat(new NeutralEnrichmentCatalogReadiness(db.runtime).isReady()).isFalse();assertThat(new JdbcSharedEnrichmentStore(db.runtime).reviewReady()).isFalse();
                db.admin.sql("update public.flyway_schema_history set checksum=:checksum where version=:version").param("checksum",checksum).param("version",version).update();assertThat(new NeutralEnrichmentCatalogReadiness(db.runtime).isCurrentParserReady()).isTrue();
            }
        }
    }
}
