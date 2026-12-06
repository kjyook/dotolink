package com.pinpop.savedplacecard.integration;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.query.*;
import com.pinpop.savedplacecard.api.query.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;

/** Actual saved observation -> all existing detail URI shells, with the old enrichment graph absent. */
class NaverNeutralDetailIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    @Test void rootlessPublicMarkerOutlivesCacheTtlButNeverOutlivesItsPrivateRights()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var profiles=new EnumMap<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Source,com.pinpop.placeresolution.application.service.NeutralPlaceAccessService.Configuration>(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Source.class);
            for(var entry:f.profiles.get().entrySet()){var config=entry.getValue();var p=config.profile();profiles.put(entry.getKey(),new com.pinpop.placeresolution.application.service.NeutralPlaceAccessService.Configuration(new com.pinpop.placeidentity.application.port.in.PlaceRightsProfile(p.source(),p.id(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.capabilities(),p.fieldAllowlist(),p.validFrom(),p.validUntil().plusSeconds(259200),p.retentionDeadline().plusSeconds(345600),p.deletionObligation(),false,false),config.account(),config.app()));}f.profiles.set(Map.copyOf(profiles));
            var search=f.search();var candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,candidate),candidate,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            db.adminTx.executeWithoutResult(tx->db.admin.sql("delete from pinpop.naver_public_places").update());
            assertThat(db.admin.sql("select public_place_id is null from pinpop.place_identities where owner_id=:owner").param("owner",f.owner).query(Boolean.class).single()).isTrue();assertThat(db.admin.sql("select public_observation_id is null and identity_scheme='NAVER_LOCAL_PUBLIC_V1' from pinpop.place_observations where owner_id=:owner").param("owner",f.owner).query(Boolean.class).single()).isTrue();
            var access=new com.pinpop.placeresolution.application.service.NeutralPlaceAccessService(new com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore(new org.springframework.jdbc.core.JdbcTemplate(db.runtimeData)),f.profiles::get,()->false,java.time.Clock.fixed(java.time.Instant.now().plusSeconds(90000),java.time.ZoneOffset.UTC));
            var reader=new com.pinpop.savedplacecard.application.service.neutral.ReadNeutralSavedPlaceService(new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(new org.springframework.jdbc.support.JdbcTransactionManager(db.runtimeData)),new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc),access);
            var beans=new StaticListableBeanFactory();beans.addBean("neutral",reader);var controller=new SavedPlaceCardQueryController(beans.getBeanProvider(GetSavedPlaceCardDetailUseCase.class),beans.getBeanProvider(ListSavedPlaceCardsUseCase.class),ignored->f.owner);org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));var mvc=MockMvcBuilders.standaloneSetup(controller).build();String path="/api/v1/saved-place-cards/"+saved.cardId();
            var current=mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(current.getStatus()).as(current.getContentAsString()).isEqualTo(200);assertThat(current.getContentAsString()).contains(candidate.placeId().toString(),"NAVER_LOCAL_PUBLIC_V1");assertThat(mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v1")).andReturn().getResponse().getStatus()).isEqualTo(409);
            f.profiles.set(Map.of());assertThat(mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse().getStatus()).isEqualTo(503);assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_reward_groups")).isOne();assertThat(db.count("place_observations")).isOne();
        }
    }
    @Test void allDetailUrisRequireTheContractAndReadTheSameBasicCardWithoutEnrichment()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,candidate),candidate,UUID.randomUUID().toString());
            var beans=new StaticListableBeanFactory();beans.addBean("neutral",f.reader);
            var v1=new SavedPlaceCardQueryController(beans.getBeanProvider(GetSavedPlaceCardDetailUseCase.class),beans.getBeanProvider(ListSavedPlaceCardsUseCase.class),ignored->f.owner);
            var v2=new SavedPlaceCardDetailV2Controller(beans.getBeanProvider(GetSavedPlaceCardDetailV2UseCase.class),ignored->f.owner);
            var v3=new SavedPlaceCardDetailV3Controller(beans.getBeanProvider(GetSavedPlaceCardDetailV3UseCase.class),ignored->f.owner);
            for(Object controller:List.of(v1,v2,v3))org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));
            var mvc=MockMvcBuilders.standaloneSetup(v1,v2,v3).build();var json=JsonMapper.builder().build();
            for(String prefix:List.of("/api/v1/saved-place-cards/","/api/v2/saved-place-cards/","/api/v2/saved-place-card-details/")){
                String path=prefix+saved.cardId();
                assertThat(mvc.perform(MockMvcRequestBuilders.get(path)).andReturn().getResponse().getStatus()).as(path).isEqualTo(409);
                assertThat(mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"unknown")).andReturn().getResponse().getStatus()).isEqualTo(409);
                assertThat(mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v2","neutral-v2")).andReturn().getResponse().getStatus()).isEqualTo(409);
                assertThat(mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral_v1")).andReturn().getResponse().getStatus()).isEqualTo(400);
                var response=mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);assertThat(response.getHeader("Cache-Control")).contains("no-store");
                String export=System.getenv("PINPOP_NEUTRAL_CONTRACT_EXPORT");if(export!=null)java.nio.file.Files.write(java.nio.file.Path.of(export),response.getContentAsByteArray());
                var value=json.readTree(response.getContentAsByteArray());assertThat(value.path("schemaVersion").asString()).isEqualTo("saved-place-detail.neutral.v2");assertThat(value.path("origin").asString()).isEqualTo("NAVER");
                var detail=value.path("detail");assertThat(detail.path("place").path("placeId").asString()).isNotEqualTo(saved.cardId().toString());assertThat(detail.path("place").path("libraryCategory").asString()).isEqualTo("CAFE");assertThat(detail.path("place").path("category").path("groupCode").isNull()).isTrue();
                assertThat(detail.path("place").path("location").path("longitude").asString()).isEqualTo("126.987388200000000");assertThat(detail.path("placeEnrichment").isNull()).isTrue();assertThat(detail.path("enrichment").path("reason").asString()).isEqualTo("ENRICHMENT_ABSENT");assertThat(value.path("sourceInformation").isNull()).isTrue();
                assertThat(mvc.perform(MockMvcRequestBuilders.get(path).header(PlaceContractHeader.NAME,"neutral-v2").header("X-PinPop-Enrichment-Projection","map-first-v1")).andReturn().getResponse().getStatus()).isEqualTo(200);
            }
            f.profiles.set(Map.of());var denied=mvc.perform(MockMvcRequestBuilders.get("/api/v2/saved-place-card-details/"+saved.cardId()).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(denied.getStatus()).isEqualTo(503);assertThat(denied.getContentAsString()).contains("PLACE_CAPABILITY_UNAVAILABLE").doesNotContain("샘플카페");
            assertThat(f.dispatches).hasValue(1);assertThat(NaverMapSaveIntegrationTest.database.count("provider_places")).isZero();assertThat(NaverMapSaveIntegrationTest.database.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void legacyCardIsRejectedAcrossNeutralDetailAndCommonMutationNegotiation()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            UUID card=NaverMapSaveIntegrationTest.seedLegacyCard(f.owner);var beans=new StaticListableBeanFactory();beans.addBean("neutral",f.reader);
            var v1=new SavedPlaceCardQueryController(beans.getBeanProvider(GetSavedPlaceCardDetailUseCase.class),beans.getBeanProvider(ListSavedPlaceCardsUseCase.class),ignored->f.owner);var v2=new SavedPlaceCardDetailV2Controller(beans.getBeanProvider(GetSavedPlaceCardDetailV2UseCase.class),ignored->f.owner);var v3=new SavedPlaceCardDetailV3Controller(beans.getBeanProvider(GetSavedPlaceCardDetailV3UseCase.class),ignored->f.owner);
            for(Object controller:List.of(v1,v2,v3))org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));
            var mvc=MockMvcBuilders.standaloneSetup(v1,v2,v3).build();
            for(String prefix:List.of("/api/v1/saved-place-cards/","/api/v2/saved-place-cards/","/api/v2/saved-place-card-details/")){
                var response=mvc.perform(MockMvcRequestBuilders.get(prefix+card).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(response.getStatus()).isEqualTo(410);assertThat(response.getContentAsString()).contains("PLACE_DATA_EPOCH_EXPIRED").doesNotContain("Legacy fixture");
            }
            var request=new org.springframework.mock.web.MockHttpServletRequest();request.addHeader(PlaceContractHeader.NAME,"neutral-v2");
            assertThat(NeutralSavedPlaceContractHttp.authorize(request,f.owner,card,beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class)).getStatusCode().value()).isEqualTo(410);
            assertThat(NeutralSavedPlaceContractHttp.keywords(request,f.owner,card,beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class)).getStatusCode().value()).isEqualTo(410);
            request.removeHeader(PlaceContractHeader.NAME);assertThat(NeutralSavedPlaceContractHttp.authorize(request,f.owner,card,beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class))).isNull();
            assertThat(f.reader.containsLegacy(UUID.randomUUID(),card,NaverMapSaveIntegrationTest.deadline())).isFalse();assertThat(f.dispatches).hasValue(0);
        }
    }
    @Test void oldEpochIs410AndRemovedCardsNeverReturnTheBasicProjection()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var c=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            assertThat(f.reader.detail(UUID.randomUUID(),saved.cardId(),NaverMapSaveIntegrationTest.deadline())).isEmpty();
            var beans=new StaticListableBeanFactory();beans.addBean("neutral",f.reader);var controller=new SavedPlaceCardDetailV3Controller(beans.getBeanProvider(GetSavedPlaceCardDetailV3UseCase.class),ignored->f.owner);org.springframework.test.util.ReflectionTestUtils.invokeMethod(controller,"neutralReaders",beans.getBeanProvider(ReadNeutralSavedPlaceUseCase.class));var mvc=MockMvcBuilders.standaloneSetup(controller).build();
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();
            var retired=mvc.perform(MockMvcRequestBuilders.get("/api/v2/saved-place-card-details/"+saved.cardId()).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse();assertThat(retired.getStatus()).isEqualTo(410);assertThat(retired.getContentAsString()).contains("PLACE_DATA_EPOCH_EXPIRED").doesNotContain("샘플카페");
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",c.dataEpoch()).update();
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where id=:card").param("card",saved.cardId()).update();
            assertThat(f.reader.contains(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline())).isTrue();assertThat(f.reader.read(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline())).isEmpty();assertThat(f.reader.detail(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline())).isEmpty();
            assertThat(mvc.perform(MockMvcRequestBuilders.get("/api/v2/saved-place-card-details/"+saved.cardId()).header(PlaceContractHeader.NAME,"neutral-v2")).andReturn().getResponse().getStatus()).isEqualTo(404);
        }
    }
    @Test void absentHistoricalObservationNeverBecomesInventedSourceComparisonEvidence()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var initial=f.search();var c=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)initial.results().getFirst();var saved=f.save(f.compose(initial,c),c,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            UUID original=db.admin.sql("select neutral_observation_id from pinpop.user_place_cards where id=:card").param("card",saved.cardId()).query(UUID.class).single();
            var fresh=f.search();var latest=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)fresh.results().getFirst();assertThat(f.save(f.compose(fresh,latest),latest,UUID.randomUUID().toString()).cardId()).isEqualTo(saved.cardId());
            // Disposable cleanup fixture: only the old history projection is gone; the current observation remains authorized.
            db.admin.sql("delete from pinpop.place_observations where id=:observation").param("observation",original).update();
            var detail=f.reader.detail(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow();assertThat(detail.detail().sources().items()).hasSize(1);assertThat(detail.detail().sources().items().getFirst().comparison()).isNull();assertThat(detail.detail().place().libraryCategory()).isEqualTo("CAFE");assertThat(detail.detail().placeEnrichment()).isNull();assertThat(f.dispatches).hasValue(2);
        }
    }

    @Test void purgedCurrentObservationIsCapabilityUnavailableRatherThanAnInventedMissingPlace()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var search=f.search();var candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,candidate),candidate,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            db.admin.sql("delete from pinpop.place_observations where id=(select neutral_observation_id from pinpop.user_place_cards where id=:card)").param("card",saved.cardId()).update();
            assertThat(f.reader.contains(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline())).isTrue();assertThatThrownBy(()->f.reader.detail(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline())).isInstanceOfSatisfying(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class,e->assertThat(e.code()).isEqualTo(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.Code.PLACE_DATA_RIGHTS_UNAVAILABLE));
        }
    }

}
