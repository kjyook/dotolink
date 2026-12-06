package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRetentionSavedPlaces;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRetentionSavedPlaces.LibraryProfile;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RetentionNotificationPublicNameIntegrationTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void usesAnAuthorizedPublicNameAndFallsBackWhenThePublicProjectionIsRemoved(boolean servicePolicy) throws Exception {
        try (var db = new MapVisitPostgresFixture(60, MapVisitPostgresFixture.vectorImage());
                var flow = new NaverMapSaveIntegrationTest.Flow(db, true, null, servicePolicy)) {
            var result = flow.search();
            var candidate = (NaverPlaceCandidate) result.results().getFirst();
            var saved = flow.save(flow.compose(result, candidate), candidate, UUID.randomUUID().toString());
            var places = new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.neutral(true));
            var recommended = places.latest(flow.owner).orElseThrow();
            assertThat(recommended.cardId()).isEqualTo(saved.cardId());
            assertThat(recommended.publicDisplayName()).isEqualTo("샘플카페");
            var legacy = new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.legacy(false, false));
            assertThat(legacy.latest(flow.owner)).isEmpty();
            assertThat(legacy.isVisible(flow.owner, saved.cardId())).isFalse();

            db.adminTx.executeWithoutResult(tx -> db.admin.sql("delete from pinpop.naver_public_places").update());
            assertThat(places.latest(flow.owner)).hasValueSatisfying(card -> {
                assertThat(card.cardId()).isEqualTo(saved.cardId());
                assertThat(card.publicDisplayName()).isNull();
            });
        }
    }

    @Test
    void matchesTheLibrarySourceProjectionBeforeChoosingTheLatestCard() throws Exception {
        try (var db = new MapVisitPostgresFixture(60, MapVisitPostgresFixture.vectorImage())) {
            UUID owner = UUID.randomUUID();
            db.reset(owner);
            var writer = new JdbcNeutralPlacePersistenceStore(db.jdbc);
            Instant now = Instant.now();
            UUID visible = savePrivate(db, writer, owner, "older", now.minusSeconds(60));
            assertThat(new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.legacy(false, false)).latest(owner)).isEmpty();
            assertThat(new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.legacy(false, true)).latest(owner))
                .hasValueSatisfying(card -> assertThat(card.cardId()).isEqualTo(visible));
            UUID hidden = savePrivate(db, writer, owner, "newer", now);
            assertThat(db.admin.sql("""
                update pinpop.user_sources set platform = 'TIKTOK', resolved_content_type = 'VIDEO',
                    normalized_url = 'https://www.tiktok.com/@pinpop/video/12345', source_event_key = 'TIKTOK:12345',
                    data_epoch = null, neutral_place_id = null
                where id = (select representative_source_id from pinpop.user_place_cards where id = :card)
                """).param("card", hidden).update()).isEqualTo(1);

            var commonReader = new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.neutral(false));
            assertThat(commonReader.latest(owner).orElseThrow().cardId()).isEqualTo(visible);
            assertThat(commonReader.isVisible(owner, hidden)).isFalse();

            var tiktokReader = new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.neutral(true));
            assertThat(tiktokReader.latest(owner).orElseThrow().cardId()).isEqualTo(hidden);
            assertThat(tiktokReader.isVisible(owner, hidden)).isTrue();
        }
    }

    private static UUID savePrivate(MapVisitPostgresFixture db, JdbcNeutralPlacePersistenceStore writer,
            UUID owner, String slug, Instant time) {
        return db.tx.execute(tx -> writer.privateCard(owner, "https://www.instagram.com/p/" + slug + "/",
            new UserConfirmedPlace(UUID.randomUUID(), "저장 장소", "서울", "126.987388200000000",
                "37.566610300000000", null), time)).cardId();
    }
}
