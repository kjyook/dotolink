package com.pinpop.savedplacecard.bootstrap.query;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.*;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.*;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.*;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardQueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV2QueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV3QueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.JdbcSavedPlaceLibraryQueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.JdbcSavedPlaceMapPreviewQueryAdapter;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitCatalogReadiness;
import com.pinpop.savedplacecard.bootstrap.database.visitv2.MapPlaceVisitCatalogReadiness;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryController;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryRequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsUseCase;
import com.pinpop.savedplacecard.application.service.query.libraryv2.SavedPlaceLibraryQueryService;
import com.pinpop.savedplacecard.bootstrap.query.libraryv2.TransactionTemplateSavedPlaceLibraryReadTransaction;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.AesGcmSavedPlaceLibraryCursorAdapter;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.SavedPlaceLibraryCursorKeyring;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionDefinition;
import tools.jackson.databind.json.JsonMapper;

class MapSavedReadCompatibilityIntegrationTest {
    static PostgreSQLContainer postgres;
    static JdbcClient admin, runtime;
    static TransactionTemplate tx, runtimeTx;
    static final UUID OWNER = id(1), OTHER = id(2);
    static UUID id(int n) { return UUID.fromString("19000000-0000-4000-8000-" + String.format("%012d",n)); }
    static UUID card(int n) { return id(100+n); }
    @BeforeAll static void database() throws Exception {
        postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator");
        postgres.start();
        var data = new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        try (var connection=data.getConnection(); var paths=Files.list(Path.of("../infra/postgresql/sql"))) {
            var migrations = paths
                    .filter(path -> path.getFileName().toString().matches("V[1-9][0-9]*__[A-Za-z0-9_]+\\.sql"))
                    .filter(path -> java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1)) <= 22)
                    .sorted(java.util.Comparator.comparingInt(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1))))
                    .toList();
            var versions = migrations.stream()
                    .map(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1))).toList();
            if (!versions.equals(java.util.stream.IntStream.rangeClosed(1, 22).boxed().toList()))
                throw new AssertionError("V1..V22 fixture requires the exact predecessor migration set");
            for (var path : migrations)
                try (var statement=connection.createStatement()) { statement.execute(Files.readString(path)); }
        }
        admin=JdbcClient.create(data); tx=new TransactionTemplate(new JdbcTransactionManager(data));
        admin.sql("create table public.flyway_schema_history(version text, success boolean)").update();
        admin.sql("insert into public.flyway_schema_history select n::text,true from generate_series(1,22)n").update();
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/runtime/provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
        var provision=postgres.execInContainer("env","PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture","psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision.sql");
        assertThat(provision.getExitCode()).withFailMessage(provision.getStderr()).isZero();
        var runtimeData=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime","disposable-runtime-fixture");
        runtime=JdbcClient.create(runtimeData); runtimeTx=new TransactionTemplate(new JdbcTransactionManager(runtimeData));
        tx.executeWithoutResult(status->{
            for(var owner:List.of(OWNER,OTHER)) admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values (:id,'ACTIVE',now(),now())").param("id",owner).update();
            seed(1,"INSTAGRAM",false); seed(2,"KAKAO_MAP",false); seed(3,"KAKAO_MAP",false); seed(4,"INSTAGRAM",true);
            source(33,"INSTAGRAM"); link(3,33,false);
            seed(5,"KAKAO_MAP",false);
            admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=updated_at where id=:id").param("id",card(5)).update();
            for (int n : List.of(2,3,5)) {
                admin.sql("insert into pinpop.user_place_visit_mutation_requests(id,user_id,card_id,action,idempotency_key_digest,request_digest,created_at) values(:id,:owner,:card,'MARK_VISITED',decode(:digest,'hex'),decode(repeat('00',32),'hex'),'2026-10-05Z')")
                    .param("id",id(600+n)).param("owner",OWNER).param("card",card(n)).param("digest",String.format("%064d",n)).update();
                admin.sql("insert into pinpop.user_place_visit_records(id,user_id,card_id,visited_at,completion_method,mutation_request_id,mutation_action,created_at) values(:id,:owner,:card,'2026-10-05Z','LOCATION',:request,'MARK_VISITED','2026-10-05Z')")
                    .param("id",id(700+n)).param("owner",OWNER).param("card",card(n)).param("request",id(600+n)).update();
            }
        });
    }
    static void source(int n,String platform) {
        admin.sql("insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) values(:id,:owner,:platform,:url,:type)")
            .param("id",id(300+n)).param("owner",OWNER).param("platform",platform)
            .param("url",platform.equals("INSTAGRAM")?"https://www.instagram.com/p/fixture"+n+"/":"https://place.map.kakao.com/"+n)
            .param("type",platform.equals("INSTAGRAM")?"POST":"PLACE").update();
    }
    static void seed(int n,String platform,boolean personal) {
        source(n,platform);
        if(!personal) {
            admin.sql("insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at) values(:id,'KAKAO',:provider,:snapshot,'2026-10-05Z','2026-10-05Z')")
                .param("id",id(200+n)).param("provider",String.valueOf(n)).param("snapshot",id(400+n)).update();
            admin.sql("insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,observation_digest,recorded_at,place_name,address_name,longitude,latitude,place_url) values(:id,:place,'2026-10-05Z',1,decode(repeat('00',32),'hex'),'2026-10-05Z',:name,'서울 마포구',127,37,:url)")
                .param("id",id(400+n)).param("place",id(200+n)).param("name","합성 장소 "+n).param("url","https://place.map.kakao.com/"+n).update();
        }
        admin.sql("""
            insert into pinpop.user_place_cards(id,user_id,provider_place_fk,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,
              place_origin,user_confirmed_draft_id,user_confirmed_name,user_confirmed_address,user_confirmed_longitude,user_confirmed_latitude,user_confirmed_at)
            values(:id,:owner,:place,'ACTIVE',:source,'2026-10-05Z','2026-10-05Z','2026-10-05Z',1,:origin,:draft,:name,:address,:longitude,:latitude,:confirmed)
            """).param("id",card(n)).param("owner",OWNER).param("place",personal?null:id(200+n)).param("source",id(300+n))
                .param("origin",personal?"USER_CONFIRMED":"KAKAO").param("draft",personal?id(500+n):null)
                .param("name",personal?"개인 합성 장소":null).param("address",personal?"서울 종로구":null)
                .param("longitude",personal?"127.000000000000000":null).param("latitude",personal?"37.000000000000000":null)
                .param("confirmed",personal?java.sql.Timestamp.from(Instant.parse("2026-10-05T00:00:00Z")):null).update();
        link(n,n,personal);
    }
    static void link(int n,int source,boolean personal) {
        admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,provider_place_fk,provider_snapshot_id,linked_at,ai_annotation,place_origin) values(:card,:source,:owner,:place,:snapshot,'2026-10-05Z',cast(:annotation as jsonb),:origin)")
            .param("card",card(n)).param("source",id(300+source)).param("owner",OWNER).param("place",personal?null:id(200+n)).param("snapshot",personal?null:id(400+n))
            .param("origin",personal?"USER_CONFIRMED":"KAKAO").param("annotation",personal?"{\"schemaVersion\":\"saved-place-card-source-annotation.v3\",\"origin\":\"USER_CONFIRMED\"}":"{\"schemaVersion\":\"saved-place-card-source-annotation.v2\",\"origin\":\"USER_SELECTED\"}").update();
    }
    @AfterAll static void stop() { if(postgres!=null) postgres.stop(); }
    @Test void bothIndependentModesApplyBeforeCountsPagesAndMapRows() {
        for(boolean personal:List.of(false,true)) for(boolean maps:List.of(false,true)) {
            var expected=new HashSet<>(List.of(card(1),card(3))); if(personal)expected.add(card(4)); if(maps)expected.add(card(2));
            var query=new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,personal,maps);
            var library=new JdbcSavedPlaceLibraryRepository(runtime); var count=library.count(query,null,null);
            assertThat(count.activeTotal()).isEqualTo(expected.size()); assertThat(count.counts().total()).isEqualTo(expected.size());
            assertThat(library.list(query,count.week(),null,null,21).stream().map(Item::cardId)).containsExactlyInAnyOrderElementsOf(expected);
            var criteria=new SearchCriteria(SavedPlaceLibrarySearchPolicy.specification(OWNER,null),CategoryFilter.ALL,personal,maps);
            var collection=new JdbcSavedPlaceLibraryQueryAdapter(runtime); var counted=collection.count(new CountRequest(criteria,null));
            assertThat(counted.counts().total()).isEqualTo(expected.size());
            assertThat(collection.list(new ItemRequest(criteria,ExecutionFilter.ALL,counted.week(),null,21)).stream().map(ItemRecord::cardId)).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(new JdbcSavedPlaceMapPreviewQueryAdapter(runtime).list(new ListRequest(OWNER,null,101,personal,true,maps)).stream().map(row->row.cardId())).containsExactlyInAnyOrderElementsOf(expected);
            var first=library.list(query,count.week(),null,null,2);
            assertThat(first).hasSize(2);
            var last=first.getLast();
            var after=new CursorPosition(last.lastSavedAt(),last.cardId(),last.providerSnapshotId());
            var rest=library.list(query,count.week(),after,null,21);
            var paged=new ArrayList<UUID>(); first.forEach(item->paged.add(item.cardId())); rest.forEach(item->paged.add(item.cardId()));
            assertThat(paged).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expected);
            var collectionFirst=collection.list(new ItemRequest(criteria,ExecutionFilter.ALL,counted.week(),null,2));
            var collectionLast=collectionFirst.getLast();
            var collectionRest=collection.list(new ItemRequest(criteria,ExecutionFilter.ALL,counted.week(),collectionLast.position(),21));
            var collectionPaged=new ArrayList<UUID>(); collectionFirst.forEach(item->collectionPaged.add(item.cardId())); collectionRest.forEach(item->collectionPaged.add(item.cardId()));
            assertThat(collectionPaged).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expected);
            if(personal)assertThat(library.keywords(OWNER,card(4),true,maps).keywords()).isEmpty();
        }
        assertThat(new JdbcSavedPlaceMapPreviewQueryAdapter(runtime).list(new ListRequest(OTHER,null,101,true,true,true))).isEmpty();
    }
    @Test void catalogPrivateBranchDoesNotInheritTheKakaoInstagramRequirement() {
        // Catalog-only source fixture; current private save/detail contracts remain Instagram.
        admin.sql("update pinpop.user_sources set platform='KAKAO_MAP', normalized_url='https://place.map.kakao.com/4', resolved_content_type='PLACE' where id=:id")
            .param("id",id(304)).update();
        try {
            var expected=List.of(card(1),card(3),card(4));
            var query=new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,true,false);
            var library=new JdbcSavedPlaceLibraryRepository(runtime);
            var count=library.count(query,null,null);
            assertThat(count.activeTotal()).isEqualTo(3); assertThat(count.counts().total()).isEqualTo(3);
            var items=library.list(query,count.week(),null,null,21);
            assertThat(items).extracting(Item::cardId).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(items.stream().filter(item->item.cardId().equals(card(4))).findFirst().orElseThrow().displayKeywords()).isEmpty();
            var criteria=new SearchCriteria(SavedPlaceLibrarySearchPolicy.specification(OWNER,null),CategoryFilter.ALL,true,false);
            var collection=new JdbcSavedPlaceLibraryQueryAdapter(runtime);
            var counted=collection.count(new CountRequest(criteria,null));
            assertThat(counted.counts().total()).isEqualTo(3);
            assertThat(collection.list(new ItemRequest(criteria,ExecutionFilter.ALL,counted.week(),null,21))).extracting(ItemRecord::cardId).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(library.keywords(OWNER,card(4),true,false).keywords()).isEmpty();
        } finally {
            admin.sql("update pinpop.user_sources set platform='INSTAGRAM', normalized_url='https://www.instagram.com/p/fixture4/', resolved_content_type='POST' where id=:id")
                .param("id",id(304)).update();
        }
    }
    @Test void legacyDetailFiltersMapOnlyAndProjectsSnsRepresentativeForMixed() {
        var inherited=new JdbcSavedPlaceCardQueryAdapter(runtime);
        var v2=new JdbcSavedPlaceCardDetailV2QueryAdapter(runtime,inherited);
        var details=new JdbcSavedPlaceCardDetailV3QueryAdapter(runtime,v2);
        assertThat(details.find(OWNER,card(2))).isEmpty();
        assertThat(details.find(OWNER,card(4))).isPresent();
        var legacy=inherited.findDetail(OWNER,card(3),21).orElseThrow();
        assertThat(legacy.representativeSourceId()).isEqualTo(id(333));
        assertThat(legacy.sources()).allMatch(source->source.platform().equals("INSTAGRAM"));
        var map=inherited.findDetail(OWNER,card(2),21,true).orElseThrow();
        assertThat(map.sources()).allMatch(source->source.platform().equals("KAKAO_MAP")&&source.previewUrl()==null);
        assertThat(details.find(OWNER,card(2),true)).isPresent();
        assertThat(details.find(OTHER,card(2),true)).isEmpty();
        assertThat(details.find(OWNER,card(5),true)).isEmpty();
    }
    @Test void mapVisibilityPreservesHighestUsableKeywordsWithoutChangingPrivateDescriptionPolicy() {
        runtimeTx.executeWithoutResult(status->{
            for(int n:List.of(1,2,3)) {
                profile(n,1,true);
                profile(n,2,false);
            }
            assertProfileKeywords("기존 키워드"); // usable v1 wins over preparing v2
            for(int n:List.of(1,2,3)) {
                runtime.sql("update pinpop.place_enrichment_jobs set status='READY',attempt_count=1,processing_fence=1,terminal_at='2026-10-05T00:00:02Z',updated_at='2026-10-05T00:00:02Z' where id=:id").param("id",id(1000+n*10+2)).update();
                profileSnapshot(n,2,"최신 키워드");
            }
            assertProfileKeywords("최신 키워드");
            status.setRollbackOnly();
        });
    }
    static void profile(int n,int version,boolean ready) {
        runtime.sql("insert into pinpop.place_enrichment_jobs(id,provider_place_fk,enrichment_version,status,requested_at,attempt_count,processing_fence,terminal_at,created_at,updated_at) values(:id,:place,:version,:status,'2026-10-05Z',:attempt,:fence,:terminal,'2026-10-05Z',:updated)")
            .param("id",id(1000+n*10+version)).param("place",id(200+n)).param("version",version).param("status",ready?"READY":"PENDING")
            .param("attempt",ready?1:0).param("fence",ready?1:0).param("terminal",ready?java.sql.Timestamp.from(Instant.parse("2026-10-05T00:00:02Z")):null)
            .param("updated",java.sql.Timestamp.from(Instant.parse(ready?"2026-10-05T00:00:02Z":"2026-10-05T00:00:00Z"))).update();
        if(ready) profileSnapshot(n,version,"기존 키워드");
    }
    static void profileSnapshot(int n,int version,String keyword) {
        runtime.sql("insert into pinpop.place_enrichment_snapshots(id,job_id,provider_place_fk,enrichment_version,status,general_facts_status,business_hours_status,researched_at,created_at,schema_version,summary_policy_version,provider_adapter_version,map_first_metadata) values(:id,:job,:place,:version,'READY','AVAILABLE','NOT_FOUND','2026-10-05T00:00:01Z','2026-10-05T00:00:02Z',:schema,:policy,:adapter,cast(:metadata as jsonb))")
            .param("id",id(2000+n*10+version)).param("job",id(1000+n*10+version)).param("place",id(200+n)).param("version",version)
            .param("schema",version==1?"place-enrichment-snapshot.v1":"place-enrichment-map-first-snapshot.v1")
            .param("policy",version==1?"place-enrichment-summary-policy.v1":"map-first-completion.v1").param("adapter",version==1?"tavily-place-enrichment.v1":"map-first-worker.v1")
            .param("metadata",version==1?"{}":"{\"conflicts\":[],\"warnings\":[]}").update();
        runtime.sql("insert into pinpop.place_enrichment_summary_items(id,snapshot_id,enrichment_version,item_ordinal,topic,template_key,summary_text,keyword_values,created_at) values(:id,:snapshot,:version,0,:topic,:template,:text,:keywords,'2026-10-05T00:00:02Z')")
            .param("id",id(3000+n*10+version)).param("snapshot",id(2000+n*10+version)).param("version",version)
            .param("topic",version==1?"REPRESENTATIVE_MENU":"SIGNATURE_FEATURE").param("template",version==1?"place-summary.representative-menu/v1":"map-first.keyword.v1")
            .param("text",keyword).param("keywords",new String[]{keyword}).update();
    }
    static void assertProfileKeywords(String expected) {
        var library=new JdbcSavedPlaceLibraryRepository(runtime);
        for(boolean personal:List.of(false,true)) for(boolean maps:List.of(false,true)) {
            var query=new Query(OWNER,null,null,Category.ALL,false,Execution.ALL,Sort.RECENT,20,null,personal,maps);
            var count=library.count(query,null,null);
            for(var item:library.list(query,count.week(),null,null,21)) {
                if(item.cardId().equals(card(4))) assertThat(item.displayKeywords()).isEmpty();
                else assertThat(item.displayKeywords()).isEqualTo(personal?List.of():List.of(expected));
            }
            assertCollectionHttp(personal,maps,expected);
            for(var item:new JdbcSavedPlaceMapPreviewQueryAdapter(runtime).list(new ListRequest(OWNER,null,101,personal,true,maps))) {
                var projected=personal?item.selectedKeywords():com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.select(item.providerPlaceId(),item.enrichment(),item.v5Contexts()).values();
                assertThat(projected).isEqualTo(personal?List.of():List.of(expected));
            }
            for(int n:maps?List.of(1,2,3):List.of(1,3)) assertThat(library.keywords(OWNER,card(n),personal,maps).keywords()).isEqualTo(personal?List.of():List.of(expected));
            if(!personal) assertThatThrownBy(()->library.keywords(OWNER,card(4),false,maps)).isInstanceOf(com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository.NotFound.class);
        }
    }
    static void assertCollectionHttp(boolean personal, boolean maps, String expectedKeyword) {
        var reads=new TransactionTemplate(runtimeTx.getTransactionManager());
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reads.setTimeout(2);
        var cursors=new AesGcmSavedPlaceLibraryCursorAdapter(
            SavedPlaceLibraryCursorKeyring.parse("fixture="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"fixture"),
            java.time.Clock.fixed(Instant.parse("2026-10-05T00:00:00Z"),java.time.ZoneOffset.UTC));
        var service=new SavedPlaceLibraryQueryService(new JdbcSavedPlaceLibraryQueryAdapter(runtime),cursors,
            new TransactionTemplateSavedPlaceLibraryReadTransaction(reads),observation->{},System::nanoTime);
        var beans=new StaticListableBeanFactory(); beans.addBean("service",service);
        var controller=new SavedPlaceLibraryController(beans.getBeanProvider(ListSavedPlaceLibraryCardsUseCase.class),
            ()->true,(outcome,reason,duration,count)->{});
        var auth=UsernamePasswordAuthenticationToken.authenticated(new SavedPlaceLibraryRequestPrincipal(OWNER),null,List.of());
        var request=get("/api/v2/saved-place-cards").principal(auth);
        if(personal) request.queryParam("includeUserConfirmed","true");
        if(maps) request.queryParam("includeMapSaved","true");
        try {
            var response=MockMvcBuilders.standaloneSetup(controller).build().perform(request).andReturn().getResponse();
            assertThat(response.getStatus()).withFailMessage(response.getContentAsString()).isEqualTo(200);
            var body=JsonMapper.builder().build().readTree(response.getContentAsByteArray());
            assertThat(body.get("schemaVersion").asString()).isEqualTo(maps?"pinpop-saved-place-card-list.v4":personal?"pinpop-saved-place-card-list.v3":"pinpop-saved-place-card-list.v2");
            var expectedCards=new HashSet<>(List.of(card(1),card(3)));
            if(personal) expectedCards.add(card(4));
            if(maps) expectedCards.add(card(2));
            assertThat(body.at("/counts/total").asInt()).isEqualTo(expectedCards.size());
            var actualCards=new ArrayList<UUID>();
            for(var item:body.get("items")) {
                actualCards.add(UUID.fromString(item.get("cardId").asString()));
                var keywords=new ArrayList<String>();
                for(var keyword:item.get("displayKeywords")) keywords.add(keyword.asString());
                assertThat(keywords).isEqualTo(personal?List.of():List.of(expectedKeyword));
            }
            assertThat(actualCards).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expectedCards);
        } catch(Exception failure) { throw new AssertionError("production collection HTTP request failed",failure); }
    }
    @Test void sourceFreeRecentVisitsFeedsMyHomeAndCourseProjectionWithoutSns() {
        var recent=new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRecentVisitsRepository(runtime).read(OWNER);
        assertThat(recent.totalVisitCount()).isEqualTo(3); // retained REMOVED history still fills My Home footprints
        assertThat(recent.visits()).extracting(v->v.cardId()).containsExactlyInAnyOrder(card(2),card(3));
        assertThat(recent.visits()).extracting(v->v.displayName()).containsExactlyInAnyOrder("합성 장소 2","합성 장소 3");
        assertThat(new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRecentVisitsRepository(runtime).read(OTHER).totalVisitCount()).isZero();
        var course=new com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository(runtime);
        var projected=course.read(OWNER,List.of(card(2),card(3)),false);
        assertThat(projected).hasSize(2).allMatch(c->c.active() && c.preview()==null && c.origin().equals("KAKAO"));
        assertThat(projected).extracting(c->c.name()).containsExactly("합성 장소 2","합성 장소 3");
        assertThat(course.read(OTHER,List.of(card(2),card(3)),false)).isEmpty();
    }
    @Test void oldReadinessAcceptsV19AndNewWriteReadinessRejectsAclOrCatalogDrift() throws Exception {
        assertThat(new SavedPlaceVisitCatalogReadiness(runtime).isReady()).isTrue();
        var readiness=new MapPlaceVisitCatalogReadiness(runtime); assertThat(readiness.isReady()).isTrue();
        admin.sql("grant update on pinpop.user_place_visit_daily_claims to pinpop_auth_runtime").update();
        try { assertThat(readiness.isReady()).isFalse(); } finally { admin.sql("revoke update on pinpop.user_place_visit_daily_claims from pinpop_auth_runtime").update(); }
        admin.sql("alter table pinpop.user_place_visit_daily_claims add column unexpected text").update();
        try { assertThat(readiness.isReady()).isFalse(); } finally { admin.sql("alter table pinpop.user_place_visit_daily_claims drop column unexpected").update(); }
        assertThat(readiness.isReady()).isTrue();
    }
}
