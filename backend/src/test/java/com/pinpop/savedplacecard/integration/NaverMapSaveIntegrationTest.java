package com.pinpop.savedplacecard.integration;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionSourcePolicyAdapter;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceCardView;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.neutral.*;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.paidadmission.application.service.*;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.*;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Actual loopback HTTP -> V27 budget -> owner authority -> AEAD -> minimum-privilege save -> basic reader. */
class NaverMapSaveIntegrationTest {
    static MapVisitPostgresFixture database;
    @BeforeAll static void start()throws Exception{database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){if(database!=null)database.close();}
    @Test void searchAndCompositionAllocateNoPlaceThenSaveRoundTripsOriginalWgs84CategoryAndMapAction()throws Exception {
        try(var f=new Flow()) {
            var result=f.search();var candidate=(NaverPlaceCandidate)result.results().getFirst();
            assertThat(database.count("place_identities")).isZero();assertThat(database.count("user_place_cards")).isZero();
            assertThat(candidate.coordinate().lng()).isEqualByComparingTo("126.9873882");assertThat(candidate.libraryCategory()).isEqualTo(NaverPlaceCandidate.LibraryCategory.CAFE);
            var proof=f.compose(result,candidate);assertThat(database.count("place_identities")).isZero();
            var saved=f.save(proof,candidate,UUID.randomUUID().toString());
            assertThat(saved.outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);
            var read=f.reader.read(f.owner,saved.cardId(),deadline()).orElseThrow();
            assertThat(read.placeId().version()).isEqualTo(5);assertThat(read.cardId()).isNotEqualTo(read.placeId());
            assertThat(read.longitude()).isEqualTo("126.987388200000000");assertThat(read.latitude()).isEqualTo("37.566610300000000");
            assertThat(read.observation().libraryCategory()).isEqualTo(NeutralSavedPlaceProjection.LibraryCategory.CAFE);
            assertThat(read.observation().mapAction().url()).startsWith("https://map.naver.com/p/search/");
            for(String table:List.of("place_identities","user_place_cards","place_selection_bindings","place_observations","place_reward_groups","user_sources"))assertThat(database.count(table)).as(table).isEqualTo(1);
            assertThat(database.count("provider_places")).isZero();assertThat(database.count("place_enrichment_jobs")).isZero();
            assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void publicRootPurgePreservesWireUuidAndRebindsTheSamePrivateCard()throws Exception {
        try(var f=new Flow()) {
            var first=f.search();var one=(NaverPlaceCandidate)first.results().getFirst();var saved=f.save(f.compose(first,one),one,UUID.randomUUID().toString());
            var before=f.reader.read(f.owner,saved.cardId(),deadline()).orElseThrow();
            UUID internal=database.admin.sql("select id from pinpop.place_identities where owner_id=:owner").param("owner",f.owner).query(UUID.class).single();
            database.adminTx.executeWithoutResult(tx->database.admin.sql("delete from pinpop.naver_public_places").update());
            assertThat(database.count("naver_public_places")).isZero();assertThat(database.count("naver_public_place_observations")).isZero();
            var retained=f.reader.read(f.owner,saved.cardId(),deadline()).orElseThrow();
            assertThat(retained.placeId()).isEqualTo(before.placeId());assertThat(retained.identityScheme()).isEqualTo(NeutralSavedPlaceProjection.IdentityScheme.NAVER_LOCAL_PUBLIC_V1);
            var second=f.search();var two=(NaverPlaceCandidate)second.results().getFirst();assertThat(two.identitySelection()).isEqualTo(NaverPlaceCandidate.IdentitySelection.EXACT);
            assertThat(two.savedCardId()).isEqualTo(saved.cardId());
            var rebound=f.save(f.compose(second,two),two,UUID.randomUUID().toString());assertThat(rebound.cardId()).isEqualTo(saved.cardId());
            assertThat(database.admin.sql("select id from pinpop.place_identities where owner_id=:owner").param("owner",f.owner).query(UUID.class).single()).isEqualTo(internal);
            assertThat(database.count("naver_public_places")).isOne();assertThat(database.count("user_place_cards")).isOne();assertThat(database.count("place_reward_groups")).isOne();
            assertThat(f.reader.read(f.owner,saved.cardId(),deadline()).orElseThrow().placeId()).isEqualTo(before.placeId());
        }
    }
    @Test void twoOwnersConvergeOnOnePublicPlaceWhileCardsAndRewardsRemainPrivate()throws Exception {
        try(var a=new Flow();var b=new Flow(false,a.configuredProfiles);var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var ar=a.search();var ac=(NaverPlaceCandidate)ar.results().getFirst();var ap=a.compose(ar,ac);
            var br=b.search();var bc=(NaverPlaceCandidate)br.results().getFirst();var bp=b.compose(br,bc);
            assertThat(ac.savedCardId()).isNull();assertThat(bc.savedCardId()).isNull();
            var start=new java.util.concurrent.CountDownLatch(1);
            var af=executor.submit(()->{start.await();return a.save(ap,ac,UUID.randomUUID().toString());});
            var bf=executor.submit(()->{start.await();return b.save(bp,bc,UUID.randomUUID().toString());});start.countDown();
            var av=af.get(10,java.util.concurrent.TimeUnit.SECONDS);var bv=bf.get(10,java.util.concurrent.TimeUnit.SECONDS);
            var ad=a.reader.read(a.owner,av.cardId(),deadline()).orElseThrow();var bd=b.reader.read(b.owner,bv.cardId(),deadline()).orElseThrow();
            assertThat(ad.placeId()).isEqualTo(bd.placeId());assertThat(ad.placeId().version()).isEqualTo(5);assertThat(ad.cardId()).isNotEqualTo(bd.cardId());assertThat(ad.rewardGroupId()).isNotEqualTo(bd.rewardGroupId());
            assertThat(a.reader.read(a.owner,bv.cardId(),deadline())).isEmpty();assertThat(b.reader.read(b.owner,av.cardId(),deadline())).isEmpty();
            assertThat(database.count("naver_public_places")).isOne();assertThat(database.count("place_identities")).isEqualTo(2);assertThat(database.count("user_place_cards")).isEqualTo(2);assertThat(database.count("place_reward_groups")).isEqualTo(2);
        }
    }
    @Test void sameKeyReplayAndReissuedProofWithNewKeyReuseTheUuidWithProducerOffAndNoNetwork()throws Exception {
        try(var f=new Flow()) {
            var result=f.search();var candidate=(NaverPlaceCandidate)result.results().getFirst();var proof=f.compose(result,candidate);String key=UUID.randomUUID().toString();var first=f.save(proof,candidate,key);
            f.producer.set(false);database.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            assertThat(f.save(proof,candidate,key)).isEqualTo(first);
            var reissued=f.compose(result,candidate);var replay=f.save(reissued,candidate,UUID.randomUUID().toString());
            assertThat(replay.cardId()).isEqualTo(first.cardId());assertThat(replay.outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.ALREADY_SAVED);
            assertThat(f.reader.read(f.owner,first.cardId(),deadline())).isPresent();
            assertThat(database.count("place_identities")).isEqualTo(1);assertThat(database.count("user_place_cards")).isEqualTo(1);assertThat(database.count("place_observations")).isEqualTo(1);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void currentRightsAndEpochAreCheckedBeforeCommittedReplayAndReader()throws Exception {
        try(var f=new Flow()) {
            var result=f.search();var candidate=(NaverPlaceCandidate)result.results().getFirst();var proof=f.compose(result,candidate);String key=UUID.randomUUID().toString();var saved=f.save(proof,candidate,key);
            f.profiles.set(Map.of());
            assertThatThrownBy(()->f.save(proof,candidate,key)).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE));
            assertThatThrownBy(()->f.reader.read(f.owner,saved.cardId(),deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);
            f.profiles.set(f.configuredProfiles);
            database.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();
            assertThatThrownBy(()->f.save(proof,candidate,key)).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_DATA_EPOCH_EXPIRED));
            assertThatThrownBy(()->f.reader.read(f.owner,saved.cardId(),deadline())).isInstanceOf(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.class);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void httpSearchProofCompositionAndSaveUseTheSameSignedObservationAndMapRightsFailureTo503()throws Exception {
        try(var f=new Flow()) {
            var json=tools.jackson.databind.json.JsonMapper.builder().build();
            var beans=new org.springframework.beans.factory.support.StaticListableBeanFactory();beans.addBean("save",f.saves);
            var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                    new com.pinpop.placeresolution.api.NaverMapPlaceSearchController(f.searches,ignored->f.owner,new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader()),
                    new com.pinpop.placeresolution.api.NaverSelectionProofController(f.proofs,new com.pinpop.placeresolution.application.service.BoundedPlaceSelectionProofAdmission(),ignored->f.owner,new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader(), new PlaceResolutionSourcePolicyAdapter()),
                    new com.pinpop.savedplacecard.api.NaverMapPlaceSaveController(beans.getBeanProvider(SaveNaverMapPlaceUseCase.class),ignored->f.owner)).build();
            var searched=http(mvc,"/api/v3/map-place-searches",json.writeValueAsBytes(Map.of("query","샘플카페 서울 중구")),null);assertThat(searched.getResponse().getStatus()).isEqualTo(200);
            var search=json.readTree(searched.getResponse().getContentAsByteArray());String candidate=search.path("results").get(0).path("candidateId").asString();
            assertThat(database.count("place_identities")).isZero();
            var composed=http(mvc,"/api/v3/place-selection-proofs",json.writeValueAsBytes(Map.of("selectionContext",Map.of("kind","MAP_SEARCH","requestId",search.path("searchId").asString()),"selections",List.of(Map.of("candidateId",candidate)),"mapSearchSelectionProof",search.path("selectionProof").asString())),null);
            assertThat(composed.getResponse().getStatus()).isEqualTo(200);var proof=json.readTree(composed.getResponse().getContentAsByteArray());
            byte[] body=json.writeValueAsBytes(Map.of("saveProof",proof.path("saveProof").asString(),"selectedCandidateIds",List.of(candidate),"identityChoices",List.of()));String key=UUID.randomUUID().toString();
            var saved=http(mvc,"/api/v3/saved-place-cards/from-map",body,key);assertThat(saved.getResponse().getStatus()).isEqualTo(200);assertThat(saved.getResponse().getHeader("Cache-Control")).contains("no-store");
            var response=json.readTree(saved.getResponse().getContentAsByteArray());assertThat(response.path("schemaVersion").asString()).isEqualTo("map-save.v3");
            var card=NeutralSavedPlaceCardView.from(f.reader.read(f.owner,UUID.fromString(response.path("cardId").asString()),deadline()).orElseThrow());
            assertThat(card.location().longitude()).isEqualTo("126.987388200000000");assertThat(card.category().groupCode()).isNull();assertThat(card.libraryCategory()).isEqualTo("CAFE");
            f.profiles.set(Map.of());var rejected=http(mvc,"/api/v3/saved-place-cards/from-map",body,key);
            assertThat(rejected.getResponse().getStatus()).isEqualTo(503);assertThat(json.readTree(rejected.getResponse().getContentAsByteArray()).path("code").asString()).isEqualTo("PLACE_CAPABILITY_UNAVAILABLE");
            assertThat(f.dispatches).hasValue(1);assertThat(database.count("provider_places")).isZero();assertThat(database.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void removedExactIdentityHasNoSavedBadgeButStillRestoresTheOriginalUuid()throws Exception{
        try(var f=new Flow()){
            var result=f.search();var candidate=(NaverPlaceCandidate)result.results().getFirst();var saved=f.save(f.compose(result,candidate),candidate,UUID.randomUUID().toString());var original=f.reader.read(f.owner,saved.cardId(),deadline()).orElseThrow().placeId();
            database.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where id=:card").param("card",saved.cardId()).update();
            var fresh=f.search();var restoredCandidate=(NaverPlaceCandidate)fresh.results().getFirst();assertThat(restoredCandidate.identitySelection()).isEqualTo(NaverPlaceCandidate.IdentitySelection.EXACT);assertThat(restoredCandidate.savedCardId()).isNull();
            var restored=f.save(f.compose(fresh,restoredCandidate),restoredCandidate,UUID.randomUUID().toString());assertThat(restored.cardId()).isEqualTo(saved.cardId());assertThat(f.reader.read(f.owner,restored.cardId(),deadline()).orElseThrow().placeId()).isEqualTo(original);assertThat(database.count("place_identities")).isEqualTo(1);assertThat(f.dispatches).hasValue(2);assertThat(database.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void concurrentNewRequestKeysForTheSameSignedMapObservationCommitOneUuidAndOneCard()throws Exception{
        try(var f=new Flow();var executor=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var result=f.search();var candidate=(NaverPlaceCandidate)result.results().getFirst();var proof=f.compose(result,candidate);var start=new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<SaveNaverMapPlaceUseCase.Saved> save=()->{assertThat(start.await(3,java.util.concurrent.TimeUnit.SECONDS)).isTrue();return f.save(proof,candidate,UUID.randomUUID().toString());};
            var first=executor.submit(save);var second=executor.submit(save);start.countDown();var a=first.get(10,java.util.concurrent.TimeUnit.SECONDS);var b=second.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(a.cardId()).isEqualTo(b.cardId());assertThat(List.of(a.outcome(),b.outcome())).containsExactlyInAnyOrder(SavePlaceCardBatchResult.Outcome.CREATED,SavePlaceCardBatchResult.Outcome.ALREADY_SAVED);
            for(String table:List.of("place_identities","user_place_cards","place_selection_bindings","place_observations","place_reward_groups"))assertThat(database.count(table)).as(table).isOne();
            assertThat(database.count("saved_place_card_batch_requests")).isEqualTo(2);assertThat(f.dispatches).hasValue(1);assertThat(database.count("provider_places")).isZero();assertThat(database.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void ownerLifecycleCheckCannotRunAheadOfTheActualCutoverFence()throws Exception{
        try(var f=new Flow();var executor=java.util.concurrent.Executors.newSingleThreadExecutor();var cutover=database.runtimeData.getConnection()){
            var result=f.search();var candidate=(NaverPlaceCandidate)result.results().getFirst();var proof=f.compose(result,candidate);var prepared=new AtomicInteger();
            var ownerStore=new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(database.jdbc);
            var activity=new RecordMyHomeActivityUseCase(){public void prepareOwner(UUID owner){prepared.incrementAndGet();ownerStore.prepareOwner(owner);}public void record(Activity ignored){}public void recordNeutral(NeutralActivity ignored){}};
            var save=new SaveNaverMapPlaceService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(database.runtimeData)),new JdbcNeutralPlacePersistenceStore(database.jdbc),f.proofs,f.access,f.identities,activity);
            cutover.setAutoCommit(false);try(var statement=cutover.createStatement()){statement.execute("select pg_advisory_xact_lock(hashtextextended('pinpop.place-runtime-state.v1',0))");}
            var started=new java.util.concurrent.CountDownLatch(1);var pending=executor.submit(()->{started.countDown();return save.save(new SaveNaverMapPlaceUseCase.Command(f.owner,proof.saveProof(),candidate.candidateId(),UUID.randomUUID().toString(),null,deadline()));});
            try{
                assertThat(started.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();boolean waiting=false;long until=System.nanoTime()+2_000_000_000L;
                while(System.nanoTime()<until){waiting=database.admin.sql("select exists(select 1 from pg_stat_activity where datname=current_database() and wait_event_type='Lock' and query like 'select pg_advisory_xact_lock_shared%')").query(Boolean.class).single();if(waiting)break;Thread.sleep(10);}
                assertThat(waiting).isTrue();assertThat(prepared).hasValue(0);assertThat(pending.isDone()).isFalse();
            }finally{cutover.commit();}
            assertThat(pending.get(5,java.util.concurrent.TimeUnit.SECONDS).outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);assertThat(prepared).hasValue(1);assertThat(database.count("user_place_cards")).isOne();assertThat(f.dispatches).hasValue(1);
        }
    }
    private static org.springframework.test.web.servlet.MvcResult http(org.springframework.test.web.servlet.MockMvc mvc,String route,byte[] body,String key)throws Exception {
        var request=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(route).header("X-PinPop-Place-Contract","neutral-v2").contentType("application/json").content(body);if(key!=null)request.header("Idempotency-Key",key);
        var result=mvc.perform(request).andReturn();if(!result.getRequest().isAsyncStarted())return result;
        result.getAsyncResult(10000);return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(result)).andReturn();
    }
    static UUID seedLegacyCard(UUID owner){
        UUID card=UUID.randomUUID(),place=UUID.randomUUID(),snapshot=UUID.randomUUID(),source=UUID.randomUUID();
        database.adminTx.executeWithoutResult(status->{
            database.admin.sql("set constraints all deferred").update();
            database.admin.sql("insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at) values(:id,'KAKAO',:provider,:snapshot,now(),now())").param("id",place).param("provider",Long.toUnsignedString(place.getMostSignificantBits())).param("snapshot",snapshot).update();
            database.admin.sql("insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,observation_digest,recorded_at,place_name,longitude,latitude,place_url) values(:id,:place,date_trunc('second',now()),1,decode(repeat('01',32),'hex'),now(),'Legacy fixture',126.9873882,37.5666103,'https://place.map.kakao.com/190')").param("id",snapshot).param("place",place).update();
            database.admin.sql("insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) values(:id,:owner,'INSTAGRAM',:url,'POST')").param("id",source).param("owner",owner).param("url","https://www.instagram.com/p/"+source+"/").update();
            database.admin.sql("insert into pinpop.user_place_cards(id,user_id,provider_place_fk,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision) values(:id,:owner,:place,'ACTIVE',:source,now(),now(),now(),1)").param("id",card).param("owner",owner).param("place",place).param("source",source).update();
            database.admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,provider_place_fk,provider_snapshot_id,linked_at,ai_annotation) values(:card,:source,:owner,:place,:snapshot,now(),cast(:annotation as jsonb))").param("card",card).param("source",source).param("owner",owner).param("place",place).param("snapshot",snapshot).param("annotation","{\"schemaVersion\":\"saved-place-card-source-annotation.v1\",\"captionPlaceName\":\"Legacy fixture\"}").update();
        });return card;
    }
    @Test void historicalSourceAndIdentityBindingRightsBlockSearchCompositionAndFreshSaveWithoutWrites()throws Exception{
        try(var f=new Flow()){
            var first=f.search();var one=(NaverPlaceCandidate)first.results().getFirst();var saved=f.save(f.compose(first,one),one,UUID.randomUUID().toString());
            var second=f.search();var two=(NaverPlaceCandidate)second.results().getFirst();f.save(f.compose(second,two),two,UUID.randomUUID().toString());
            var fresh=f.search();var candidate=(NaverPlaceCandidate)fresh.results().getFirst();var proof=f.compose(fresh,candidate);
            UUID old=database.admin.sql("select neutral_rights_id from pinpop.user_place_card_sources where card_id=:card").param("card",saved.cardId()).query(UUID.class).single();
            String original=database.admin.sql("select bindings::text from pinpop.place_observation_rights where id=:id").param("id",old).query(String.class).single();
            byte[] originalDigest=database.admin.sql("select binding_digest from pinpop.place_observation_rights where id=:id").param("id",old).query(byte[].class).single();
            var originalRights=new JdbcNeutralPlacePersistenceStore(database.jdbc).rights(f.owner,candidate.dataEpoch(),old);
            long observations=database.count("place_observations"),receipts=database.count("saved_place_card_batch_requests");
            database.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=:id").param("digest","b".repeat(64)).param("id",old).update();
            assertThatThrownBy(()->f.compose(fresh,candidate)).isInstanceOfSatisfying(NeutralPlaceAccessUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE));
            assertThatThrownBy(()->f.save(proof,candidate,UUID.randomUUID().toString())).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE));
            var stale=originalRights.stream().map(r->new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right(r.source(),r.rightsProfileId(),"b".repeat(64),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList();
            byte[] staleJson=tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(stale);
            database.admin.sql("update pinpop.place_observation_rights set bindings=cast(:bindings as jsonb),binding_digest=:digest where id=:id").param("bindings",new String(staleJson,StandardCharsets.UTF_8)).param("digest",java.security.MessageDigest.getInstance("SHA-256").digest(staleJson)).param("id",old).update();
            assertThatThrownBy(()->f.compose(fresh,candidate)).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
            assertThatThrownBy(()->f.save(proof,candidate,UUID.randomUUID().toString())).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE));
            assertThatThrownBy(f::search).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
            // New public identities do not retain obsolete owner-private alias/key grants. Reward bindings still retain theirs.
            database.admin.sql("update pinpop.user_place_card_sources l set neutral_observation_id=c.neutral_observation_id,neutral_rights_id=c.neutral_rights_id from pinpop.user_place_cards c where c.id=l.card_id and c.id=:card").param("card",saved.cardId()).update();
            assertThat(database.count("place_identity_bindings")).isZero();
            assertThatCode(()->f.compose(fresh,candidate)).doesNotThrowAnyException();
            assertThat(database.count("place_observations")).isEqualTo(observations);assertThat(database.count("saved_place_card_batch_requests")).isEqualTo(receipts);
            database.admin.sql("update pinpop.place_observation_rights set bindings=cast(:bindings as jsonb),binding_digest=:digest where id=:id").param("bindings",original).param("digest",originalDigest).param("id",old).update();
            assertThat(f.save(f.compose(fresh,candidate),candidate,UUID.randomUUID().toString()).cardId()).isEqualTo(saved.cardId());assertThat(f.dispatches).hasValue(4);
        }
    }
    @Test void aMatchedRewardKeyRetainsItsOwnGrantEvenWhenIdentityAndCurrentSourcesAreValid()throws Exception{
        try(var f=new Flow()){
            var first=f.search();var one=(NaverPlaceCandidate)first.results().getFirst();var saved=f.save(f.compose(first,one),one,UUID.randomUUID().toString());
            var next=f.search();var candidate=(NaverPlaceCandidate)next.results().getFirst();var proof=f.compose(next,candidate);var store=new JdbcNeutralPlacePersistenceStore(database.jdbc);
            UUID prior=database.admin.sql("select neutral_rights_id from pinpop.user_place_cards where id=:card").param("card",saved.cardId()).query(UUID.class).single();
            var original=store.rights(f.owner,candidate.dataEpoch(),prior);UUID rewardRights=UUID.randomUUID();
            var revoked=original.stream().map(r->new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right(r.source(),r.rightsProfileId(),"b".repeat(64),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList();
            database.tx.executeWithoutResult(status->store.rights(rewardRights,f.owner,candidate.dataEpoch(),revoked,Instant.now()));
            database.admin.sql("update pinpop.place_reward_bindings set rights_id=:rights where owner_id=:owner").param("rights",rewardRights).param("owner",f.owner).update();
            // The reward key is derived from a separate retained observation. Current identity/proof remain authorized.
            assertThat(f.compose(next,candidate)).isNotNull();long observations=database.count("place_observations"),receipts=database.count("saved_place_card_batch_requests");
            assertThatThrownBy(()->f.save(proof,candidate,UUID.randomUUID().toString())).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE));
            assertThat(database.count("place_observations")).isEqualTo(observations);assertThat(database.count("saved_place_card_batch_requests")).isEqualTo(receipts);assertThat(database.count("place_identities")).isOne();assertThat(database.count("user_place_cards")).isOne();
            database.admin.sql("update pinpop.place_reward_bindings set rights_id=:rights where owner_id=:owner").param("rights",prior).param("owner",f.owner).update();
            assertThat(f.save(proof,candidate,UUID.randomUUID().toString()).cardId()).isEqualTo(saved.cardId());assertThat(f.dispatches).hasValue(2);
        }
    }
    static long deadline(){return System.nanoTime()+8_000_000_000L;}
    @Test void admittedRecommendationSearchRestoresInventoryWithoutAnotherRequestAdmissionOrAnyPlaceWrite()throws Exception {
        try(var f=new Flow()){
            UUID epoch=f.access.state(f.owner).dataEpoch();
            var acquired=f.coordinator.acquireRequest(new com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand(com.pinpop.providerconcurrency.application.port.in.ProviderRoute.DAY_RECOMMENDATION,deadline(),()->false));
            NaverRecommendationSearchUseCase.Snapshot snapshot;
            try(var lease=((com.pinpop.providerconcurrency.application.port.in.AdmissionResult.Granted)acquired).lease()){
                snapshot=f.searches.searchAdmitted(new NaverRecommendationSearchUseCase.Command(f.owner,epoch,"샘플카페 서울 중구",lease.admissionId(),deadline(),()->false));
            }
            var response=snapshot.response();var candidate=(NaverPlaceCandidate)response.results().getFirst();
            var restored=f.searches.restore(new NaverRecommendationSearchUseCase.Confirmation(f.owner,epoch,response.searchId(),response.selectionProof(),candidate.candidateId(),null,deadline()));
            assertThat(restored.response().results()).singleElement().isEqualTo(candidate);
            var composed=f.compose(response,candidate);
            assertThatThrownBy(()->f.searches.restore(new NaverRecommendationSearchUseCase.Confirmation(f.owner,epoch,response.searchId(),composed.saveProof(),candidate.candidateId(),null,deadline()))).isInstanceOf(RuntimeException.class);
            assertThat(database.count("place_identities")).isZero();assertThat(database.count("user_place_cards")).isZero();
            assertThat(database.count("paid_extraction_budget_windows")).isZero(); // caller already admitted; no second map admission
            assertThat(f.dispatches).hasValue(1);
            f.searches.requireAccess(f.owner,epoch,snapshot.bindings());f.profiles.set(Map.of());
            assertThatThrownBy(()->f.searches.requireAccess(f.owner,epoch,snapshot.bindings())).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
            assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void recommendationBasicSnapshotUsesRuntimeAclAndKeepsContentChangesButExcludesRemovedOrRevokedPlaces()throws Exception {
        try(var f=new Flow();var other=new Flow(false,f.configuredProfiles)){
            var response=f.search();var candidate=(NaverPlaceCandidate)response.results().getFirst();
            var saved=f.save(f.compose(response,candidate),candidate,UUID.randomUUID().toString());
            var service=new com.pinpop.savedplacecard.application.service.recommendation.ReadDayRecommendationPlacesService(
                new com.pinpop.savedplacecard.infrastructure.neutral.JdbcDayRecommendationPlaces(database.jdbc),f.access,Clock.systemUTC());
            var own=database.tx.execute(status->service.freeze(f.owner,false,deadline()));
            assertThat(own.places()).singleElement().satisfies(place->{assertThat(place.cardId()).isEqualTo(saved.cardId());assertThat(place.name()).isEqualTo(candidate.name());assertThat(place.providerCategoryRaw()).isEqualTo(candidate.providerCategoryRaw());});
            assertThat(database.tx.execute(status->service.freeze(other.owner,false,deadline())).places()).isEmpty();
            var shared=database.tx.execute(status->service.freeze(other.owner,true,deadline()));
            assertThat(shared.places()).singleElement().satisfies(place->{assertThat(place.cardId()).isNull();assertThat(place.publicPlaceId()).isEqualTo(own.places().getFirst().publicPlaceId());});
            var keys=List.of(own.places().getFirst().key());
            f.responseCategory.set("음식점>한식");var changed=f.search();var changedCandidate=(NaverPlaceCandidate)changed.results().getFirst();
            assertThat(f.save(f.compose(changed,changedCandidate),changedCandidate,UUID.randomUUID().toString()).cardId()).isEqualTo(saved.cardId());
            assertThat(database.tx.execute(status->service.freeze(f.owner,false,deadline())).places().getFirst().category()).isEqualTo("FOOD");
            assertThat(own.places().getFirst().category()).isEqualTo("CAFE");
            assertThat(database.tx.<com.pinpop.savedplacecard.application.port.in.recommendation.ReadDayRecommendationPlacesUseCase.Access>execute(status->service.accessible(f.owner,own,keys,deadline())).places()).containsExactlyElementsOf(keys);
            assertThat(own.places().getFirst().name()).isEqualTo(candidate.name());
            database.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),revision=revision+1 where id=:id").param("id",saved.cardId()).update();
            assertThat(database.tx.<com.pinpop.savedplacecard.application.port.in.recommendation.ReadDayRecommendationPlacesUseCase.Access>execute(status->service.accessible(f.owner,own,keys,deadline())).places()).isEmpty();
            var publicKeys=List.of(shared.places().getFirst().key());
            assertThat(database.tx.<com.pinpop.savedplacecard.application.port.in.recommendation.ReadDayRecommendationPlacesUseCase.Access>execute(status->service.accessible(other.owner,shared,publicKeys,deadline())).places()).containsExactlyElementsOf(publicKeys);
            f.profiles.set(Map.of());
            assertThat(database.tx.<com.pinpop.savedplacecard.application.port.in.recommendation.ReadDayRecommendationPlacesUseCase.Access>execute(status->service.accessible(other.owner,shared,publicKeys,deadline())).places()).isEmpty();
            assertThat(f.dispatches).hasValue(2);assertThat(database.count("user_place_cards")).isOne();
        }
    }
    @Test void sourceSnapshotToAdmittedLocalAndFinalModelProducesARealNaverDayWireWithoutSaving()throws Exception {
        try(var f=new Flow()){
            var json=tools.jackson.databind.json.JsonMapper.builder().build();
            var store=org.mockito.Mockito.mock(com.pinpop.recommendation.application.port.out.RecommendationStore.class);
            org.mockito.Mockito.when(store.preference(f.owner)).thenReturn(new com.pinpop.recommendation.application.port.out.RecommendationStore.Preference("",null,null));
            var budgets=(com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation)operation->new com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.Reservation(true,0);
            var paid=new SyncExtractionAdmissionService(new PaidAdmissionPolicy(true,10,1,10000,100,100,1000,100,100,100),budgets);
            var prompts=new ArrayList<com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand>();
            com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase model=command->{
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();prompts.add(command);
                assertThat(command.input().text()).doesNotContain(f.owner.toString(),"selectionProof","https://","websiteUrl");
                var success=org.mockito.Mockito.mock(com.pinpop.modelinference.application.port.in.RunStructuredPromptResult.Succeeded.class);
                org.mockito.Mockito.when(success.json()).thenReturn(prompts.size()==1?
                    "{\"kind\":\"DAY_ITINERARY\",\"region\":\"서울특별시 중구\",\"startTime\":null,\"endTime\":null,\"requiredPlaces\":[],\"roles\":[{\"name\":\"카페\",\"searchQuery\":\"카페\",\"category\":\"CAFE\"}]}" :
                    "{\"selections\":[{\"candidateId\":\"p1\",\"reason\":\"요청한 카페 방문\",\"arrivalTime\":\"10:00\",\"stayMinutes\":60}]}");return success;
            };
            var interpretation=new com.pinpop.modelinference.application.port.in.StructuredPromptProfile("day-recommendation-interpretation","day-itinerary-input-v1","gemini-3.5-flash-lite","interpret","{}",32768);
            var selection=new com.pinpop.modelinference.application.port.in.StructuredPromptProfile("day-recommendation-selection","day-itinerary-input-v1","gemini-3.5-flash-lite","select","{}",32768);
            var calls=new com.pinpop.recommendation.bootstrap.PaidDayRecommendationCalls(paid,budgets,f.coordinator,()->true,
                ()->new com.pinpop.modelinference.application.port.in.ModelInferenceReadiness.Ready(new com.pinpop.modelinference.application.port.in.ModelInferenceSession(){}),model,
                (inputs,timeout)->{throw new AssertionError("No DB vector requires no embedding");},f.searches,interpretation,selection);
            var core=new com.pinpop.recommendation.application.service.RecommendDayService(store,new com.pinpop.recommendation.bootstrap.RecommendationTransactionsAdapter(new JdbcTransactionManager(database.runtimeData)),calls,Clock.systemUTC());
            var places=new com.pinpop.savedplacecard.application.service.recommendation.ReadDayRecommendationPlacesService(new com.pinpop.savedplacecard.infrastructure.neutral.JdbcDayRecommendationPlaces(database.jdbc),f.access,Clock.systemUTC());
            var source=new com.pinpop.savedplacecard.bootstrap.recommendation.DayRecommendationSourceAdapter(core,places,null,new com.pinpop.recommendation.application.port.in.RecommendationSourcePermissions(List.of()),database.tx);
            var result=source.recommend(new com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.Request(f.owner,com.pinpop.recommendation.application.port.in.RecommendationUseCase.Scope.ALL_PLACES,"카페에 가는 하루 일정","서울특별시 중구",null,null,null,false,"AUTO",List.of(),List.of(),deadline()));
            assertThat(result.status()).isEqualTo("READY");assertThat(result.kind()).isEqualTo("DAY_ITINERARY");assertThat(result.items()).singleElement().satisfies(item->{assertThat(item.source()).isEqualTo("NAVER");assertThat(item.naverCandidate().get("identityScheme")).isEqualTo("NAVER_LOCAL_PUBLIC_V1");assertThat(item.coordinate().kind()).isEqualTo("NAVER_POI");});
            assertThat(result.searchContexts()).hasSize(1);assertThat(result.timetable().stops().getFirst().candidateId()).isEqualTo(result.items().getFirst().candidateId());
            assertThat(prompts).hasSize(2);assertThat(prompts.get(0).admissionLease()).isSameAs(prompts.get(1).admissionLease());
            var output=java.nio.file.Path.of("build/day-recommendation/real-naver-wire.json");java.nio.file.Files.createDirectories(output.getParent());java.nio.file.Files.write(output,json.writeValueAsBytes(result));
            assertThat(f.dispatches).hasValue(1);assertThat(database.count("user_place_cards")).isZero();assertThat(database.count("place_identities")).isZero();
        }
    }
    static final class Flow implements AutoCloseable {
        final AtomicInteger localTotal = new AtomicInteger(1);
        final AtomicReference<String> responseCategory=new AtomicReference<>("카페,디저트>카페");
        final UUID owner=UUID.randomUUID();final AtomicInteger dispatches=new AtomicInteger();final AtomicBoolean producer=new AtomicBoolean(true);
        final HttpServer server;final JdkKakaoHttpTransport transport;final BoundedProviderConcurrencyCoordinator coordinator;
        final Map<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration> configuredProfiles;
        final AtomicReference<Map<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration>> profiles;
        final AtomicReference<com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.Source> sourceAuthority=new AtomicReference<>();
        final NeutralPlaceAccessService access;final NaverCandidateAuthorityService identities;
        final NaverMapPlaceSearchService searches;final NaverSelectionProofService proofs;final SaveNaverMapPlaceService saves;final ReadNeutralSavedPlaceService reader;
        Flow()throws Exception {this(true,null);}
        Flow(boolean reset,Map<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration> sharedProfiles)throws Exception {this(reset,sharedProfiles,false);}
        Flow(boolean reset,Map<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration> sharedProfiles,boolean fixedPolicy)throws Exception {
            this(database, reset, sharedProfiles, fixedPolicy);
        }
        Flow(MapVisitPostgresFixture database, boolean reset,
                Map<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration> sharedProfiles,
                boolean fixedPolicy)throws Exception {
            if(reset)database.reset(owner);else database.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",owner).update();database.admin.sql("truncate pinpop.paid_extraction_budget_windows").update();database.admin.sql("update pinpop.place_runtime_state set producer_enabled=true where singleton").update();
            var jdbc=new JdbcTemplate(database.runtimeData);var clock=Clock.systemUTC();Instant now=clock.instant();var configs=new EnumMap<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration>(NeutralPlaceAccessUseCase.Source.class);
            for(var source:NeutralPlaceAccessUseCase.Source.values()) {
                var profile=new PlaceRightsProfile(NeutralPlaceContracts.Source.valueOf(source.name()),source.name()+"-synthetic","account","app","synthetic-loopback-permission","a".repeat(64),EnumSet.allOf(NeutralPlaceContracts.Capability.class),NeutralPlaceContracts.PROJECTION_FIELDS.stream().sorted().toList(),now.minusSeconds(60),now.plusSeconds(3600),now.plusSeconds(7200),"purge-expired",false,false);
                configs.put(source,new NeutralPlaceAccessService.Configuration(profile,"account","app"));
            }
            configuredProfiles=sharedProfiles==null?Map.copyOf(configs):sharedProfiles;profiles=new AtomicReference<>(configuredProfiles);
            access=fixedPolicy?new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(jdbc),producer::get,clock):new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(jdbc),profiles::get,producer::get,clock);
            identities=new NaverCandidateAuthorityService(new JdbcNeutralIdentityLookupStore(jdbc),access);
            var authority=new JdbcNeutralProofAuthority(jdbc,(a,b,c,d,e)->sourceAuthority.get());
            proofs=new NaverSelectionProofService(PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test"),clock,new SecureRandom(),access,identities,authority);
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/search/v1/local",exchange->{
                dispatches.incrementAndGet();byte[] body=("{\"total\":" + localTotal.get() + ",\"items\":[{\"title\":\"샘플카페\",\"roadAddress\":\"서울특별시 중구 세종대로 1\",\"address\":\"서울특별시 중구 태평로1가 1\",\"category\":\"카페,디저트>카페\",\"mapx\":\"1269873882\",\"mapy\":\"375666103\",\"link\":\"https://example.test/website\"}]}".replace("카페,디저트>카페",responseCategory.get())).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
            });server.start();int port=server.getAddress().getPort();String origin="http://127.0.0.1:"+port;
            transport=new JdkKakaoHttpTransport(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build());
            var adapter=new NaverDiscoveryAdapter(transport,new NaverDiscoveryAdapter.Endpoints(URI.create(origin+"/search/v1/local"),URI.create(origin+"/map-geocode/v2/geocode"),URI.create(origin+"/extract")),new NaverDiscoveryAdapter.Credentials("test-hub","test-hub-secret","test-maps","test-maps-secret","test-extract"),Map.of());
            coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
            var dispatcher=new NaverDiscoveryDispatcher(adapter,coordinator);var policy=new PaidAdmissionPolicy(true,10,1,10000,100,100,1000,100,100,100);
            var budget=new TransactionalPaidProviderBudget(new JdbcPaidProviderBudget(database.jdbc,policy),database.tx);
            var paid=new SyncExtractionAdmissionService(policy,new PaidProviderBudgetReservationService(budget));
            searches=new NaverMapPlaceSearchService(producer::get,paid,coordinator,dispatcher,access,identities,proofs,clock);
            var transactions=new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(database.runtimeData));var store=new JdbcNeutralPlacePersistenceStore(database.jdbc);
            saves=new SaveNaverMapPlaceService(transactions,store,proofs,access,identities,RecordMyHomeActivityUseCase.disabled());reader=new ReadNeutralSavedPlaceService(transactions,store,access);
        }
        NaverMapPlaceSearchUseCase.Response search(){return (NaverMapPlaceSearchUseCase.Response)searches.search(new NaverMapPlaceSearchUseCase.Command(owner,"샘플카페 서울 중구",deadline(),()->false));}
        NaverSelectionProofUseCase.Issued compose(NaverMapPlaceSearchUseCase.Response response,NaverPlaceCandidate candidate){return proofs.compose(new NaverSelectionProofUseCase.Command(owner,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MAP_SEARCH,response.searchId(),0),null,response.selectionProof(),null,List.of(),List.of(new NaverSelectionProofUseCase.Input(candidate.candidateId(),null,null,null,null)),deadline()));}
        SaveNaverMapPlaceUseCase.Saved save(NaverSelectionProofUseCase.Issued proof,NaverPlaceCandidate candidate,String key){return saves.save(new SaveNaverMapPlaceUseCase.Command(owner,proof.saveProof(),candidate.candidateId(),key,null,deadline()));}
        public void close(){coordinator.close();transport.close();server.stop(0);}
    }
}
