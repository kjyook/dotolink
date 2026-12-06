package com.pinpop.savedplacecard.integration;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.*;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.*;
import com.pinpop.savedplacecard.application.service.route.walkingv1.*;
import com.pinpop.savedplacecard.bootstrap.route.walkingv1.TransactionTemplateSavedPlaceWalkingRouteReadTransaction;
import com.pinpop.savedplacecard.infrastructure.route.walkingv1.JdbcSavedPlaceWalkingRouteDestinationAdapter;
import com.pinpop.placeresolution.application.port.in.*;
import java.util.*;
import java.time.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;
/** Real stored neutral destination and read transaction; synthetic directions provider, never a paid request. */
class NaverNeutralWalkingIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    static FindSavedPlaceWalkingRouteCommand command(NaverMapSaveIntegrationTest.Flow f,UUID card,boolean neutral){return new FindSavedPlaceWalkingRouteCommand(f.owner,card,126.9,37.5,NaverMapSaveIntegrationTest.deadline(),()->false,neutral?"neutral-v2":null);}
    static FindSavedPlaceWalkingRouteCommand versionedCommand(NaverMapSaveIntegrationTest.Flow f,UUID card,String contract){return new FindSavedPlaceWalkingRouteCommand(f.owner,card,126.9,37.5,NaverMapSaveIntegrationTest.deadline(),()->false,contract);}
    static SavedPlaceWalkingRouteService service(NaverMapSaveIntegrationTest.Flow f,AtomicInteger calls){return service(f,calls,f.reader);}
    static SavedPlaceWalkingRouteService service(NaverMapSaveIntegrationTest.Flow f,AtomicInteger calls,ReadNeutralSavedPlaceUseCase reader){var db=NaverMapSaveIntegrationTest.database;return new SavedPlaceWalkingRouteService(new JdbcSavedPlaceWalkingRouteDestinationAdapter(db.jdbc),new TransactionTemplateSavedPlaceWalkingRouteReadTransaction(new JdbcTransactionManager(db.runtimeData)),request->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();calls.incrementAndGet();return new WalkingDirectionsProvider.Result.Route(100,90,List.of(new WalkingDirectionsProvider.Coordinate(request.originLongitude(),request.originLatitude()),new WalkingDirectionsProvider.Coordinate(request.destinationLongitude(),request.destinationLatitude())));},new ProcessLocalWalkingRouteAdmission(100,1,100),f.coordinator,"Kakao Map",()->reader);}
    @Test void neutralDestinationRequiresHeaderAndRightsAndUsesOriginalWgs84OutsideTransaction()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var calls=new AtomicInteger();var walking=service(f,calls);
            assertThat(walking.find(command(f,saved.cardId(),false))).isInstanceOf(FindSavedPlaceWalkingRouteResult.ContractRequired.class);assertThat(calls).hasValue(0);
            var found=(FindSavedPlaceWalkingRouteResult.Found)walking.find(command(f,saved.cardId(),true));assertThat(found.route().coordinates().getLast().longitude()).isEqualTo(126.9873882);assertThat(found.route().coordinates().getLast().latitude()).isEqualTo(37.5666103);assertThat(calls).hasValue(1);
            f.profiles.set(Map.of());assertThat(walking.find(command(f,saved.cardId(),true))).isInstanceOf(FindSavedPlaceWalkingRouteResult.PlaceCapabilityUnavailable.class);assertThat(calls).hasValue(1);f.profiles.set(f.configuredProfiles);
            NaverMapSaveIntegrationTest.database.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();assertThat(walking.find(command(f,saved.cardId(),true))).isInstanceOf(FindSavedPlaceWalkingRouteResult.DataEpochExpired.class);assertThat(calls).hasValue(1);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void v1CannotReadPublicDestinationButRetainsThePrivatePredecessorAndHttpContract()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());
            var calls=new AtomicInteger();var walking=service(f,calls);
            assertThat(walking.find(versionedCommand(f,saved.cardId(),"neutral-v1"))).isInstanceOf(FindSavedPlaceWalkingRouteResult.ContractRequired.class);
            assertThat(walking.find(new FindSavedPlaceWalkingRouteCommand(f.owner,saved.cardId(),126.9,37.5,NaverMapSaveIntegrationTest.deadline(),()->false,true))).isInstanceOf(FindSavedPlaceWalkingRouteResult.ContractRequired.class);
            var beans=new StaticListableBeanFactory();beans.addBean("reader",f.reader);beans.addBean("walking",walking);
            var controller=new com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteController(beans.getBeanProvider(FindSavedPlaceWalkingRouteUseCase.class),ignored->f.owner,()->true,()->new com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteRequestContext(Duration.ofSeconds(8)),512,1048576);
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));
            var mvc=MockMvcBuilders.standaloneSetup(controller).build();byte[] body=JsonMapper.builder().build().writeValueAsBytes(Map.of("schemaVersion","pinpop-saved-place-walking-route-request.v2","cardId",saved.cardId(),"origin",Map.of("longitude",126.9,"latitude",37.5)));
            assertThat(http(mvc,body,"neutral-v1").getResponse().getStatus()).isEqualTo(409);assertThat(calls).hasValue(0);
            NaverPublicIdentityIntegrationTest.legacy(f.owner);
            NaverMapSaveIntegrationTest.database.admin.sql("update pinpop.place_observations set map_action_evidence_kind=null where owner_id=:owner").param("owner",f.owner).update();
            assertThat(walking.find(versionedCommand(f,saved.cardId(),"neutral-v1"))).isInstanceOf(FindSavedPlaceWalkingRouteResult.Found.class);
            assertThat(http(mvc,body,"neutral-v1").getResponse().getStatus()).isEqualTo(200);assertThat(calls).hasValue(2);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void v1ChecksTheActualProjectionAgainImmediatelyBeforeProviderDispatch()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());
            var publicProjection=f.reader.read(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow();
            NaverPublicIdentityIntegrationTest.legacy(f.owner);
            var privateProjection=f.reader.read(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow();
            var reads=new AtomicInteger();var calls=new AtomicInteger();
            ReadNeutralSavedPlaceUseCase changing=new ReadNeutralSavedPlaceUseCase(){
                public Optional<NeutralSavedPlaceProjection> read(UUID owner,UUID card,long deadline){return Optional.of(reads.incrementAndGet()==1?privateProjection:publicProjection);}
                public boolean contains(UUID owner,UUID card,long deadline){return f.reader.contains(owner,card,deadline);}
                public boolean supportsLegacyContract(UUID owner,UUID card,long deadline){return true;}
            };
            assertThat(service(f,calls,changing).find(versionedCommand(f,saved.cardId(),"neutral-v1"))).isInstanceOf(FindSavedPlaceWalkingRouteResult.ContractRequired.class);
            assertThat(reads).hasValue(2);assertThat(calls).hasValue(0);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void rightsWithdrawnAfterDestinationReadStillBlockTheOnlyProviderDispatch()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var reads=new AtomicInteger();var calls=new AtomicInteger();
            ReadNeutralSavedPlaceUseCase changing=new ReadNeutralSavedPlaceUseCase(){public Optional<NeutralSavedPlaceProjection> read(UUID owner,UUID card,long deadline){var found=f.reader.read(owner,card,deadline);if(reads.incrementAndGet()==1)f.profiles.set(Map.of());return found;}public boolean contains(UUID owner,UUID card,long deadline){return f.reader.contains(owner,card,deadline);}};
            assertThat(service(f,calls,changing).find(command(f,saved.cardId(),true))).isInstanceOf(FindSavedPlaceWalkingRouteResult.PlaceCapabilityUnavailable.class);assertThat(calls).hasValue(0);assertThat(reads).hasValue(1);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void unavailableCoordinatesNeverCallDirectionsAndPrivateDestinationRemainsIndependentOfNaverRights()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;var calls=new AtomicInteger();var walking=service(f,calls);
            db.admin.sql("update pinpop.place_observations set longitude=null,latitude=null,coordinate_kind=null where id=(select neutral_observation_id from pinpop.user_place_cards where id=:card)").param("card",saved.cardId()).update();assertThat(walking.find(command(f,saved.cardId(),true))).isInstanceOf(FindSavedPlaceWalkingRouteResult.NotFound.class);assertThat(calls).hasValue(0);
            var personal=new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)).write(NaverMapSaveIntegrationTest.deadline(),()->new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/private-walking/",new com.pinpop.savedplacecard.domain.UserConfirmedPlace(UUID.randomUUID(),"개인 목적지","개인 주소","127.100000000000000","37.600000000000000",null),Instant.now()));
            f.profiles.set(Map.of());var found=(FindSavedPlaceWalkingRouteResult.Found)walking.find(command(f,personal.cardId(),true));assertThat(found.route().coordinates().getLast().longitude()).isEqualTo(127.1);assertThat(calls).hasValue(1);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void neutralLegacyDestinationCannotReachTheProviderButMissingRemainsNotFound()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            UUID legacy=NaverMapSaveIntegrationTest.seedLegacyCard(f.owner);var calls=new AtomicInteger();var walking=service(f,calls);
            assertThat(walking.find(command(f,legacy,true))).isInstanceOf(FindSavedPlaceWalkingRouteResult.DataEpochExpired.class);assertThat(calls).hasValue(0);
            assertThat(walking.find(command(f,UUID.randomUUID(),true))).isInstanceOf(FindSavedPlaceWalkingRouteResult.NotFound.class);assertThat(calls).hasValue(0);
            assertThat(walking.find(command(f,legacy,false))).isInstanceOf(FindSavedPlaceWalkingRouteResult.Found.class);assertThat(calls).hasValue(1);assertThat(f.dispatches).hasValue(0);
        }
    }
    @Test void existingHttpRouteReturnsOnlyV2RouteAndNeverDestinationCategoryOrEnrichment()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var calls=new AtomicInteger();var beans=new StaticListableBeanFactory();beans.addBean("reader",f.reader);beans.addBean("walking",service(f,calls));
            var controller=new com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteController(beans.getBeanProvider(FindSavedPlaceWalkingRouteUseCase.class),ignored->f.owner,()->true,()->new com.pinpop.savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteRequestContext(Duration.ofSeconds(8)),512,1048576);org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));var mvc=MockMvcBuilders.standaloneSetup(controller).build();byte[] body=JsonMapper.builder().build().writeValueAsBytes(Map.of("schemaVersion","pinpop-saved-place-walking-route-request.v2","cardId",saved.cardId(),"origin",Map.of("longitude",126.9,"latitude",37.5)));
            assertThat(http(mvc,body,false).getResponse().getStatus()).isEqualTo(409);assertThat(calls).hasValue(0);var response=http(mvc,body,true).getResponse();assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);var root=JsonMapper.builder().build().readTree(response.getContentAsByteArray());assertThat(root.size()).isEqualTo(2);assertThat(root.path("schemaVersion").asString()).isEqualTo("pinpop-saved-place-walking-route.v2");assertThat(root.has("place")).isFalse();assertThat(root.has("destination")).isFalse();assertThat(root.path("route").path("geometry").path("coordinates").get(1).get(0).asDouble()).isEqualTo(126.9873882);
            String export=System.getenv("PINPOP_NEUTRAL_WALKING_EXPORT");if(export!=null)java.nio.file.Files.write(java.nio.file.Path.of(export),response.getContentAsByteArray());f.profiles.set(Map.of());var denied=http(mvc,body,true).getResponse();assertThat(denied.getStatus()).isEqualTo(503);assertThat(denied.getContentAsString()).contains("PLACE_CAPABILITY_UNAVAILABLE");assertThat(calls).hasValue(1);assertThat(f.dispatches).hasValue(1);
        }
    }
    static org.springframework.test.web.servlet.MvcResult http(org.springframework.test.web.servlet.MockMvc mvc,byte[] body,boolean header)throws Exception{return http(mvc,body,header?"neutral-v2":null);}
    static org.springframework.test.web.servlet.MvcResult http(org.springframework.test.web.servlet.MockMvc mvc,byte[] body,String contract)throws Exception{var request=MockMvcRequestBuilders.post("/api/v2/saved-place-walking-routes").contentType("application/json").content(body);if(contract!=null)request.header(PlaceContractHeader.NAME,contract);var result=mvc.perform(request).andReturn();if(!result.getRequest().isAsyncStarted())return result;result.getAsyncResult(10000);return mvc.perform(MockMvcRequestBuilders.asyncDispatch(result)).andReturn();}
}
