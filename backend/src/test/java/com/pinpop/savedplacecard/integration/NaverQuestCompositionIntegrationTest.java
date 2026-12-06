package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import com.pinpop.myhome.api.MyHomeController;
import com.pinpop.myhome.api.MyHomeWire;
import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.service.*;
import com.pinpop.myhome.bootstrap.*;
import com.pinpop.myhome.infrastructure.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/** Actual production @Bean composition before late MyHome activation, signed loopback Naver proof and runtime JDBC. */
class NaverQuestCompositionIntegrationTest {
    static MapVisitPostgresFixture db;
    static final JsonMapper JSON=JsonMapper.builder().build();
    @BeforeAll static void start() throws Exception {
        db=new MapVisitPostgresFixture(43,MapVisitPostgresFixture.vectorImage());NaverMapSaveIntegrationTest.database=db;
        db.admin.sql("UPDATE pinpop.myhome_release SET cutover_at=clock_timestamp()-interval '1 day'").update();
    }
    @AfterAll static void stop(){ db.close(); }
    static AnnotationConfigApplicationContext composition(NaverMapSaveIntegrationTest.Flow f,NaverSourceBatchIntegrationTest.Fixture batch) throws Exception {
        var c=new AnnotationConfigApplicationContext();
        c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("synthetic",Map.of("pinpop.saved-place-card.enabled",true)));
        c.registerBean(JdbcClient.class,()->db.jdbc);
        c.registerBean(JdbcTransactionManager.class,()->new JdbcTransactionManager(db.runtimeData));
        c.registerBean(NeutralPlaceAccessUseCase.class,()->f.access);
        c.registerBean(NaverSelectionProofUseCase.class,()->f.proofs);
        c.registerBean(NaverCandidateAuthorityUseCase.class,()->f.identities);
        if(batch!=null){
            c.registerBean(com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.class,()->batch.sources);
            c.registerBean(NaverDurableSourceUseCase.class,()->batch.durable);
            c.registerBean(com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase.class,()->batch.authority);
        }
        c.register(Class.forName("com.pinpop.savedplacecard.bootstrap.neutral.NeutralSavedPlaceApiConfiguration$Composition"));
        c.refresh();
        assertThat(c.getBeanNamesForType(RecordMyHomeActivityUseCase.class)).isEmpty();
        // Match production's late singleton activation AFTER save services have been instantiated.
        assertThat(c.getBean(SaveNaverMapPlaceUseCase.class)).isNotNull();
        if(batch!=null)assertThat(c.getBean(SaveNaverPlaceBatchUseCase.class)).isNotNull();
        return c;
    }
    static MockMvc activate(AnnotationConfigApplicationContext c) {
        assertThat(new MyHomeCatalogReadiness(db.jdbc).isReady()).isTrue();
        var manager=c.getBean(JdbcTransactionManager.class);
        var store=new JdbcMyHomeStore(db.jdbc,t->MyHomeWire.terminal(MyHomeMapping.decision(t)),t->MyHomeWire.monetary(MyHomeMapping.monetary(t)));
        c.getBeanFactory().registerSingleton("recordMyHomeActivityUseCase",new RecordMyHomeActivityService(new JdbcMyHomeActivityStore(db.jdbc)));
        c.getBeanFactory().registerSingleton("myHomeStorageUseCase",new MyHomeTransactions(new MyHomeStorageService(store),manager));
        c.getBeanFactory().registerSingleton("myHomeEconomyUseCase",new MyHomeEconomyService(store,new MyHomeEconomicTransactions(manager)));
        return MockMvcBuilders.standaloneSetup(new MyHomeController(c.getBeanProvider(MyHomeStorageUseCase.class),c.getBeanProvider(MyHomeEconomyUseCase.class))).build();
    }
    static void assertClaim(MockMvc mvc,UUID owner,String id,int amount) throws Exception {
        var principal=new UsernamePasswordAuthenticationToken(owner,"",List.of());
        var get=mvc.perform(get("/api/v1/me/home").principal(principal).header("X-PinPop-Quest-Policy","daily-weekly-v2")).andReturn().getResponse();
        assertThat(get.getStatus()).withFailMessage(get.getContentAsString()).isEqualTo(200);
        var home=JSON.readTree(get.getContentAsString());String period=null;
        for(var q:home.get("quests"))if(q.get("questId").stringValue().equals(id)){assertThat(q.get("status").stringValue()).isEqualTo("CLAIMABLE");period=q.get("periodKey").stringValue();}
        assertThat(period).isNotNull();
        String body=JSON.writeValueAsString(Map.of("requestId",UUID.randomUUID().toString(),"questId",id,"periodKey",period,"economyVersion","acorn-v1"));
        var claim=mvc.perform(post("/api/v1/me/home/quest-claims").principal(principal).contentType("application/json").content(body)).andReturn().getResponse();
        assertThat(claim.getStatus()).withFailMessage(claim.getContentAsString()).isEqualTo(200);
        assertThat(JSON.readTree(claim.getContentAsString()).get("amount").intValue()).isEqualTo(amount);
        assertThat(JSON.readTree(claim.getContentAsString()).get("home").get("quests").toString()).doesNotContain("daily.","weekly-v2.");
        assertThat(mvc.perform(post("/api/v1/me/home/quest-claims").principal(principal).contentType("application/json").content(body)).andReturn().getResponse().getContentAsString()).isEqualTo(claim.getContentAsString());
    }
    @Test void mapSaveAndFirstVisitReachNewQuestThroughLateProductionBinding() throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow();var c=composition(f,null)) {
            var mvc=activate(c);var search=f.search();var candidate=(NaverPlaceCandidate)search.results().getFirst();var proof=f.compose(search,candidate);
            var command=new SaveNaverMapPlaceUseCase.Command(f.owner,proof.saveProof(),candidate.candidateId(),UUID.randomUUID().toString(),null,NaverMapSaveIntegrationTest.deadline());
            var saves=c.getBean(SaveNaverMapPlaceUseCase.class);var saved=saves.save(command);saves.save(command);
            assertThat(db.count("myhome_activity")).isOne();assertClaim(mvc,f.owner,"daily.save",30);
            NaverNeutralVisitIntegrationTest.release();var visits=NaverNeutralVisitIntegrationTest.service(f);
            assertThat(visits.mutation().visit(NaverNeutralVisitIntegrationTest.command(f,saved.cardId(),true))).isInstanceOf(LocationVisitUseCase.Recorded.class);
            assertThat(visits.mutation().visit(NaverNeutralVisitIntegrationTest.command(f,saved.cardId(),true))).isInstanceOf(LocationVisitUseCase.Failed.class);
            assertThat(db.count("myhome_activity")).isEqualTo(2);assertClaim(mvc,f.owner,"daily.visit",50);
        }
    }
    @Test void batchSaveJournalFailureRollsBackAndSameKeyCanRetryAfterLateActivation() throws Exception {
        try(var f=new NaverSourceBatchIntegrationTest.Fixture();var c=composition(f.flow,f)) {
            var mvc=activate(c);var saves=c.getBean(SaveNaverPlaceBatchUseCase.class);var command=f.command();
            db.admin.sql("ALTER TABLE pinpop.myhome_activity ADD CONSTRAINT synthetic_journal_failure CHECK(false) NOT VALID").update();
            try {assertThatThrownBy(()->saves.save(command)).isInstanceOf(RuntimeException.class);}
            finally {db.admin.sql("ALTER TABLE pinpop.myhome_activity DROP CONSTRAINT synthetic_journal_failure").update();}
            assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("myhome_activity")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();
            saves.save(command);saves.save(command);assertThat(db.count("myhome_activity")).isOne();assertClaim(mvc,f.flow.owner,"daily.save",30);
        }
    }
    @Test void missingMyHomeCapabilityKeepsSourceSaveWorkingWithoutEconomicWrites() throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow();var c=composition(f,null)) {
            var search=f.search();var candidate=(NaverPlaceCandidate)search.results().getFirst();var proof=f.compose(search,candidate);
            c.getBean(SaveNaverMapPlaceUseCase.class).save(new SaveNaverMapPlaceUseCase.Command(f.owner,proof.saveProof(),candidate.candidateId(),UUID.randomUUID().toString(),null,NaverMapSaveIntegrationTest.deadline()));
            assertThat(db.count("myhome_activity")).isZero();assertThat(db.count("myhome_account")).isZero();
        }
    }
}
