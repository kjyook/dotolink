package com.pinpop.savedplacecard.integration;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.neutral.ReadNeutralLibraryService;
import com.pinpop.savedplacecard.bootstrap.neutral.*;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository;
import com.pinpop.placeresolution.application.port.in.*;
import java.util.*;
import java.time.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;

/** Actual signed observations -> min-privilege SQL counts/pages -> all three existing HTTP URI shells. */
class NaverNeutralLibraryIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    static ReadNeutralLibraryService reader(NaverMapSaveIntegrationTest.Flow f){var db=NaverMapSaveIntegrationTest.database;return new ReadNeutralLibraryService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),new JdbcSavedPlaceLibraryRepository(db.jdbc),new NeutralLibraryCursorBridge(()->"test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),()->"test",Clock.systemUTC()),f.access);}
    static ReadNeutralLibraryUseCase.Query query(NaverMapSaveIntegrationTest.Flow f,String family,String category,int limit,String cursor){return new ReadNeutralLibraryUseCase.Query(f.owner,family,null,category,"ALL","RECENT",false,limit,cursor,true,true,null);}
    static List<UUID> saveThree(NaverMapSaveIntegrationTest.Flow f)throws Exception{
        return saveCategories(f, List.of(List.of("가 카페", "카페,디저트>카페"),
                List.of("나 식당", "음식점>한식"), List.of("다 상점", "생활>문구")));
    }
    static List<UUID> saveCategories(NaverMapSaveIntegrationTest.Flow f, List<List<String>> categories) throws Exception {
        var next=new AtomicReference<>(categories.getFirst());f.server.removeContext("/search/v1/local");f.server.createContext("/search/v1/local",exchange->{f.dispatches.incrementAndGet();var current=next.get();byte[] body=JsonMapper.builder().build().writeValueAsBytes(Map.of("items",List.of(Map.of("title",current.getFirst(),"category",current.getLast(),"roadAddress","서울특별시 중구 세종대로 1","address","서울 중구 태평로1가 1","mapx","1269873882","mapy","375666103"))));exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});
        var ids=new ArrayList<UUID>();for(var pair:categories){next.set(pair);var search=f.search();var candidate=(NaverPlaceCandidate)search.results().getFirst();ids.add(f.save(f.compose(search,candidate),candidate,UUID.randomUUID().toString()).cardId());}return ids;
    }
    @Test void reducedStoredFieldsCannotHideBehindAnotherCardsBroaderRights()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var cards=saveThree(f);var db=NaverMapSaveIntegrationTest.database;var service=reader(f);
            UUID rights=db.admin.sql("select neutral_rights_id from pinpop.user_place_cards where id=:card").param("card",cards.getFirst()).query(UUID.class).single();
            String original=db.admin.sql("select bindings::text from pinpop.place_observation_rights where id=:id").param("id",rights).query(String.class).single();
            for(String field:List.of("name","roadAddress","lotAddress","coordinate","providerCategoryRaw","libraryCategory","identityKey")){
                db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(cast(:original as jsonb),'{0,effectiveFieldAllowlist}',(cast(:original as jsonb)->0->'effectiveFieldAllowlist')-:field) where id=:id").param("original",original).param("field",field).param("id",rights).update();
                assertThatThrownBy(()->f.reader.read(f.owner,cards.getFirst(),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
                for(String reader:List.of("CARD_LIST_V2","LIBRARY_UX","MAP_PREVIEW"))assertThatThrownBy(()->service.read(query(f,reader,"OTHER",1,null),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
            }
            db.admin.sql("update pinpop.place_observation_rights set bindings=cast(:original as jsonb) where id=:id").param("original",original).param("id",rights).update();
            assertThat(f.reader.read(f.owner,cards.getFirst(),NaverMapSaveIntegrationTest.deadline())).isPresent();assertThat(service.read(query(f,"CARD_LIST_V2","ALL",20,null),NaverMapSaveIntegrationTest.deadline()).items()).hasSize(3);
        }
    }
    @Test void frozenFiveCategoriesAndOtherCountAndKeysetPagesAgreeAndBindCursorToFamilyEpochAndFilters()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            saveThree(f);var service=reader(f);
            for(String family:List.of("CARD_LIST_V1","CARD_LIST_V2","LIBRARY_UX")){
                var all=service.read(query(f,family,"ALL",1,null),NaverMapSaveIntegrationTest.deadline());assertThat(all.counts().total()).isEqualTo(3);assertThat(all.library().activeTotal()).isEqualTo(3);assertThat(all.items()).hasSize(1);assertThat(all.page().nextCursor()).isNotNull();
                var seen=new HashSet<String>();var page=all;for(int i=0;i<3;i++){assertThat(seen.add(page.items().getFirst().libraryCategory())).isTrue();var item=page.items().getFirst();assertThat(item.place().category().groupCode()).isNull();assertThat(item.category().groupCode()).isNull();assertThat(item.address().kind()).isEqualTo("NAVER");assertThat(item.place().dataEpoch()).isEqualTo(all.dataEpoch());if(i<2)page=service.read(query(f,family,"ALL",1,page.page().nextCursor()),NaverMapSaveIntegrationTest.deadline());}assertThat(page.page().nextCursor()).isNull();assertThat(seen).containsExactlyInAnyOrder("CAFE","FOOD","OTHER");
                String cursor=all.page().nextCursor();assertThatThrownBy(()->service.read(query(f,family,"CAFE",1,cursor),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
                String other=family.equals("CARD_LIST_V1")?"CARD_LIST_V2":"CARD_LIST_V1";assertThatThrownBy(()->service.read(query(f,other,"ALL",1,cursor),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
            }
            for(String category:List.of("CAFE","FOOD","OTHER")){var page=service.read(query(f,"CARD_LIST_V2",category,20,null),NaverMapSaveIntegrationTest.deadline());assertThat(page.counts().total()).isEqualTo(1);assertThat(page.items().getFirst().libraryCategory()).isEqualTo(category);}
            assertThat(f.dispatches).hasValue(3);assertThat(NaverMapSaveIntegrationTest.database.count("provider_places")).isZero();assertThat(NaverMapSaveIntegrationTest.database.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void unchangedCommitmentRejectsReorderedFieldsForCurrentAndHistoricalRowsBeforeScopeAggregation()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var ids=saveThree(f);UUID card=ids.get(2);assertThat(NaverNeutralVisitIntegrationTest.save(f)).isEqualTo(card);var db=NaverMapSaveIntegrationTest.database;
            NaverNeutralRecentVisitsIntegrationTest.seed(f.owner,card,1,0);NaverNeutralRecentVisitsIntegrationTest.seed(f.owner,ids.get(1),12,10);
            var recent=NaverNeutralRecentVisitsIntegrationTest.service(f);assertThat(((com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase.Result.Success)recent.read(f.owner,"neutral-v2")).visits()).allSatisfy(v->assertThat(v.cardId()).isEqualTo(ids.get(1)));
            var targets=db.admin.sql("select neutral_rights_id from pinpop.user_place_cards where id=:card union select neutral_rights_id from pinpop.user_place_card_sources where card_id=:card").param("card",card).query(UUID.class).list();assertThat(targets).hasSize(2);
            for(UUID rights:targets){
                String original=db.admin.sql("select bindings::text from pinpop.place_observation_rights where id=:id").param("id",rights).query(String.class).single();
                db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,effectiveFieldAllowlist}',(select jsonb_agg(value order by ordinal desc) from jsonb_array_elements(bindings->0->'effectiveFieldAllowlist') with ordinality fields(value,ordinal))) where id=:id").param("id",rights).update();
                assertThatThrownBy(()->reader(f).read(query(f,"CARD_LIST_V2","CAFE",1,null),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
                assertThatThrownBy(()->NaverNeutralMapIntegrationTest.reader(f).read(NaverNeutralMapIntegrationTest.query(f,null),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
                assertThat(recent.read(f.owner,"neutral-v2")).isEqualTo(new com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase.Result.Failure(com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE));
                db.admin.sql("update pinpop.place_observation_rights set bindings=cast(:bindings as jsonb) where id=:id").param("bindings",original).param("id",rights).update();
                assertThat(reader(f).read(query(f,"CARD_LIST_V2","CAFE",1,null),NaverMapSaveIntegrationTest.deadline()).items()).hasSize(1);
                assertThat(recent.read(f.owner,"neutral-v2")).isInstanceOf(com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase.Result.Success.class);
            }
            assertThat(f.dispatches).hasValue(4);
        }
    }
    @Test void nameSortRegionAndSearchUseTheSameStoredObservationAndNeverNeedProducerOrKakao()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var ids=saveThree(f);var service=reader(f);var db=NaverMapSaveIntegrationTest.database;f.producer.set(false);db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            var first=service.read(new ReadNeutralLibraryUseCase.Query(f.owner,"LIBRARY_UX",null,"ALL","ALL","NAME",false,1,null,true,true,null),NaverMapSaveIntegrationTest.deadline());assertThat(first.items().getFirst().displayName()).isEqualTo("가 카페");
            var second=service.read(new ReadNeutralLibraryUseCase.Query(f.owner,"LIBRARY_UX",null,"ALL","ALL","NAME",false,1,first.page().nextCursor(),true,true,null),NaverMapSaveIntegrationTest.deadline());assertThat(second.items().getFirst().displayName()).isEqualTo("나 식당");
            var searched=service.read(new ReadNeutralLibraryUseCase.Query(f.owner,"CARD_LIST_V2","식당","ALL","ALL","RECENT",false,20,null,true,true,null),NaverMapSaveIntegrationTest.deadline());assertThat(searched.counts().total()).isEqualTo(1);assertThat(searched.items().getFirst().cardId()).isEqualTo(ids.get(1));
            for(String region:List.of("SEOUL","DAEGU")){var page=service.read(new ReadNeutralLibraryUseCase.Query(f.owner,"CARD_LIST_V1",null,"ALL","ALL","RECENT",false,1,null,true,true,region),NaverMapSaveIntegrationTest.deadline());assertThat(page.counts().total()).isEqualTo(region.equals("SEOUL")?3:0);if(region.equals("SEOUL"))assertThatThrownBy(()->service.read(new ReadNeutralLibraryUseCase.Query(f.owner,"CARD_LIST_V1",null,"ALL","ALL","RECENT",false,1,page.page().nextCursor(),true,true,"DAEGU"),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);}
            db.admin.sql("delete from pinpop.place_observations where id=(select neutral_observation_id from pinpop.user_place_cards where id=:card)").param("card",ids.getFirst()).update();assertThatThrownBy(()->service.read(query(f,"CARD_LIST_V2","OTHER",1,null),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);assertThat(f.dispatches).hasValue(3);
        }
    }
    @Test void rightsForAnOffPageCardBlockTheEntireMixedReadBeforeCountOrProjectionAndPrivateOnlyStaysIndependent()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var ids=saveThree(f);var service=reader(f);var db=NaverMapSaveIntegrationTest.database;
            db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=(select neutral_rights_id from pinpop.user_place_card_sources where card_id=:card limit 1)").param("digest","b".repeat(64)).param("card",ids.getFirst()).update();
            assertThatThrownBy(()->service.read(query(f,"CARD_LIST_V2","OTHER",1,null),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where user_id=:owner").param("owner",f.owner).update();
            var tx=new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));tx.write(NaverMapSaveIntegrationTest.deadline(),()->new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/private-only/",new com.pinpop.savedplacecard.domain.UserConfirmedPlace(UUID.randomUUID(),"내 장소","서울 중구 내 주소","126.900000000000000","37.500000000000000",null),Instant.now()));
            f.profiles.set(Map.of());var personal=service.read(query(f,"CARD_LIST_V2","ALL",20,null),NaverMapSaveIntegrationTest.deadline());assertThat(personal.items()).hasSize(1);assertThat(personal.items().getFirst().origin()).isEqualTo("USER_CONFIRMED");assertThat(personal.items().getFirst().place()).isNull();assertThat(personal.items().getFirst().address().road()).isNull();assertThat(f.dispatches).hasValue(3);
        }
    }
    @Test void neutralFavoriteRemovalAndKeywordRoutesReuseReceiptsButCheckRightsBeforeReplay()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var candidate=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,candidate),candidate,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            var mutator=new com.pinpop.savedplacecard.application.service.neutral.NeutralLibraryCardService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc),f.reader,new JdbcSavedPlaceLibraryRepository(db.jdbc),()->true);
            var beans=new StaticListableBeanFactory();beans.addBean("neutral",f.reader);beans.addBean("mutator",mutator);var controller=new com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryController(beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.class),()->false,(a,b,c,d,e)->{});org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralCards",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralMutations",beans.getBeanProvider(NeutralLibraryCardUseCase.class));
            var mvc=MockMvcBuilders.standaloneSetup(controller).build();var auth=UsernamePasswordAuthenticationToken.authenticated(new com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestPrincipal(f.owner),null,List.of());String base="/api/v2/saved-place-library/cards/"+saved.cardId();
            assertThat(mvc.perform(MockMvcRequestBuilders.get(base+"/favorite").principal(auth)).andReturn().getResponse().getStatus()).isEqualTo(409);
            assertThat(mvc.perform(MockMvcRequestBuilders.get(base+"/favorite").principal(auth).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse().getStatus()).isEqualTo(200);
            var keywords=mvc.perform(MockMvcRequestBuilders.get(base+"/keywords?includeMapSaved=true").principal(auth).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(keywords.getStatus()).as(keywords.getContentAsString()).isEqualTo(200);assertThat(JsonMapper.builder().build().readTree(keywords.getContentAsByteArray()).path("keywords").size()).isZero();
            String key=UUID.randomUUID().toString(),etag="\"pplc1."+saved.cardId()+".1\"";
            for(int i=0;i<2;i++){var response=mvc.perform(MockMvcRequestBuilders.put(base+"/favorite").principal(auth).header(PlaceContractHeader.NAME,"neutral-v2").header("Idempotency-Key",key).header("If-Match",etag).contentType("application/json").content("{\"favorite\":true}")).andReturn().getResponse();assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);assertThat(JsonMapper.builder().build().readTree(response.getContentAsByteArray()).path("revision").asLong()).isEqualTo(2);}
            f.profiles.set(Map.of());var denied=mvc.perform(MockMvcRequestBuilders.put(base+"/favorite").principal(auth).header(PlaceContractHeader.NAME,"neutral-v2").header("Idempotency-Key",key).header("If-Match",etag).contentType("application/json").content("{\"favorite\":true}")).andReturn().getResponse();assertThat(denied.getStatus()).isEqualTo(503);assertThat(denied.getContentAsString()).contains("PLACE_CAPABILITY_UNAVAILABLE");f.profiles.set(f.configuredProfiles);
            String removal=UUID.randomUUID().toString();for(int i=0;i<2;i++){var response=mvc.perform(MockMvcRequestBuilders.delete(base).principal(auth).header(PlaceContractHeader.NAME,"neutral-v2").header("Idempotency-Key",removal).header("If-Match","\"pplc1."+saved.cardId()+".2\"")).andReturn().getResponse();assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);assertThat(JsonMapper.builder().build().readTree(response.getContentAsByteArray()).path("revision").asLong()).isEqualTo(3);}
            assertThat(mvc.perform(MockMvcRequestBuilders.get(base+"/keywords").principal(auth).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse().getStatus()).isEqualTo(404);assertThat(f.dispatches).hasValue(1);assertThat(db.count("saved_place_library_mutation_requests")).isEqualTo(2);
        }
    }
    @Test void revokedHistoricalSourceBlocksSingleCardReadsAndMutationsBeforeSideEffects()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var first=f.search();var candidate=(NaverPlaceCandidate)first.results().getFirst();var saved=f.save(f.compose(first,candidate),candidate,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            var next=f.search();var latest=(NaverPlaceCandidate)next.results().getFirst();assertThat(f.save(f.compose(next,latest),latest,UUID.randomUUID().toString()).cardId()).isEqualTo(saved.cardId());
            UUID current=db.admin.sql("select neutral_rights_id from pinpop.user_place_cards where id=:card").param("card",saved.cardId()).query(UUID.class).single();
            UUID historical=db.admin.sql("select neutral_rights_id from pinpop.user_place_card_sources where card_id=:card").param("card",saved.cardId()).query(UUID.class).single();assertThat(historical).isNotEqualTo(current);
            db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=:rights").param("digest","b".repeat(64)).param("rights",historical).update();
            var mutator=new com.pinpop.savedplacecard.application.service.neutral.NeutralLibraryCardService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc),f.reader,new JdbcSavedPlaceLibraryRepository(db.jdbc),()->true);
            for(org.assertj.core.api.ThrowableAssert.ThrowingCallable read:List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                    ()->f.reader.read(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()),
                    ()->f.reader.detail(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()),
                    ()->f.reader.keywords(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()),
                    ()->f.reader.requireAccess(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()),
                    ()->mutator.favoriteState(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline())))
                assertThatThrownBy(read).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
            for(Boolean favorite:Arrays.asList(Boolean.TRUE,null)){
                var command=new com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.MutationCommand(f.owner,saved.cardId(),2,UUID.randomUUID(),favorite);
                assertThatThrownBy(()->mutator.mutate(command,NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
            }
            assertThat(db.admin.sql("select revision from pinpop.user_place_cards where id=:card").param("card",saved.cardId()).query(Long.class).single()).isEqualTo(2);
            assertThat(db.count("saved_place_library_mutation_requests")).isZero();assertThat(f.dispatches).hasValue(2);
        }
    }
    @Test void archiveVenueGetUsesStoredObservationsForCountsPagesAndRequestScope() throws Exception {
        try (var f = new NaverMapSaveIntegrationTest.Flow()) {
            var cards = saveCategories(f, List.of(
                    List.of("가 호텔", "숙박 > 관광호텔 >"),
                    List.of("나 호텔", "숙박 >\u00a0비즈니스호텔\u3000"),
                    List.of("다 전망대", "여행,명소>전망대"),
                    List.of("라 당구장", "스포츠,오락>당구장"),
                    List.of("마 호텔용품점", "생활>호텔용품"),
                    List.of("바 숙박", "숙박>모텔"),
                    List.of("사 복합 장소", "여행,명소>호텔"),
                    List.of("아 전시관", "여행,명소>전시관")));
            var db = NaverMapSaveIntegrationTest.database;
            db.admin.sql("update pinpop.user_place_cards set is_favorite=true where id=:card")
                    .param("card", cards.get(1)).update();
            var tx = new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));
            tx.write(NaverMapSaveIntegrationTest.deadline(), () ->
                    new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc)
                            .privateCard(f.owner, "https://www.instagram.com/p/private-hotel/",
                                    new com.pinpop.savedplacecard.domain.UserConfirmedPlace(UUID.randomUUID(),
                                            "수동 호텔", "서울 중구 내 주소", "126.900000000000000", "37.500000000000000", null),
                                    Instant.now()));

            var beans = new StaticListableBeanFactory();
            beans.addBean("neutral", reader(f));
            var controller = new com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryController(
                    beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.class),
                    () -> false, (a,b,c,d,e) -> {});
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller, "neutralLibraries",
                    beans.getBeanProvider(ReadNeutralLibraryUseCase.class));
            var mvc = MockMvcBuilders.standaloneSetup(controller).build();
            var all = venueResponse(mvc, f.owner, "neutral-v2", "category=ALL");
            assertThat(all.getHeader("X-PinPop-Library-Filters")).isEqualTo("venue-v1");
            var allPage = page(all);
            assertThat(allPage.required("query").required("category").asString()).isEqualTo("ALL");
            assertThat(allPage.required("items").size()).isEqualTo(9);

            var hotels = page(venueResponse(mvc, f.owner, "neutral-v2", "category=HOTEL&sort=NAME&limit=1"));
            assertThat(hotels.required("query").required("category").asString()).isEqualTo("HOTEL");
            assertThat(hotels.required("counts").required("total").asLong()).isEqualTo(2);
            assertThat(hotels.required("library").required("activeTotal").asLong()).isEqualTo(9);
            var first = hotels.required("items").get(0);
            assertThat(first.required("cardId").asString()).isEqualTo(cards.getFirst().toString());
            assertThat(first.required("libraryCategory").asString()).isEqualTo("OTHER");
            assertThat(first.required("place").required("libraryCategory").asString()).isEqualTo("OTHER");
            String cursor = hotels.required("page").required("nextCursor").asString();
            var next = page(venueResponse(mvc, f.owner, "neutral-v2", "category=HOTEL&sort=NAME&limit=1&cursor=" + cursor));
            assertThat(next.required("items").get(0).required("cardId").asString()).isEqualTo(cards.get(1).toString());
            assertThat(next.required("page").required("nextCursor").isNull()).isTrue();
            for (String category : List.of("ALL", "LEISURE")) {
                var rejected = venueResponse(mvc, f.owner, "neutral-v2", "category=" + category + "&sort=NAME&limit=1&cursor=" + cursor);
                assertThat(rejected.getStatus()).isEqualTo(400);
                assertThat(rejected.getContentAsString()).contains("PLACE_CARD_CURSOR_INVALID");
                assertThat(rejected.getHeader("X-PinPop-Library-Filters")).isNull();
            }
            var leisure = page(venueResponse(mvc, f.owner, "neutral-v2", "category=LEISURE"));
            assertThat(leisure.required("counts").required("total").asLong()).isEqualTo(2);
            assertThat(leisure.required("items")).extracting(item -> item.required("cardId").asString())
                    .containsExactlyInAnyOrder(cards.get(2).toString(), cards.get(3).toString());
            var searched = page(venueResponse(mvc, f.owner, "neutral-v2",
                    "category=HOTEL&favoriteOnly=true&q=%ED%98%B8%ED%85%94"));
            assertThat(searched.required("counts").required("total").asLong()).isEqualTo(1);
            assertThat(searched.required("items").get(0).required("cardId").asString()).isEqualTo(cards.get(1).toString());
            var recent = page(venueResponse(mvc, f.owner, "neutral-v2", "category=HOTEL&sort=RECENT&limit=1"));
            assertThat(recent.required("items").get(0).required("cardId").asString()).isEqualTo(cards.get(1).toString());

            var oldContract = venueResponse(mvc, f.owner, "neutral-v1", "category=LEISURE");
            assertThat(oldContract.getStatus()).isEqualTo(400);
            assertThat(oldContract.getContentAsString()).contains("PLACE_CARD_QUERY_INVALID");
            assertThat(oldContract.getHeader("X-PinPop-Library-Filters")).isNull();
            var otherOwner = UUID.randomUUID();
            db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())")
                    .param("id", otherOwner).update();
            var empty = page(venueResponse(mvc, otherOwner, "neutral-v2", "category=HOTEL"));
            assertThat(empty.required("counts").required("total").asLong()).isZero();
            var crossOwner = venueResponse(mvc, otherOwner, "neutral-v2", "category=HOTEL&sort=NAME&limit=1&cursor=" + cursor);
            assertThat(crossOwner.getContentAsString()).contains("PLACE_CARD_CURSOR_INVALID");

            f.profiles.set(Map.of());
            var denied = venueResponse(mvc, f.owner, "neutral-v2", "category=HOTEL");
            assertThat(denied.getStatus()).isEqualTo(503);
            assertThat(denied.getContentAsString()).doesNotContain("counts", "호텔");
            assertThat(denied.getHeader("X-PinPop-Library-Filters")).isNull();
            assertThat(f.dispatches).hasValue(8);
        }
    }

    private static org.springframework.mock.web.MockHttpServletResponse venueResponse(
            org.springframework.test.web.servlet.MockMvc mvc, UUID owner, String contract, String query) throws Exception {
        var principal = new com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestPrincipal(owner);
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
        var uri = java.net.URI.create("/api/v2/saved-place-library?includeMapSaved=true&includeUserConfirmed=true&" + query);
        return mvc.perform(MockMvcRequestBuilders.get(uri).principal(authentication)
                .header(PlaceContractHeader.NAME, contract)).andReturn().getResponse();
    }

    private static tools.jackson.databind.JsonNode page(org.springframework.mock.web.MockHttpServletResponse response) {
        assertThat(response.getStatus()).as("%s", new String(response.getContentAsByteArray(),
                java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        return JsonMapper.builder().build().readTree(response.getContentAsByteArray());
    }

    @Test void actualUriNegotiationRejectsRawGroupsAndOtherUxTabWithoutAcquiringLegacyGraph()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            saveThree(f);var beans=new StaticListableBeanFactory();beans.addBean("neutral",reader(f));
            var v1=new com.pinpop.savedplacecard.api.query.SavedPlaceCardQueryController(beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailUseCase.class),beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsUseCase.class),ignored->f.owner);
            var v2=new com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryController(beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsUseCase.class),()->false,(a,b,c,d)->{});
            var ux=new com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryController(beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.class),()->false,(a,b,c,d,e)->{});
            for(Object shell:List.of(v1,v2,ux))org.springframework.test.util.ReflectionTestUtils.invokeMethod(shell,"neutralLibraries",beans.getBeanProvider(ReadNeutralLibraryUseCase.class));var mvc=MockMvcBuilders.standaloneSetup(v1,v2,ux).build();
            for(String path:List.of("/api/v1/saved-place-cards","/api/v2/saved-place-cards","/api/v2/saved-place-library")){
                Object principal=path.endsWith("library")?new com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestPrincipal(f.owner):new com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryRequestPrincipal(f.owner);var auth=UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of());
                assertThat(mvc.perform(MockMvcRequestBuilders.get(path+"?includeMapSaved=true").principal(auth)).andReturn().getResponse().getStatus()).isEqualTo(409);
                var response=mvc.perform(MockMvcRequestBuilders.get(path+"?includeMapSaved=true&includeUserConfirmed=true").principal(auth).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);var root=JsonMapper.builder().build().readTree(response.getContentAsByteArray());assertThat(root.path("items").size()).isEqualTo(3);assertThat(root.path("counts").path("total").asLong()).isEqualTo(3);assertThat(response.getHeader("Cache-Control")).contains("no-store");
                String export=System.getenv("PINPOP_NEUTRAL_LIBRARY_EXPORT");if(export!=null)java.nio.file.Files.write(java.nio.file.Path.of(export),response.getContentAsByteArray());
                if (!path.endsWith("library")) {
                    assertThat(response.getHeader("X-PinPop-Library-Filters")).isNull();
                    var wrongFamily = mvc.perform(MockMvcRequestBuilders.get(path + "?libraryCategory=HOTEL")
                            .principal(auth).header(PlaceContractHeader.NAME, "neutral-v2")).andReturn().getResponse();
                    assertThat(wrongFamily.getStatus()).isEqualTo(400);
                    assertThat(wrongFamily.getContentAsString()).contains("PLACE_CARD_QUERY_INVALID");
                }
                String invalid=path.endsWith("library")?"category=OTHER":"categoryGroupCode=CE7";var rejected=mvc.perform(MockMvcRequestBuilders.get(path+"?includeMapSaved=true&"+invalid).principal(auth).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(rejected.getStatus()).isEqualTo(400);
                assertThat(mvc.perform(MockMvcRequestBuilders.get(java.net.URI.create(path+"?q=%FF")).principal(auth).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse().getStatus()).isEqualTo(400);
            }
            f.profiles.set(Map.of());var auth=UsernamePasswordAuthenticationToken.authenticated(new com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryRequestPrincipal(f.owner),null,List.of());var denied=mvc.perform(MockMvcRequestBuilders.get("/api/v2/saved-place-cards?includeMapSaved=true").principal(auth).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(denied.getStatus()).isEqualTo(503);assertThat(denied.getContentAsString()).doesNotContain("카페");assertThat(f.dispatches).hasValue(3);
        }
    }
}
