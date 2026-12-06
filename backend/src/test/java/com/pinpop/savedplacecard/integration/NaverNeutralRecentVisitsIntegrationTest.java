package com.pinpop.savedplacecard.integration;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase;
import com.pinpop.savedplacecard.application.service.libraryux.ReadRecentVisitsService;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRecentVisitsRepository;
import com.pinpop.savedplacecard.bootstrap.libraryux.TransactionTemplateSavedPlaceLibraryTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.port.in.visit.*;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import com.pinpop.savedplacecard.api.libraryux.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

class NaverNeutralRecentVisitsIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    static ReadRecentVisitsService service(NaverMapSaveIntegrationTest.Flow f){var db=NaverMapSaveIntegrationTest.database;var manager=new JdbcTransactionManager(db.runtimeData);var read=new TransactionTemplate(manager);read.setReadOnly(true);read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);read.setTimeout(2);var write=new TransactionTemplate(manager);write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);write.setTimeout(3);return new ReadRecentVisitsService(new JdbcRecentVisitsRepository(db.jdbc),new TransactionTemplateSavedPlaceLibraryTransactions(read,write)).withNeutralAccess(()->f.access);}
    @Test void actualLocationVisitsUseObservedNamesAndWholeRightsButRemovedNaverDoesNotBlockPrivateOnly()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            NaverNeutralVisitIntegrationTest.release();var ids=NaverNeutralLibraryIntegrationTest.saveThree(f);var visits=NaverNeutralVisitIntegrationTest.service(f);for(UUID id:ids)assertThat(visits.mutation().visit(NaverNeutralVisitIntegrationTest.command(f,id,true))).isInstanceOf(LocationVisitUseCase.Recorded.class);
            var service=service(f);assertThat(service.read(f.owner)).isEqualTo(new ReadRecentVisitsUseCase.Result.Failure(ReadRecentVisitsUseCase.Reason.PLACE_CONTRACT_REQUIRED));var read=(ReadRecentVisitsUseCase.Result.Success)service.read(f.owner,"neutral-v2");assertThat(read.totalVisitCount()).isEqualTo(3);assertThat(read.visits()).extracting(ReadRecentVisitsUseCase.Visit::displayName).containsExactlyInAnyOrder("가 카페","나 식당","다 상점");
            var beans=new StaticListableBeanFactory();beans.addBean("recent",service);var ready=new SavedPlaceLibraryAvailability(){public boolean available(){return true;}public boolean recentVisitsAvailable(){return true;}};var mvc=MockMvcBuilders.standaloneSetup(new RecentVisitsController(beans.getBeanProvider(ReadRecentVisitsUseCase.class),ready,(a,b,c,d,e)->{})).build();var auth=UsernamePasswordAuthenticationToken.authenticated(new SavedPlaceLibraryRequestPrincipal(f.owner),null,List.of());String route="/api/v2/saved-place-library/recent-visits";
            assertThat(mvc.perform(MockMvcRequestBuilders.get(route).principal(auth)).andReturn().getResponse().getStatus()).isEqualTo(409);var wire=mvc.perform(MockMvcRequestBuilders.get(route).principal(auth).header("X-PinPop-Place-Contract","neutral-v2")).andReturn().getResponse();assertThat(wire.getStatus()).as(wire.getContentAsString()).isEqualTo(200);assertThat(wire.getContentAsString()).contains("saved-place-library.neutral.v2");String export=System.getenv("PINPOP_NEUTRAL_RECENT_EXPORT");if(export!=null)java.nio.file.Files.write(java.nio.file.Path.of(export),wire.getContentAsByteArray());
            f.profiles.set(Map.of());assertThat(service.read(f.owner,"neutral-v2")).isEqualTo(new ReadRecentVisitsUseCase.Result.Failure(ReadRecentVisitsUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE));assertThat(mvc.perform(MockMvcRequestBuilders.get(route).principal(auth).header("X-PinPop-Place-Contract","neutral-v2")).andReturn().getResponse().getStatus()).isEqualTo(503);
            var db=NaverMapSaveIntegrationTest.database;db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where user_id=:owner").param("owner",f.owner).update();var personal=db.tx.execute(status->new JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/private-recent/",new UserConfirmedPlace(UUID.randomUUID(),"개인 장소","개인 주소","126.987388200000000","37.566610300000000",null),Instant.now()));assertThat(visits.mutation().visit(NaverNeutralVisitIntegrationTest.command(f,personal.cardId(),true))).isInstanceOf(LocationVisitUseCase.Recorded.class);var privateOnly=(ReadRecentVisitsUseCase.Result.Success)service.read(f.owner,"neutral-v2");assertThat(privateOnly.totalVisitCount()).isEqualTo(4);assertThat(privateOnly.visits()).hasSize(1);assertThat(privateOnly.visits().getFirst().displayName()).isEqualTo("개인 장소");assertThat(f.dispatches).hasValue(3);
        }
    }
    @Test void revokedRightsOutsideLatestTenBlockTheCountAndRowsInsteadOfReturningPartialResults()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var ids=NaverNeutralLibraryIntegrationTest.saveThree(f);seed(f.owner,ids.get(0),1,0);seed(f.owner,ids.get(1),12,10);var service=service(f);var first=(ReadRecentVisitsUseCase.Result.Success)service.read(f.owner,"neutral-v2");assertThat(first.totalVisitCount()).isEqualTo(13);assertThat(first.visits()).hasSize(10);assertThat(first.visits()).allSatisfy(v->assertThat(v.cardId()).isEqualTo(ids.get(1)));
            var db=NaverMapSaveIntegrationTest.database;db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=(select neutral_rights_id from pinpop.user_place_cards where id=:card)").param("digest","b".repeat(64)).param("card",ids.getFirst()).update();assertThat(service.read(f.owner,"neutral-v2")).isEqualTo(new ReadRecentVisitsUseCase.Result.Failure(ReadRecentVisitsUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE));assertThat(f.dispatches).hasValue(3);
        }
    }
    static void seed(UUID owner,UUID card,int count,int offset){NaverMapSaveIntegrationTest.database.admin.sql("""
        with ids as(select gen_random_uuid() id,n from generate_series(1,:count)n),requests as(
          insert into pinpop.user_place_visit_mutation_requests(id,user_id,card_id,action,idempotency_key_digest,request_digest,created_at)
          select id,:owner,:card,'MARK_VISITED',decode(md5(id::text)||md5(id::text),'hex'),decode(repeat('19',32),'hex'),timestamptz '2026-10-03 00:00:00+00'+(n+:offset)*interval '1 microsecond' from ids returning id,created_at)
        insert into pinpop.user_place_visit_records(id,user_id,card_id,visited_at,completion_method,mutation_request_id,mutation_action,created_at)
        select id,:owner,:card,created_at,'LOCATION',id,'MARK_VISITED',created_at from requests
        """).param("owner",owner).param("card",card).param("count",count).param("offset",offset).update();}
}
