package com.pinpop.savedplacecard.integration;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase;
import com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.bootstrap.neutral.*;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository;
import com.pinpop.placeresolution.application.port.in.*;
import java.util.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;
/** Actual V27 save -> authorized map SQL -> existing route and Shared-compatible flat marker data. */
class NaverNeutralMapIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    static ReadNeutralMapService reader(NaverMapSaveIntegrationTest.Flow f){var db=NaverMapSaveIntegrationTest.database;return new ReadNeutralMapService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),new JdbcSavedPlaceLibraryRepository(db.jdbc),new NeutralMapCursorBridge(()->"test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),()->"test",Clock.systemUTC()),f.access);}
    static ReadNeutralMapUseCase.Query query(NaverMapSaveIntegrationTest.Flow f,String cursor){return new ReadNeutralMapUseCase.Query(f.owner,cursor,true,true,true);}
    @Test void existingRouteReturnsFrozenCategoriesDecimalCoordinatesAndNoKakaoFieldsAndBlocksWholeMixedPage()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            NaverNeutralLibraryIntegrationTest.saveThree(f);var service=reader(f);var db=NaverMapSaveIntegrationTest.database;
            new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)).write(NaverMapSaveIntegrationTest.deadline(),()->new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/private-map/",new com.pinpop.savedplacecard.domain.UserConfirmedPlace(UUID.randomUUID(),"개인 지도 장소","서울 중구 개인 주소","126.900000000000000","37.500000000000000",null),Instant.now()));
            var beans=new StaticListableBeanFactory();beans.addBean("neutral",service);var controller=new com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewController(beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsUseCase.class),ignored->f.owner,()->false);org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralMaps",beans.getBeanProvider(ReadNeutralMapUseCase.class));var mvc=MockMvcBuilders.standaloneSetup(controller).build();String path="/api/v2/saved-place-map-pins?includeUserConfirmed=true&includeAddress=true&includeMapSaved=true";
            assertThat(mvc.perform(MockMvcRequestBuilders.get(path)).andReturn().getResponse().getStatus()).isEqualTo(409);
            var response=mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);assertThat(response.getHeader("Cache-Control")).contains("no-store");var root=JsonMapper.builder().build().readTree(response.getContentAsByteArray());assertThat(root.path("schemaVersion").asString()).isEqualTo("saved-place-map.neutral.v2");assertThat(root.path("items").size()).isEqualTo(4);assertThat(root.path("page").path("limit").asInt()).isEqualTo(100);
            var categories=new HashSet<String>();for(var item:root.path("items")){categories.add(item.path("libraryCategory").asString());assertThat(item.path("category").path("groupCode").isNull()).isTrue();if(item.path("origin").asString().equals("NAVER")){assertThat(item.path("longitude").asString()).isEqualTo("126.987388200000000");assertThat(item.path("place").path("location").path("longitude").asString()).isEqualTo(item.path("longitude").asString());assertThat(item.path("place").path("dataEpoch").asString()).isEqualTo(root.path("dataEpoch").asString());}}
            assertThat(categories).containsExactlyInAnyOrder("CAFE","FOOD","OTHER");String export=System.getenv("PINPOP_NEUTRAL_MAP_EXPORT");if(export!=null)java.nio.file.Files.write(java.nio.file.Path.of(export),response.getContentAsByteArray());
            f.profiles.set(Map.of());var denied=mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(denied.getStatus()).isEqualTo(503);assertThat(denied.getContentAsString()).contains("PLACE_CAPABILITY_UNAVAILABLE").doesNotContain("카페");assertThat(f.dispatches).hasValue(3);assertThat(db.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void missingCoordinatesRemainInLibraryButAreFilteredBeforeMapPagingAndNeverLookedUpOnRead()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var ids=NaverNeutralLibraryIntegrationTest.saveThree(f);var db=NaverMapSaveIntegrationTest.database;var map=reader(f);
            // Synthetic persisted projection fixture: no coordinates, no read-time geocoding is allowed.
            db.admin.sql("update pinpop.place_observations set longitude=null,latitude=null,coordinate_kind=null where id=(select neutral_observation_id from pinpop.user_place_cards where id=:card)").param("card",ids.getFirst()).update();
            assertThat(NaverNeutralLibraryIntegrationTest.reader(f).read(NaverNeutralLibraryIntegrationTest.query(f,"CARD_LIST_V2","ALL",20,null),NaverMapSaveIntegrationTest.deadline()).items()).hasSize(3);var page=map.read(query(f,null),NaverMapSaveIntegrationTest.deadline());assertThat(page.items()).hasSize(2).noneMatch(i->i.cardId().equals(ids.getFirst()));assertThat(f.dispatches).hasValue(3);
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();assertThatThrownBy(()->map.read(query(f,null),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
        }
    }
    @Test void actual101RowPagingUsesNeutralCursorAndRejectsLegacyOwnerEpochAndAddressContext()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            // Storage-only pagination fixture. No aliases/identity keys or additional paid searches are fabricated.
            for(int i=0;i<100;i++){
                UUID identity=UUID.randomUUID(),observation=UUID.randomUUID(),card=UUID.randomUUID(),source=UUID.randomUUID();db.adminTx.executeWithoutResult(status->{db.admin.sql("insert into pinpop.place_identities(id,owner_id,data_epoch,status,created_at,updated_at) select :id,user_id,data_epoch,'PROVISIONAL',saved_at,updated_at from pinpop.user_place_cards where id=:card").param("id",identity).param("card",saved.cardId()).update();
                db.admin.sql("insert into pinpop.place_observations(id,owner_id,data_epoch,place_id,rights_id,evidence_kind,observation_digest,observed_at,name,road_address,lot_address,provider_category_raw,library_category,category_policy_version,longitude,latitude,coordinate_kind,website_url,observed_place_url,created_at) select :observation,o.owner_id,o.data_epoch,:identity,o.rights_id,o.evidence_kind,o.observation_digest,o.observed_at,o.name,o.road_address,o.lot_address,o.provider_category_raw,o.library_category,o.category_policy_version,o.longitude,o.latitude,o.coordinate_kind,o.website_url,o.observed_place_url,o.created_at from pinpop.place_observations o join pinpop.user_place_cards c on c.neutral_observation_id=o.id where c.id=:original").param("observation",observation).param("identity",identity).param("original",saved.cardId()).update();
                db.admin.sql("insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url,source_event_key,data_epoch,neutral_place_id) select :source,user_id,'PINPOP_MAP','PLACE',null,'MAP_SEARCH:'||data_epoch::text||':'||cast(:identity as text),data_epoch,:identity from pinpop.user_place_cards where id=:original").param("source",source).param("identity",identity).param("original",saved.cardId()).update();
                db.admin.sql("insert into pinpop.user_place_cards(id,user_id,place_origin,provider_place_fk,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id) select :card,user_id,'NAVER',null,'ACTIVE',:source,saved_at,last_saved_at,updated_at,1,data_epoch,:identity,:observation,neutral_rights_id from pinpop.user_place_cards where id=:original").param("card",card).param("source",source).param("identity",identity).param("observation",observation).param("original",saved.cardId()).update();
                db.admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,provider_place_fk,provider_snapshot_id,linked_at,ai_annotation,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id) select :card,:source,user_id,'NAVER',null,null,saved_at,'{\"schemaVersion\":\"saved-place-card-source-annotation.neutral.v1\",\"origin\":\"USER_SELECTED\"}'::jsonb,data_epoch,:identity,:observation,neutral_rights_id from pinpop.user_place_cards where id=:original").param("card",card).param("source",source).param("identity",identity).param("observation",observation).param("original",saved.cardId()).update();});
            }
            var map=reader(f);var first=map.read(query(f,null),NaverMapSaveIntegrationTest.deadline());assertThat(first.items()).hasSize(100);assertThat(first.page().nextCursor()).startsWith("ppmp2.test.");var second=map.read(query(f,first.page().nextCursor()),NaverMapSaveIntegrationTest.deadline());assertThat(second.items()).hasSize(1);assertThat(second.page().nextCursor()).isNull();assertThat(first.items()).noneMatch(v->v.cardId().equals(second.items().getFirst().cardId()));
            assertThatThrownBy(()->map.read(new ReadNeutralMapUseCase.Query(f.owner,first.page().nextCursor(),true,false,true),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralMapUseCase.InvalidCursor.class);
            assertThatThrownBy(()->map.read(new ReadNeutralMapUseCase.Query(UUID.randomUUID(),first.page().nextCursor(),true,true,true),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralMapUseCase.InvalidCursor.class);assertThat(f.dispatches).hasValue(1);
        }
    }
}
