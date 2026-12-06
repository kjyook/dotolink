package com.pinpop.savedplacecard.integration;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
/** The actual PostgreSQL library aggregate/page SQL must work in both selector modes. */
class SharedEnrichmentLibraryIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(35);}
    @AfterEach void clearSyntheticPublications(){NaverMapSaveIntegrationTest.database.admin.sql("truncate pinpop.shared_place_enrichment_roots cascade").update();}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    @Test void sharedSelectorUsesRealCountSearchAndKeysetSqlWithoutDuplicatingRowsOrAcceptingPrivateCursor()throws Exception{
        try(var flow=new NaverMapSaveIntegrationTest.Flow()){
            var cards=NaverNeutralLibraryIntegrationTest.saveThree(flow);
            var reader=NaverNeutralLibraryIntegrationTest.reader(flow).withSharedProfiles(java.util.List::of);
            var all=reader.read(query(flow,null,1,null,true),NaverMapSaveIntegrationTest.deadline());
            assertThat(all.counts().total()).isEqualTo(3);assertThat(all.items()).hasSize(1);
            var next=reader.read(query(flow,null,1,all.page().nextCursor(),true),NaverMapSaveIntegrationTest.deadline());
            assertThat(next.items().getFirst().cardId()).isNotEqualTo(all.items().getFirst().cardId());
            var search=reader.read(query(flow,"식당",20,null,true),NaverMapSaveIntegrationTest.deadline());
            assertThat(search.counts().total()).isEqualTo(1);assertThat(search.items().getFirst().cardId()).isEqualTo(cards.get(1));
            assertThat(search.items().getFirst().displayKeywords()).isEmpty();
            assertThatThrownBy(()->reader.read(query(flow,null,1,all.page().nextCursor(),false),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
            var legacy=reader.read(query(flow,null,20,null,false),NaverMapSaveIntegrationTest.deadline());assertThat(legacy.counts().total()).isEqualTo(3);
            assertThat(NaverMapSaveIntegrationTest.database.count("shared_place_enrichment_jobs")).isZero();
        }
    }

    @Test void venueFilterCombinesWithSharedSelectorAndSearch() throws Exception {
        try (var flow = new NaverMapSaveIntegrationTest.Flow()) {
            var ids = NaverNeutralLibraryIntegrationTest.saveCategories(flow, java.util.List.of(
                    java.util.List.of("해변 전망대", "여행,명소>전망대"),
                    java.util.List.of("해변 호텔", "숙박>호텔"),
                    java.util.List.of("실내 전망대", "여행,명소>전망대")));
            var service = NaverNeutralLibraryIntegrationTest.reader(flow).withSharedProfiles(java.util.List::of);
            var input = new ReadNeutralLibraryUseCase.Query(flow.owner, "LIBRARY_UX", "해변", "LEISURE", "ALL",
                    "RECENT", false, 20, null, true, true, null, "neutral-v2", true);
            var page = service.read(input, NaverMapSaveIntegrationTest.deadline());
            assertThat(page.counts().total()).isEqualTo(1);
            assertThat(page.library().activeTotal()).isEqualTo(3);
            assertThat(page.items()).extracting(ReadNeutralLibraryUseCase.Item::cardId).containsExactly(ids.getFirst());
        }
    }

    @Test void savedSourceKeywordsAppearImmediatelyAndMergeWithOnlyFreshSharedKeywordsOnTheNextGet() throws Exception {
        try (var f = new NaverSourceBatchIntegrationTest.Fixture(1, false, "SAME")) {
            var db = NaverMapSaveIntegrationTest.database;
            // Synthetic accepted projection boundary; save/read and search use actual runtime-role SQL.
            db.admin.sql("""
                insert into pinpop.source_place_contexts(source_context_snapshot_id,place_context_id,place_ordinal,identity_context,place_context,schema_version)
                select source_context_snapshot_id,'pc-2',2,identity_context,place_context,schema_version from pinpop.source_place_contexts where place_context_id='pc-1'
                """).update();
            db.admin.sql("""
                update pinpop.source_place_contexts set place_context=jsonb_set(place_context,'{keywords}',
                    case when place_context_id='pc-1' then '[{"text":"원문","evidenceRef":{"channel":"CAPTION","startCodePoint":0,"endCodePoint":1}},{"text":"Coffee","evidenceRef":{"channel":"CAPTION","startCodePoint":0,"endCodePoint":1}}]'::jsonb
                         else '[{"text":"다른장소","evidenceRef":{"channel":"CAPTION","startCodePoint":0,"endCodePoint":1}}]'::jsonb end)
                """).update();
            db.admin.sql("""
                insert into pinpop.source_context_search_terms(source_context_snapshot_id,place_context_id,scope,term_type,ordinal,normalized_term)
                select source_context_snapshot_id,place_context_id,'PLACE','PLACE_KEYWORD',k.ordinality::smallint,
                    pinpop.saved_place_library_normalize_v1(k.value->>'text')
                from pinpop.source_place_contexts cross join lateral jsonb_array_elements(place_context->'keywords') with ordinality k(value,ordinality)
                """).update();
            db.admin.sql("""
                insert into pinpop.source_context_search_terms(source_context_snapshot_id,scope,term_type,ordinal,normalized_term)
                select id,'SOURCE','SOURCE_TAG',4,'게시글태그' from pinpop.source_context_snapshots
                """).update();
            var saved = f.service.save(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Command(
                f.flow.owner, f.url, f.proof.saveProof(), java.util.UUID.randomUUID().toString(),
                java.util.List.of(f.selection()), NaverMapSaveIntegrationTest.deadline()));
            var card = saved.items().getFirst().cardId();
            var reader = NaverNeutralLibraryIntegrationTest.reader(f.flow).withSharedProfiles(()->java.util.List.of("TAVILY_WEB:"+"a".repeat(64)));
            var before = reader.read(query(f.flow,null,20,null,true),NaverMapSaveIntegrationTest.deadline()).items().getFirst();
            assertThat(before.cardId()).isEqualTo(card);
            assertThat(before.displayKeywords()).containsExactly("원문","Coffee");
            assertThat(before.keywordCount()).isEqualTo(2);
            for (String term : java.util.List.of("원문","coffee"))
                assertThat(reader.read(query(f.flow,term,20,null,true),NaverMapSaveIntegrationTest.deadline()).counts().total()).isOne();
            for (String term : java.util.List.of("다른장소","게시글태그","보강"))
                assertThat(reader.read(query(f.flow,term,20,null,true),NaverMapSaveIntegrationTest.deadline()).counts().total()).isZero();

            publishSharedKeywords(card);
            var merged = reader.read(query(f.flow,null,20,null,true),NaverMapSaveIntegrationTest.deadline()).items().getFirst();
            assertThat(merged.displayKeywords()).containsExactly("원문","Coffee","보강");
            assertThat(merged.keywordCount()).isEqualTo(4);
            assertThat(merged.hasAdditionalKeywords()).isTrue();
            assertThat(reader.read(query(f.flow,"보강",20,null,true),NaverMapSaveIntegrationTest.deadline()).counts().total()).isOne();
            for (String invalidation : java.util.List.of(
                "update pinpop.shared_place_enrichment_source_uses set revoked_at=clock_timestamp()",
                "update pinpop.shared_place_enrichment_source_uses set revoked_at=null; update pinpop.shared_place_enrichment_roots set suppressed_at=clock_timestamp()",
                "update pinpop.shared_place_enrichment_roots set suppressed_at=null; update pinpop.shared_place_enrichment_snapshots set fresh_until=clock_timestamp()-interval '1 second'")) {
                for (String sql : invalidation.split(";")) db.admin.sql(sql).update();
                var stale = reader.read(query(f.flow,null,20,null,true),NaverMapSaveIntegrationTest.deadline()).items().getFirst();
                assertThat(stale.displayKeywords()).containsExactly("원문","Coffee");
                assertThat(stale.keywordCount()).isEqualTo(2);
                assertThat(reader.read(query(f.flow,"보강",20,null,true),NaverMapSaveIntegrationTest.deadline()).counts().total()).isZero();
                assertThat(reader.read(query(f.flow,"원문",20,null,true),NaverMapSaveIntegrationTest.deadline()).counts().total()).isOne();
            }
            var other = new ReadNeutralLibraryUseCase.Query(java.util.UUID.randomUUID(),"LIBRARY_UX",null,"ALL","ALL","RECENT",false,20,null,true,true,null,"neutral-v2",true);
            assertThat(reader.read(other,NaverMapSaveIntegrationTest.deadline()).items()).isEmpty();
            assertThat(f.flow.dispatches).hasValue(1); // Only fixture loopback search, no GET collection.
            assertThat(db.count("shared_place_enrichment_jobs")).isOne(); // Only synthetic terminal publication.
            assertThat(db.count("shared_place_enrichment_attempts")).isZero();
            assertThat(db.count("place_enrichment_jobs")).isZero();
        }
    }
    private static void publishSharedKeywords(java.util.UUID card) {
        var db=NaverMapSaveIntegrationTest.database;
        var root=java.util.UUID.randomUUID();var incarnation=java.util.UUID.randomUUID();
        var job=java.util.UUID.randomUUID();var use=java.util.UUID.randomUUID();var snapshot=java.util.UUID.randomUUID();
        db.admin.sql("""
            insert into pinpop.shared_place_enrichment_roots(id,service_data_epoch,public_place_id,algorithm_version,incarnation_id,tuple_digest,created_at,updated_at)
            select :root,card.data_epoch,identity.public_place_id,'shared-place-enrichment.v1',:incarnation,repeat('a',64),clock_timestamp(),clock_timestamp()
            from pinpop.user_place_cards card join pinpop.place_identities identity on identity.id=card.neutral_place_id where card.id=:card
            """).param("root",root).param("incarnation",incarnation).param("card",card).update();
        db.admin.sql("""
            insert into pinpop.shared_place_enrichment_jobs(id,root_id,incarnation_id,public_place_id,generation,text_status,image_status,requested_at,processing_deadline,terminal_at,input_rights,budget,source_profiles)
            select :job,id,incarnation_id,public_place_id,1,'PARTIAL','EMPTY',date_trunc('second',clock_timestamp()),date_trunc('second',clock_timestamp())+interval '300 seconds',clock_timestamp(),'{}','{}','[{}]'
            from pinpop.shared_place_enrichment_roots where id=:root
            """).param("job",job).param("root",root).update();
        db.admin.sql("""
            insert into pinpop.shared_place_enrichment_source_uses(id,job_id,source,profile_id,revision_digest,source_profile,fields,purpose,used_at)
            values(:use,:job,'TAVILY_WEB','test',repeat('a',64),'{}',array['keywords'],'GRAPH',clock_timestamp())
            """).param("use",use).param("job",job).update();
        db.admin.sql("""
            insert into pinpop.shared_place_enrichment_snapshots(id,root_id,incarnation_id,job_id,graph,source_use_ids,tavily_source_use_id,researched_at,fresh_until)
            values(:snapshot,:root,:incarnation,:job,
                '{"status":"PARTIAL","policyVersion":"shared-place-enrichment.v1","researchedAt":null,"reason":null,"fields":{},"facts":[],"citations":[],"keywords":[{"text":"ＣＯＦＦＥＥ"},{"text":"보강"},{"text":"테라스"}],"conflicts":[],"warnings":[],"description":null}',
                array[cast(:use as uuid)],:use,clock_timestamp()-interval '1 day',clock_timestamp()+interval '1 day')
            """).param("snapshot",snapshot).param("root",root).param("incarnation",incarnation).param("job",job).param("use",use).update();
        db.admin.sql("update pinpop.shared_place_enrichment_roots set current_snapshot_id=:snapshot where id=:root")
            .param("snapshot",snapshot).param("root",root).update();
    }
    private static ReadNeutralLibraryUseCase.Query query(NaverMapSaveIntegrationTest.Flow f,String q,int limit,String cursor,boolean shared){return new ReadNeutralLibraryUseCase.Query(f.owner,"LIBRARY_UX",q,"ALL","ALL","RECENT",false,limit,cursor,true,true,null,"neutral-v2",shared);}
}
