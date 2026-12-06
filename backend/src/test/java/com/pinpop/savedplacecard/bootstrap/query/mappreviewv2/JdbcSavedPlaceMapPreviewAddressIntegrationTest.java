package com.pinpop.savedplacecard.bootstrap.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import com.pinpop.savedplacecard.domain.*;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.*;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import com.pinpop.savedplacecard.application.service.query.mappreviewv2.SavedPlaceMapPreviewQueryService;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcSavedPlaceMapPreviewAddressIntegrationTest {
    static PostgreSQLContainer postgres;
    static JdbcClient admin, readOnly;
    static TransactionTemplate transactions;
    static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000981");
    static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000982");
    static final SavedPlaceCardV3ReplayVerifierPort.Binding BINDING = new SavedPlaceCardV3ReplayVerifierPort.Binding("fixture", new byte[32]);
    @BeforeAll static void database() throws Exception {
        postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator");
        postgres.start();
        var data = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        try (var connection = data.getConnection(); var paths = Files.list(Path.of("../infra/postgresql/sql"))) {
            for (var path : paths.filter(p -> p.getFileName().toString().matches("V(?:[1-9]|1[0-5])__.*\\.sql"))
                .sorted(Comparator.comparingInt(p -> Integer.parseInt(p.getFileName().toString().split("__")[0].substring(1)))).toList())
                try (var statement = connection.createStatement()) { statement.execute(Files.readString(path)); }
        }
        admin = JdbcClient.create(data);
        transactions = new TransactionTemplate(new JdbcTransactionManager(data));
        admin.sql("create role address_read_only login password 'disposable-fixture-only'").update();
        admin.sql("grant usage on schema pinpop to address_read_only").update();
        admin.sql("grant select on all tables in schema pinpop to address_read_only").update();
        readOnly = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), "address_read_only", "disposable-fixture-only"));
        for (var owner : List.of(OWNER, OTHER)) admin.sql("insert into pinpop.auth_users (id,status,created_at,updated_at) values (:id,'ACTIVE',now(),now())").param("id", owner).update();
    }
    @AfterAll static void stop() { if (postgres != null) postgres.stop(); }

    @Test void inclusiveAddressUsesOnlyStoredUserTextAndKeepsDefaultV1PrivateRowsOut() {
        var place = new UserConfirmedPlace(UUID.randomUUID(), "주소 확인 장소", "서울 Ａ길 12", "126.000000000000000", "37.000000000000000", null);
        var batch = new SavedPlaceCardBatch(OWNER, new SavedPlaceCardBatch.Source("https://www.instagram.com/p/ADDRESSFIXTURE/", "INSTAGRAM", "UNKNOWN", null),
            List.of(SavedPlaceCardBatch.Selection.userConfirmed(0, place)), CanonicalSavedPlaceDigests.idempotency(UUID.randomUUID().toString()), BINDING.verifier(), null, true);
        var saved = transactions.execute(status -> new JdbcSavedPlaceCardPersistenceAdapter(admin).save(batch,
            new SavedPlaceCardPersistenceIds(UUID.randomUUID(), UUID.randomUUID(), List.of(new SavedPlaceCardPersistenceIds.SelectionIds(0, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))), BINDING));
        UUID card = saved.items().getFirst().cardId();
        var service = new SavedPlaceMapPreviewQueryService(new JdbcSavedPlaceMapPreviewQueryAdapter(readOnly),
            new AesGcmSavedPlaceMapPreviewCursorAdapter(SavedPlaceMapPreviewCursorKeyring.parse("test=" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]), "test"), Clock.systemUTC()));
        var v2 = ((ListSavedPlaceMapPreviewsResult.Listed) service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, true, true))).page();
        assertThat(v2.schemaVersion()).isEqualTo(SavedPlaceMapPreviewPage.ADDRESS_SCHEMA_VERSION);
        assertThat(v2.items()).singleElement().satisfies(item -> { assertThat(item.cardId()).isEqualTo(card); assertThat(item.displayAddress()).isEqualTo(place.address()); });
        var v1 = ((ListSavedPlaceMapPreviewsResult.Listed) service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, true))).page();
        assertThat(v1.schemaVersion()).isEqualTo(SavedPlaceMapPreviewPage.SCHEMA_VERSION);
        assertThat(v1.items()).singleElement().satisfies(item -> assertThat(item.displayAddress()).isNull());
        assertThat(((ListSavedPlaceMapPreviewsResult.Listed) service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, false, true))).page().items()).isEmpty();
        assertThat(((ListSavedPlaceMapPreviewsResult.Listed) service.list(new ListSavedPlaceMapPreviewsQuery(OTHER, null, true, true))).page().items()).isEmpty();
        admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now() where id=:id").param("id", card).update();
        assertThat(((ListSavedPlaceMapPreviewsResult.Listed) service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, true, true))).page().items()).isEmpty();
        var observed = java.time.Instant.parse("2026-09-20T00:00:00Z");
        var provisional = new SavedPlaceCardBatch.Selection(0, "KAKAO", "981123", observed, observed.getEpochSecond(), 1,
            "Kakao fixture", null, null, null, null, "지번 Ａ주소", "도로 Ｂ주소", new java.math.BigDecimal("126"), new java.math.BigDecimal("37"),
            "https://place.map.kakao.com/981123", null, new byte[32], null, "MANUAL_USER_SELECTED", null);
        var selection = new SavedPlaceCardBatch.Selection(0, "KAKAO", "981123", observed, observed.getEpochSecond(), 1,
            "Kakao fixture", null, null, null, null, "지번 Ａ주소", "도로 Ｂ주소", new java.math.BigDecimal("126"), new java.math.BigDecimal("37"),
            "https://place.map.kakao.com/981123", null, CanonicalSavedPlaceDigests.observation(provisional), null, "MANUAL_USER_SELECTED", null);
        var providerBatch = new SavedPlaceCardBatch(OWNER, batch.source(), List.of(selection), CanonicalSavedPlaceDigests.idempotency(UUID.randomUUID().toString()), CanonicalSavedPlaceDigests.batchFingerprintV4(batch.source(), List.of(selection)), null, false);
        transactions.execute(status -> new JdbcSavedPlaceCardPersistenceAdapter(admin).save(providerBatch,
            new SavedPlaceCardPersistenceIds(UUID.randomUUID(), UUID.randomUUID(), List.of(new SavedPlaceCardPersistenceIds.SelectionIds(0, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))), BINDING));
        assertBothModes(service, "도로 Ｂ주소");
        admin.sql("update pinpop.provider_place_snapshots set road_address_name=:blank").param("blank", "\ufeff").update();
        assertBothModes(service, "지번 Ａ주소");
        admin.sql("update pinpop.provider_place_snapshots set address_name=:blank").param("blank", "\ufeff").update();
        assertBothModes(service, null);
        assertThat(((ListSavedPlaceMapPreviewsResult.Listed) service.list(new ListSavedPlaceMapPreviewsQuery(OTHER, null, true, true))).page().items()).isEmpty();
    }
    private static void assertBothModes(SavedPlaceMapPreviewQueryService service, String address) {
        for (boolean inclusive : new boolean[] {false, true}) {
            var page = ((ListSavedPlaceMapPreviewsResult.Listed) service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null, inclusive, true))).page();
            assertThat(page.items()).singleElement().satisfies(item -> assertThat(item.displayAddress()).isEqualTo(address));
        }
    }
}
