package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.bootstrap.persistence.TransactionalMixedPlaceCardBatchUseCase;
import com.pinpop.savedplacecard.infrastructure.persistence.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/** New arbitrary v3 writes are forbidden; historical exact private receipts still replay. */
class NaverPrivateSaveHttpIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(27);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    @ParameterizedTest @ValueSource(ints={1,10})
    void oneAndTenNewPrivateSelectionsAreRejectedButHistoricalExactReceiptsReplay(int count)throws Exception{
        for(boolean historical:List.of(false,true))try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var db=NaverMapSaveIntegrationTest.database;f.producer.set(false);f.profiles.set(Map.of());db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            var verification=mock(SavedPlaceCardVerificationService.class);var schedules=new AtomicInteger();
            var service=new TransactionalMixedPlaceCardBatchUseCase(verification,new JdbcSavedPlaceCardPersistenceAdapter(db.jdbc),new JdbcSavedPlaceCardCommittedReplayAdapter(db.jdbc),new HmacSavedPlaceCardV3ReplayVerifier("offline="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32])),db.tx,()->true,()->false,null,command->{schedules.incrementAndGet();throw new AssertionError("private save cannot enrich");});
            var beans=new StaticListableBeanFactory();beans.addBean("private",service);
            var mvc=MockMvcBuilders.standaloneSetup(new com.pinpop.savedplacecard.api.NaverPlaceBatchController(beans.getBeanProvider(SaveNaverPlaceBatchUseCase.class),beans.getBeanProvider(SaveMixedPlaceCardBatchUseCase.class),ignored->f.owner)).build();
            var json=JsonMapper.builder().build();var selections=new ArrayList<Map<String,Object>>();for(int i=0;i<count;i++)selections.add(Map.of("origin","USER_CONFIRMED","draftId",UUID.randomUUID(),"name","내 장소 "+i,"address","내 개인 주소 "+i,"longitude","126.987388200000000","latitude","37.566610300000000","note","내 메모"));
            var body=new LinkedHashMap<String,Object>();body.put("url",NaverSourcePipelineIntegrationTest.URL);body.put("saveProof",null);body.put("idempotencyKey",UUID.randomUUID());body.put("selections",selections);
            if(historical){
                var privateRows=selections.stream().map(value->(SaveMixedPlaceCardBatchUseCase.Selection)new SaveMixedPlaceCardBatchUseCase.PrivatePlace(new com.pinpop.savedplacecard.domain.UserConfirmedPlace((UUID)value.get("draftId"),(String)value.get("name"),(String)value.get("address"),(String)value.get("longitude"),(String)value.get("latitude"),(String)value.get("note")))).toList();
                assertThat(service.save(new SaveMixedPlaceCardBatchUseCase.Command(f.owner,(String)body.get("url"),null,body.get("idempotencyKey").toString(),privateRows,Long.MAX_VALUE,()->false))).isInstanceOf(SavePlaceCardBatchResult.Saved.class);
            }
            byte[] first=null;
            for(int attempt=0;attempt<2;attempt++){
                var response=mvc.perform(post("/api/v3/saved-place-cards/batch").contentType("application/json").content(json.writeValueAsBytes(body))).andReturn();response.getAsyncResult(10000);response=mvc.perform(asyncDispatch(response)).andReturn();
                assertThat(response.getResponse().getStatus()).as(response.getResponse().getContentAsString()).isEqualTo(historical?200:400);
                if(!historical){assertThat(json.readTree(response.getResponse().getContentAsByteArray()).path("code").asString()).isEqualTo("SAVED_PLACE_CARD_REQUEST_INVALID");continue;}
                byte[] bytes=response.getResponse().getContentAsByteArray();var result=json.readTree(bytes);assertThat(result.path("items").size()).isEqualTo(historical?count:0);for(int i=0;i<count;i++)assertThat(result.path("items").get(i).path("selectionIndex").asInt()).isEqualTo(i);
                if(first==null)first=bytes;else assertThat(bytes).containsExactly(first);
            }
            assertThat(db.count("user_place_cards")).isEqualTo(historical?count:0);assertThat(db.count("user_place_card_sources")).isEqualTo(historical?count:0);assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(historical?1:0);
            for(String table:List.of("place_identities","provider_places","place_enrichment_jobs","place_enrichment_outbox","myhome_activity","paid_extraction_budget_windows"))assertThat(db.count(table)).as(table).isZero();
            assertThat(db.admin.sql("select count(*) from pinpop.user_place_cards where place_origin='USER_CONFIRMED' and user_confirmed_note='내 메모'").query(Integer.class).single()).isEqualTo(historical?count:0);
            verifyNoInteractions(verification);assertThat(schedules).hasValue(0);assertThat(f.dispatches).hasValue(0);
        }
    }
}
