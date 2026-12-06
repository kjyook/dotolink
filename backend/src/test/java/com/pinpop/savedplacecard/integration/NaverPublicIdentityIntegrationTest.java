package com.pinpop.savedplacecard.integration;
import static org.assertj.core.api.Assertions.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.*;
import org.junit.jupiter.api.*;
class NaverPublicIdentityIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    static void legacy(UUID owner){var db=NaverMapSaveIntegrationTest.database;db.adminTx.executeWithoutResult(tx->{
        db.admin.sql("update pinpop.place_identities set public_place_id=null where owner_id=:owner").param("owner",owner).update();
        db.admin.sql("update pinpop.place_observations set identity_scheme=null,public_observation_id=null where owner_id=:owner").param("owner",owner).update();
        db.admin.sql("delete from pinpop.naver_public_places").update();
    });}
    @Test void publicPointerMovesByWholeObservationAndNeverChangesAnExistingPrivateCard()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            var store=new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc);
            var tuple=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(c.name(),c.roadAddress(),c.lotAddress());var original=store.currentPublicObservation(tuple.publicId()).orElseThrow();
            var right=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right(original.right().source(),original.right().rightsProfileId(),original.right().rightsProfileDigest(),com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.PROJECTION_FIELDS.stream().sorted().toList(),original.right().validUntil(),original.right().retentionDeadline());
            UUID[] ids=new UUID[2];
            for(int index=0;index<2;index++) {
                int current=index;var time=original.observation().observedAt().plusSeconds(index==0?-1:1);
                var point=c.coordinate();var content=new NaverPlaceObservation.Content(c.name(),c.providerCategoryRaw(),c.libraryCategory(),c.categoryPolicyVersion(),c.roadAddress(),c.lotAddress(),point,null,index==0?"https://older.example":"https://newer.example",null,NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL);
                var observed=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Observation(content.name(),content.providerCategoryRaw(),content.libraryCategory().name(),content.categoryPolicyVersion(),content.roadAddress(),content.lotAddress(),point.lng(),point.lat(),point.kind().name(),content.websiteUrl(),null,"NAVER_LOCAL",content.digest(),time);
                db.tx.executeWithoutResult(status->{store.lockPublicPlaces(List.of(tuple));ids[current]=store.shareObservation(tuple,observed,right);});
                assertThat(store.currentPublicObservation(tuple.publicId()).orElseThrow().observationId()).isEqualTo(index==0?original.observationId():ids[index]);
            }
            assertThat(store.currentPublicObservation(tuple.publicId()).orElseThrow().observation().websiteUrl()).isEqualTo("https://newer.example");assertThat(f.reader.read(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow().observation().websiteUrl()).isEqualTo(original.observation().websiteUrl());assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("naver_public_place_observations")).isEqualTo(3);
        }
    }
    @Test void uniqueLegacyExactCardIsVisibleBeforeSaveAndLazyBindPreservesCardAndReward()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            UUID binding=db.admin.sql("select neutral_place_id from pinpop.user_place_cards where id=:card").param("card",saved.cardId()).query(UUID.class).single();legacy(f.owner);
            assertThat(f.reader.read(f.owner,saved.cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow().placeId()).isEqualTo(binding);
            var next=f.search();var exact=(NaverPlaceCandidate)next.results().getFirst();assertThat(exact.identitySelection()).isEqualTo(NaverPlaceCandidate.IdentitySelection.EXACT);assertThat(exact.savedCardId()).isEqualTo(saved.cardId());assertThat(exact.placeId()).isEqualTo(c.placeId());
            var restored=f.save(f.compose(next,exact),exact,UUID.randomUUID().toString());assertThat(restored.cardId()).isEqualTo(saved.cardId());assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_reward_groups")).isOne();
            assertThat(db.admin.sql("select public_place_id from pinpop.place_identities where id=:id").param("id",binding).query(UUID.class).single()).isEqualTo(c.placeId());
        }
    }
    @Test void ambiguousLegacyTuplesFailBeforeCandidateExposureWithoutCreatingAnotherCard()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,c),c,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;legacy(f.owner);
            UUID oldBinding=db.admin.sql("select neutral_place_id from pinpop.user_place_cards where id=:card").param("card",saved.cardId()).query(UUID.class).single(),newBinding=UUID.randomUUID(),newObservation=UUID.randomUUID(),newCard=UUID.randomUUID();
            db.adminTx.executeWithoutResult(tx->{
                db.admin.sql("insert into pinpop.place_identities select (jsonb_populate_record(null::pinpop.place_identities,to_jsonb(i)||jsonb_build_object('id',cast(:id as uuid),'current_observation_id',null))).* from pinpop.place_identities i where id=:old").param("id",newBinding).param("old",oldBinding).update();
                db.admin.sql("insert into pinpop.place_observations select (jsonb_populate_record(null::pinpop.place_observations,to_jsonb(o)||jsonb_build_object('id',cast(:id as uuid),'place_id',cast(:place as uuid)))).* from pinpop.place_observations o where id=(select neutral_observation_id from pinpop.user_place_cards where id=:card)").param("id",newObservation).param("place",newBinding).param("card",saved.cardId()).update();
                db.admin.sql("update pinpop.place_identities set current_observation_id=:observation where id=:id").param("observation",newObservation).param("id",newBinding).update();
                db.admin.sql("insert into pinpop.user_place_cards select (jsonb_populate_record(null::pinpop.user_place_cards,to_jsonb(c)||jsonb_build_object('id',cast(:id as uuid),'neutral_place_id',cast(:place as uuid),'neutral_observation_id',cast(:observation as uuid)))).* from pinpop.user_place_cards c where id=:old").param("id",newCard).param("place",newBinding).param("observation",newObservation).param("old",saved.cardId()).update();
                db.admin.sql("insert into pinpop.user_place_card_sources select (jsonb_populate_record(null::pinpop.user_place_card_sources,to_jsonb(s)||jsonb_build_object('card_id',cast(:card as uuid),'neutral_place_id',cast(:place as uuid),'neutral_observation_id',cast(:observation as uuid)))).* from pinpop.user_place_card_sources s where card_id=:old").param("card",newCard).param("place",newBinding).param("observation",newObservation).param("old",saved.cardId()).update();
            });
            assertThatThrownBy(f::search).isInstanceOfSatisfying(NaverCandidateAuthorityUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(NaverCandidateAuthorityUseCase.Code.IDENTITY_CONFLICT));assertThat(db.count("user_place_cards")).isEqualTo(2);assertThat(db.count("naver_public_places")).isZero();
        }
    }
    @Test void publicHashCollisionNeverOverwritesTheStoredTupleOrCommitsPrivateEffects()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var c=(NaverPlaceCandidate)search.results().getFirst();var proof=f.compose(search,c);var db=NaverMapSaveIntegrationTest.database;
            db.admin.sql("insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address) values(:id,'naver-local-place.v1','다른 tuple','ROAD','서울 중구 다른주소 1')").param("id",c.placeId()).update();
            assertThatThrownBy(()->f.save(proof,c,UUID.randomUUID().toString())).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.IDENTITY_CONFLICT));assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("place_reward_groups")).isZero();assertThat(db.count("naver_public_place_observations")).isZero();
            assertThat(db.admin.sql("select normalized_title from pinpop.naver_public_places").query(String.class).single()).isEqualTo("다른 tuple");
        }
    }
    @Test void coordinateCollisionAcrossOwnersRollsBackAndOwnerDeletionPreservesOtherPrivateData()throws Exception {
        try(var a=new NaverMapSaveIntegrationTest.Flow();var b=new NaverMapSaveIntegrationTest.Flow(false,a.configuredProfiles)) {
            var first=a.search();var ca=(NaverPlaceCandidate)first.results().getFirst();var sa=a.save(a.compose(first,ca),ca,UUID.randomUUID().toString());var db=NaverMapSaveIntegrationTest.database;
            b.server.removeContext("/search/v1/local");b.server.createContext("/search/v1/local",exchange->{b.dispatches.incrementAndGet();byte[] bytes=tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(Map.of("items",List.of(Map.of("title",ca.name(),"category","카페,디저트>카페","roadAddress",ca.roadAddress(),"address",ca.lotAddress(),"mapx","1269873882","mapy","375696103"))));exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();});
            var conflicting=b.search();var cb=(NaverPlaceCandidate)conflicting.results().getFirst();assertThat(cb.placeId()).isEqualTo(ca.placeId());var proof=b.compose(conflicting,cb);
            assertThatThrownBy(()->b.save(proof,cb,UUID.randomUUID().toString())).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.IDENTITY_CONFLICT));assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("naver_public_places")).isOne();
            // The same provider tuple at its valid coordinate converges for a second owner.
            b.server.removeContext("/search/v1/local");b.server.createContext("/search/v1/local",exchange->{byte[] bytes=tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(Map.of("items",List.of(Map.of("title",ca.name(),"category","카페,디저트>카페","roadAddress",ca.roadAddress(),"address",ca.lotAddress(),"mapx","1269873882","mapy","375666103"))));exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();});
            var valid=b.search();var good=(NaverPlaceCandidate)valid.results().getFirst();var sb=b.save(b.compose(valid,good),good,UUID.randomUUID().toString());assertThat(sb.cardId()).isNotEqualTo(sa.cardId());
            db.admin.sql("delete from pinpop.auth_users where id=:owner").param("owner",a.owner).update();assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("naver_public_places")).isOne();assertThat(b.reader.read(b.owner,sb.cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow().placeId()).isEqualTo(ca.placeId());assertThat(b.reader.read(b.owner,sa.cardId(),NaverMapSaveIntegrationTest.deadline())).isEmpty();
        }
    }
}
