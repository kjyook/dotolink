package com.pinpop.savedplacecard.integration;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.savedplacecard.application.port.in.visit.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.application.service.visit.*;
import com.pinpop.savedplacecard.application.port.out.visit.*;
import com.pinpop.savedplacecard.bootstrap.visit.TransactionTemplateSavedPlaceVisitTransactions;
import com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.api.visit.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;

/** Actual saved Naver observations -> geofence/daily claim -> neutral journal/economy, with original receipt rights. */
class NaverNeutralVisitIntegrationTest {
    @BeforeAll static void start()throws Exception{
        NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);
    }
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    record Services(SavedPlaceVisitMutationService mutation,SavedPlaceVisitStateService state){ }
    static Services service(NaverMapSaveIntegrationTest.Flow f){
        var db=NaverMapSaveIntegrationTest.database;var manager=new JdbcTransactionManager(db.runtimeData);var writes=new TransactionTemplate(manager);writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);writes.setTimeout(3);var reads=new TransactionTemplate(manager);reads.setReadOnly(true);reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);reads.setTimeout(2);
        var tx=new TransactionTemplateSavedPlaceVisitTransactions(writes,reads);var store=new JdbcSavedPlaceVisitStore(db.jdbc);var access=new NeutralVisitAccessService(new JdbcNeutralPlacePersistenceStore(db.jdbc),f.access);
        var mutation=new SavedPlaceVisitMutationService(store,tx,ignored->UUID.randomUUID()).withNeutralPlaces(()->access).withLocationWrites(()->true).withMyHomeActivities(()->new com.pinpop.myhome.application.service.RecordMyHomeActivityService(new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(db.jdbc)));
        return new Services(mutation,new SavedPlaceVisitStateService(store,tx).withNeutralPlaces(()->access));
    }
    static UUID save(NaverMapSaveIntegrationTest.Flow f){var result=f.search();var c=(NaverPlaceCandidate)result.results().getFirst();return f.save(f.compose(result,c),c,UUID.randomUUID().toString()).cardId();}
    static LocationVisitUseCase.Command command(NaverMapSaveIntegrationTest.Flow f,UUID card,boolean neutral){return new LocationVisitUseCase.Command(f.owner,card,UUID.randomUUID(),new LocationVisitUseCase.Fix(new BigDecimal("37.5666103"),new BigDecimal("126.9873882"),BigDecimal.ONE,new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.now())),neutral?"neutral-v2":null);}
    static void release()throws java.io.IOException{
        var db=NaverMapSaveIntegrationTest.database;
        // Also used by the historical V32 source-pipeline fixture. Keep each place
        // target/oracle intact while preparing the actual v3 MyHome store seam.
        // This is not a complete Flyway/history claim; my-home-v43.sh owns it.
        if(db.admin.sql("select catalog_version from pinpop.myhome_release where singleton").query(String.class).single().equals("my-home-v1")){
            String homeSql=java.nio.file.Files.readString(java.nio.file.Path.of("../infra/postgresql/sql/V38__expand_my_home_costume_catalog.sql"));
            db.adminTx.executeWithoutResult(status->db.admin.sql(homeSql).update());
        }
        if(!db.admin.sql("select exists(select 1 from information_schema.columns where table_schema='pinpop' and table_name='myhome_release' and column_name='quest_policy_started_at')").query(Boolean.class).single()){
            String questSql=java.nio.file.Files.readString(java.nio.file.Path.of("../infra/postgresql/sql/V42__add_daily_weekly_quests.sql"));
            db.adminTx.executeWithoutResult(status->db.admin.sql(questSql).update());
            // These historical fixtures exercise the legacy policy. A real V42
            // composition already has the column and keeps its current cutover.
            db.admin.sql("update pinpop.myhome_release set quest_policy_started_at=clock_timestamp()+interval '1 day'").update();
        }
        if(db.admin.sql("select catalog_version from pinpop.myhome_release where singleton").query(String.class).single().equals("my-home-v2")){
            String themeSql=java.nio.file.Files.readString(java.nio.file.Path.of("../infra/postgresql/sql/V43__expand_my_home_theme_catalog.sql"));
            db.adminTx.executeWithoutResult(status->db.admin.sql(themeSql).update());
        }
        db.admin.sql("update pinpop.myhome_release set cutover_at=clock_timestamp()-interval '1 day'").update();
    }
    static void failed(LocationVisitUseCase.Result value,SavedPlaceVisitMutationResult.Reason reason){assertThat(value).isEqualTo(new LocationVisitUseCase.Failed(reason));}
    @Test void locationVisitCompletesPlanReplaysAndPaysOnlyOneLifetimeNeutralGroupThroughActualEconomy()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            release();var card=save(f);var db=NaverMapSaveIntegrationTest.database;var service=service(f);var initial=(LocationVisitUseCase.Found)service.mutation.state(new SavedPlaceVisitCommands.GetState(f.owner,card,"neutral-v2"));assertThat(initial.canRequestLocationVisit()).isTrue();assertThat(initial.dataEpoch()).isNotNull();
            var plan=service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,card,UUID.randomUUID(),LocalDate.now(ZoneId.of("Asia/Seoul")),null,"neutral-v2"));assertThat(plan).isInstanceOf(SavedPlaceVisitMutationResult.Neutral.class);
            var request=command(f,card,true);var recorded=(LocationVisitUseCase.Recorded)service.mutation.visit(request);assertThat(recorded.visit().completedPlanRevision()).isEqualTo(2);assertThat(recorded.dataEpoch()).isEqualTo(initial.dataEpoch());assertThat(recorded.visitDay()).isEqualTo(recorded.visit().lastVisitedAt().atZone(ZoneId.of("Asia/Seoul")).toLocalDate());assertThat(service.mutation.visit(request)).isEqualTo(recorded);
            failed(service.mutation.visit(command(f,card,true)),SavedPlaceVisitMutationResult.Reason.ALREADY_RECORDED_TODAY);
            assertThat(db.count("user_place_visit_records")).isEqualTo(1);assertThat(db.count("user_place_visit_daily_claims")).isEqualTo(1);assertThat(db.admin.sql("select place_kind from pinpop.user_place_visit_daily_claims").query(String.class).single()).isEqualTo("NEUTRAL");assertThat(db.admin.sql("select count(*) from pinpop.user_place_visit_mutation_requests where contract_profile='NAVER_V1' and data_epoch is not null and neutral_rights_id is not null").query(Long.class).single()).isEqualTo(2);
            assertThat(db.count("myhome_activity")).isEqualTo(1);assertThat(db.admin.sql("select reward_identity from pinpop.myhome_activity").query(String.class).single()).startsWith("NEUTRAL:");assertThat(db.admin.sql("select count(*) from pinpop.myhome_activity where provider_place_id is not null").query(Long.class).single()).isZero();
            var home=new com.pinpop.myhome.infrastructure.JdbcMyHomeStore(db.jdbc,ignored->new byte[0]);db.tx.executeWithoutResult(status->{home.lockActiveOwner(f.owner);home.requireRelease();home.bootstrap(f.owner);com.pinpop.myhome.application.service.MyHomeActivitySync.consume(home,f.owner);});
            assertThat(db.admin.sql("select count(*) from pinpop.myhome_ledger where owner_id=:owner and reason='VISIT'").param("owner",f.owner).query(Long.class).single()).isEqualTo(1);assertThat(db.admin.sql("select progress from pinpop.myhome_quest where owner_id=:owner and quest_id='onboarding.visit'").param("owner",f.owner).query(Integer.class).single()).isEqualTo(1);
            db.tx.executeWithoutResult(status->com.pinpop.myhome.application.service.MyHomeActivitySync.consume(home,f.owner));assertThat(db.admin.sql("select count(*) from pinpop.myhome_ledger where owner_id=:owner and reason='VISIT'").param("owner",f.owner).query(Long.class).single()).isEqualTo(1);
            f.profiles.set(Map.of());failed(service.mutation.visit(request),SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE);assertThat(service.mutation.state(new SavedPlaceVisitCommands.GetState(f.owner,card,"neutral-v2"))).isEqualTo(new LocationVisitUseCase.StateFailed(SavedPlaceVisitStateResult.Reason.PLACE_CAPABILITY_UNAVAILABLE));f.profiles.set(f.configuredProfiles);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void planCancelAndLocationReplayRetainedRightsBeforeLaterCardBindings()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            release();UUID card=save(f);var db=NaverMapSaveIntegrationTest.database;var service=service(f);var today=LocalDate.now(ZoneId.of("Asia/Seoul"));
            var planCommand=new SavedPlaceVisitCommands.UpsertPlan(f.owner,card,UUID.randomUUID(),today,null,"neutral-v2");var plan=service.mutation.upsert(planCommand);
            var saved=(SavedPlaceVisitMutationResult.PlanSaved)((SavedPlaceVisitMutationResult.Neutral)plan).result();
            var cancelCommand=new SavedPlaceVisitCommands.CancelPlan(f.owner,card,UUID.randomUUID(),new SavedPlaceVisitCommands.PlanVersion(saved.planId(),saved.revision()),"neutral-v2");var cancelled=service.mutation.cancel(cancelCommand);assertThat(cancelled).isInstanceOf(SavedPlaceVisitMutationResult.Neutral.class);
            var visitCommand=command(f,card,true);var visited=service.mutation.visit(visitCommand);assertThat(visited).isInstanceOf(LocationVisitUseCase.Recorded.class);
            assertThat(save(f)).isEqualTo(card);
            db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=(select neutral_rights_id from pinpop.user_place_cards where id=:card)").param("digest","b".repeat(64)).param("card",card).update();
            assertThat(service.mutation.upsert(planCommand)).isEqualTo(plan);assertThat(service.mutation.cancel(cancelCommand)).isEqualTo(cancelled);
            service.mutation.withLocationWrites(()->false);assertThat(service.mutation.visit(visitCommand)).isEqualTo(visited);service.mutation.withLocationWrites(()->true);
            assertThat(service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,card,planCommand.idempotencyKey(),today.plusDays(1),null,"neutral-v2"))).isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.IDEMPOTENCY_CONFLICT));
            assertThat(service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,card,UUID.randomUUID(),today,null,"neutral-v2"))).isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE));
            failed(service.mutation.visit(command(f,card,true)),SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE);
            failed(service.mutation.visit(new LocationVisitUseCase.Command(f.owner,card,visitCommand.idempotencyKey(),visitCommand.location(),false)),SavedPlaceVisitMutationResult.Reason.PLACE_CONTRACT_REQUIRED);
            assertThat(db.count("user_place_visit_mutation_requests")).isEqualTo(3);assertThat(db.count("user_place_visit_records")).isOne();assertThat(db.count("myhome_activity")).isOne();
            f.profiles.set(Map.of());assertThat(service.mutation.upsert(planCommand)).isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE));assertThat(service.mutation.cancel(cancelCommand)).isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE));failed(service.mutation.visit(visitCommand),SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE);f.profiles.set(f.configuredProfiles);
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();failed(service.mutation.visit(visitCommand),SavedPlaceVisitMutationResult.Reason.PLACE_DATA_EPOCH_EXPIRED);assertThat(f.dispatches).hasValue(2);
        }
    }
    @Test void revokedHistoricalProjectionBlocksVisitStatePlansAndRewards()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            release();UUID card=save(f);assertThat(save(f)).isEqualTo(card);var db=NaverMapSaveIntegrationTest.database;
            db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=(select neutral_rights_id from pinpop.user_place_card_sources where card_id=:card) and id<>(select neutral_rights_id from pinpop.user_place_cards where id=:card)").param("digest","b".repeat(64)).param("card",card).update();
            var service=service(f);failed(service.mutation.visit(command(f,card,true)),SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE);
            assertThat(service.mutation.state(new SavedPlaceVisitCommands.GetState(f.owner,card,"neutral-v2"))).isEqualTo(new LocationVisitUseCase.StateFailed(SavedPlaceVisitStateResult.Reason.PLACE_CAPABILITY_UNAVAILABLE));
            assertThat(service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,card,UUID.randomUUID(),LocalDate.now(ZoneId.of("Asia/Seoul")),null,"neutral-v2"))).isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE));
            assertThat(db.count("user_place_visit_records")).isZero();assertThat(db.count("user_place_visit_mutation_requests")).isZero();assertThat(db.count("myhome_activity")).isZero();assertThat(f.dispatches).hasValue(2);
        }
    }
    @Test void concurrentDifferentKeysSerializeOneDailyClaimAndMissingHeaderOrLegacyVisitCannotBypassLocation()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            release();var card=save(f);var service=service(f);failed(service.mutation.visit(command(f,card,false)),SavedPlaceVisitMutationResult.Reason.PLACE_CONTRACT_REQUIRED);assertThat(service.mutation.markVisited(new SavedPlaceVisitCommands.MarkVisited(f.owner,card,UUID.randomUUID(),"neutral-v2"))).isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.LOCATION_REQUIRED));
            var gate=new CyclicBarrier(2);try(var executor=Executors.newFixedThreadPool(2)){var a=executor.submit(()->{gate.await();return service.mutation.visit(command(f,card,true));});var b=executor.submit(()->{gate.await();return service.mutation.visit(command(f,card,true));});var results=List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));assertThat(results.stream().filter(v->v instanceof LocationVisitUseCase.Recorded).count()).isEqualTo(1);assertThat(results).contains(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.ALREADY_RECORDED_TODAY));}
            assertThat(NaverMapSaveIntegrationTest.database.count("user_place_visit_records")).isEqualTo(1);assertThat(NaverMapSaveIntegrationTest.database.count("myhome_activity")).isEqualTo(1);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void addressGeocodeProvisionalAndUnrevalidatedPurgeCannotAcquireLocationVisitOrRewards()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            release();var card=save(f);var db=NaverMapSaveIntegrationTest.database;var service=service(f);
            UUID epoch=f.access.state(f.owner).dataEpoch();var retained=new JdbcNeutralPlacePersistenceStore(db.jdbc);UUID rightsId=db.admin.sql("select neutral_rights_id from pinpop.user_place_cards where id=:card").param("card",card).query(UUID.class).single();
            var original=retained.rights(f.owner,epoch,rightsId);var split=new ArrayList<com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right>();
            for(var b:original)split.add(new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right(b.source(),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist().stream().filter(field->!field.equals("coordinate")).toList(),b.validUntil(),b.retentionDeadline()));
            var geo=f.access.bind(f.owner,epoch,com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE,List.of("coordinate"));split.add(new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right(geo.source().name(),geo.rightsProfileId(),geo.rightsProfileDigest(),geo.effectiveFieldAllowlist(),geo.validUntil(),geo.retentionDeadline()));
            var json=JsonMapper.builder().build();String splitJson=json.writeValueAsString(split),originalJson=json.writeValueAsString(original);
            db.admin.sql("update pinpop.place_observation_rights set bindings=cast(:bindings as jsonb),binding_digest=:digest where id=:id").param("bindings",splitJson).param("digest",java.security.MessageDigest.getInstance("SHA-256").digest(splitJson.getBytes(java.nio.charset.StandardCharsets.UTF_8))).param("id",rightsId).update();
            db.admin.sql("update pinpop.place_observations set coordinate_kind='ADDRESS_GEOCODE' where id=(select neutral_observation_id from pinpop.user_place_cards where id=:card)").param("card",card).update();failed(service.mutation.visit(command(f,card,true)),SavedPlaceVisitMutationResult.Reason.DESTINATION_UNAVAILABLE);assertThat(((LocationVisitUseCase.Found)service.mutation.state(new SavedPlaceVisitCommands.GetState(f.owner,card,"neutral-v2"))).canRequestLocationVisit()).isFalse();
            db.admin.sql("update pinpop.place_observation_rights set bindings=cast(:bindings as jsonb),binding_digest=:digest where id=:id").param("bindings",originalJson).param("digest",java.security.MessageDigest.getInstance("SHA-256").digest(originalJson.getBytes(java.nio.charset.StandardCharsets.UTF_8))).param("id",rightsId).update();
            db.admin.sql("update pinpop.place_observations set coordinate_kind='NAVER_POI' where id=(select neutral_observation_id from pinpop.user_place_cards where id=:card)").param("card",card).update();db.admin.sql("update pinpop.place_identities set status='PROVISIONAL' where owner_id=:owner").param("owner",f.owner).update();failed(service.mutation.visit(command(f,card,true)),SavedPlaceVisitMutationResult.Reason.DESTINATION_UNAVAILABLE);
            db.admin.sql("update pinpop.place_identities set status='CONFIRMED' where owner_id=:owner").param("owner",f.owner).update();db.admin.sql("insert into pinpop.place_rights_purge_tombstones(owner_id,data_epoch,purged_at) select :owner,epoch,clock_timestamp() from pinpop.place_runtime_state where singleton").param("owner",f.owner).update();failed(service.mutation.visit(command(f,card,true)),SavedPlaceVisitMutationResult.Reason.DESTINATION_UNAVAILABLE);
            assertThat(db.count("user_place_visit_records")).isZero();assertThat(db.count("user_place_visit_mutation_requests")).isZero();assertThat(db.count("myhome_activity")).isZero();assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void neutralVisitFencesLegacyCardsBeforeReceiptReplayOrAnyMutationAndKeepsPrivateIndependent()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var db=NaverMapSaveIntegrationTest.database;UUID legacy=NaverMapSaveIntegrationTest.seedLegacyCard(f.owner);var service=service(f);var day=LocalDate.now(ZoneId.of("Asia/Seoul"));UUID key=UUID.randomUUID();
            var legacyPlan=new SavedPlaceVisitCommands.UpsertPlan(f.owner,legacy,key,day,null,false);var saved=service.mutation.upsert(legacyPlan);assertThat(saved).isInstanceOf(SavedPlaceVisitMutationResult.PlanSaved.class);assertThat(service.mutation.upsert(legacyPlan)).isEqualTo(saved);
            assertThat(service.state.getState(new SavedPlaceVisitCommands.GetState(f.owner,legacy,false))).isInstanceOf(SavedPlaceVisitStateResult.Found.class);
            long mutations=db.count("user_place_visit_mutation_requests"),plans=db.count("user_place_visit_plans");
            var denied=new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.PLACE_DATA_EPOCH_EXPIRED);
            for(UUID id:List.of(key,UUID.randomUUID())){
                assertThat(service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,legacy,id,day,null,"neutral-v2"))).isEqualTo(denied);
                assertThat(service.mutation.cancel(new SavedPlaceVisitCommands.CancelPlan(f.owner,legacy,id,null,"neutral-v2"))).isEqualTo(denied);
                assertThat(service.mutation.markVisited(new SavedPlaceVisitCommands.MarkVisited(f.owner,legacy,id,"neutral-v2"))).isEqualTo(denied);
            }
            failed(service.mutation.visit(command(f,legacy,true)),SavedPlaceVisitMutationResult.Reason.PLACE_DATA_EPOCH_EXPIRED);
            assertThat(service.mutation.state(new SavedPlaceVisitCommands.GetState(f.owner,legacy,"neutral-v2"))).isEqualTo(new LocationVisitUseCase.StateFailed(SavedPlaceVisitStateResult.Reason.PLACE_DATA_EPOCH_EXPIRED));
            assertThat(service.state.getState(new SavedPlaceVisitCommands.GetState(f.owner,legacy,"neutral-v2"))).isEqualTo(new SavedPlaceVisitStateResult.Failed(SavedPlaceVisitStateResult.Reason.PLACE_DATA_EPOCH_EXPIRED));
            assertThat(db.count("user_place_visit_mutation_requests")).isEqualTo(mutations);assertThat(db.count("user_place_visit_plans")).isEqualTo(plans);assertThat(db.count("user_place_visit_records")).isZero();assertThat(db.count("myhome_activity")).isZero();
            UUID naver=save(f);UUID sharedKey=UUID.randomUUID();assertThat(service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,naver,sharedKey,day,null,"neutral-v2"))).isInstanceOf(SavedPlaceVisitMutationResult.Neutral.class);
            assertThat(service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,legacy,sharedKey,day,null,"neutral-v2"))).isEqualTo(denied);
            var personal=db.tx.execute(status->new JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/profile-private/",new com.pinpop.savedplacecard.domain.UserConfirmedPlace(UUID.randomUUID(),"개인 장소","개인 주소","126.987388200000000","37.566610300000000",null),Instant.now()));
            f.profiles.set(Map.of());assertThat(service.mutation.upsert(new SavedPlaceVisitCommands.UpsertPlan(f.owner,personal.cardId(),UUID.randomUUID(),day,null,"neutral-v2"))).isInstanceOf(SavedPlaceVisitMutationResult.PlanSaved.class);assertThat(service.state.getState(new SavedPlaceVisitCommands.GetState(f.owner,personal.cardId(),"neutral-v2"))).isInstanceOf(SavedPlaceVisitStateResult.Found.class);
        }
    }
    @Test void actualV1PlanAndV2LocationHttpUseNeutralFamilyWithoutChangingPrivateRoutes()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            release();var card=save(f);var service=service(f);var beans=new StaticListableBeanFactory();beans.addBean("mutation",service.mutation);beans.addBean("state",service.state);var ready=new SavedPlaceVisitAvailability(){public boolean available(){return true;}public ReadinessReason reason(){return ReadinessReason.READY;}};
            var mvc=MockMvcBuilders.standaloneSetup(new LocationVisitController(beans.getBeanProvider(LocationVisitUseCase.class),ready),new SavedPlaceVisitController(beans.getBeanProvider(UpsertSavedPlaceVisitPlanUseCase.class),beans.getBeanProvider(CancelSavedPlaceVisitPlanUseCase.class),beans.getBeanProvider(MarkSavedPlaceVisitedUseCase.class),beans.getBeanProvider(GetSavedPlaceVisitStateUseCase.class),ready,(a,b,c,d)->{})).build();var auth=UsernamePasswordAuthenticationToken.authenticated(new VisitRequestPrincipal(f.owner),null,List.of());String v2="/api/v2/saved-place-cards/"+card,v1="/api/v1/saved-place-cards/"+card;var json=JsonMapper.builder().build();
            assertThat(mvc.perform(MockMvcRequestBuilders.get(v2+"/visit-state").principal(auth)).andReturn().getResponse().getStatus()).isEqualTo(409);
            var plan=mvc.perform(MockMvcRequestBuilders.put(v1+"/visit-plan").principal(auth).header("X-PinPop-Place-Contract","neutral-v2").header("Idempotency-Key",UUID.randomUUID()).contentType("application/json").content(json.writeValueAsBytes(Map.of("plannedForDate",LocalDate.now(ZoneId.of("Asia/Seoul")).toString())))).andReturn().getResponse();assertThat(plan.getStatus()).as(plan.getContentAsString()).isEqualTo(200);assertThat(plan.getContentAsString()).contains("saved-place-visit.neutral.v2");
            var before=mvc.perform(MockMvcRequestBuilders.get(v2+"/visit-state").principal(auth).header("X-PinPop-Place-Contract","neutral-v2")).andReturn().getResponse();assertThat(before.getStatus()).as(before.getContentAsString()).isEqualTo(200);
            var fix=command(f,card,true).location();var recorded=mvc.perform(MockMvcRequestBuilders.post(v2+"/visits").principal(auth).header("X-PinPop-Place-Contract","neutral-v2").header("Idempotency-Key",UUID.randomUUID()).contentType("application/json").content(json.writeValueAsBytes(Map.of("completionMethod","LOCATION","location",Map.of("latitude",fix.latitude(),"longitude",fix.longitude(),"accuracyMeters",fix.accuracyMeters(),"capturedAt",fix.capturedAt()))))).andReturn().getResponse();assertThat(recorded.getStatus()).as(recorded.getContentAsString()).isEqualTo(200);assertThat(recorded.getContentAsString()).contains("saved-place-visit.neutral.v2");
            var after=mvc.perform(MockMvcRequestBuilders.get(v2+"/visit-state").principal(auth).header("X-PinPop-Place-Contract","neutral-v2")).andReturn().getResponse();assertThat(after.getStatus()).isEqualTo(200);assertThat(json.readTree(after.getContentAsByteArray()).path("todayRecorded").asBoolean()).isTrue();
            String export=System.getenv("PINPOP_NEUTRAL_VISIT_EXPORT");if(export!=null)java.nio.file.Files.write(java.nio.file.Path.of(export),json.writeValueAsBytes(Map.of("plan",json.readTree(plan.getContentAsByteArray()),"before",json.readTree(before.getContentAsByteArray()),"recorded",json.readTree(recorded.getContentAsByteArray()),"after",json.readTree(after.getContentAsByteArray()))));
            assertThat(mvc.perform(MockMvcRequestBuilders.get(v2+"/visit-state").principal(auth).header("X-PinPop-Place-Contract"," neutral-v1")).andReturn().getResponse().getStatus()).isEqualTo(400);assertThat(f.dispatches).hasValue(1);
        }
    }
}
