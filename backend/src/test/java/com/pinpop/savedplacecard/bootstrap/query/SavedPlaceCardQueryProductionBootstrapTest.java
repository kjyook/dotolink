package com.pinpop.savedplacecard.bootstrap.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.Base64;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.auth.bootstrap.database.RecordingPostgresDriver;
import com.pinpop.auth.bootstrap.database.StubJdbc;
import com.pinpop.auth.bootstrap.persistence.AuthCryptoSentinelVerifier;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentRuntimeReadiness;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailUseCase;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2UseCase;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsUseCase;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
		classes = PinpopBackendApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("api")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ResourceLock("recording-postgres-driver")
abstract class SavedPlaceCardQueryProductionBootstrapSupport {

	private static com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase readyDatabase;

	private static final String CURSOR_KEY = key(1);

	private static final String CREDENTIAL_KEY = key(2);

	private static final String BINDING_KEY = key(3);

	private static final String SUBJECT_KEY = key(4);

	private static final String LOGIN_ATTEMPT_KEY = key(5);

	private static final String PII_KEY = key(6);

	private static final String RETRY_KEY = key(7);

	@Autowired
	ApplicationContext applicationContext;

	@MockitoBean
	AuthCryptoSentinelVerifier cryptoSentinelVerifier;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("pinpop.auth.enabled", () -> "true");
		registry.add("pinpop.auth.serving-enabled", () -> "true");
		registry.add("pinpop.auth.db.jdbc-url",
				() -> readyDatabase == null ? "jdbc:postgresql://127.0.0.1:5432/pinpop" : "jdbc:postgresql://127.0.0.1:" + readyDatabase.postgres.getMappedPort(5432) + "/pinpop");
		registry.add("pinpop.auth.db.username", () -> "pinpop_auth_runtime");
		registry.add("pinpop.auth.db.password", () -> readyDatabase == null ? "configured-password" : ((org.springframework.jdbc.datasource.DriverManagerDataSource) readyDatabase.runtime).getPassword());
		registry.add("pinpop.saved-place-card-query.enabled", () -> "true");
		registry.add("pinpop.saved-place-card-query.cursor.keys",
				() -> "k1=" + CURSOR_KEY);
		registry.add("pinpop.saved-place-card-query.cursor.active-kid", () -> "k1");
		registry.add("PINPOP_WEB_PUBLIC_ORIGIN", () -> "http://127.0.0.1:18080");
		registry.add("PINPOP_AUTH_TERMS_VERSION", () -> "terms-v1");
		registry.add("PINPOP_AUTH_PRIVACY_VERSION", () -> "privacy-v1");
		registry.add("PINPOP_KAKAO_LOGIN_ADMIN_KEY", () -> "test-admin-key");
		registry.add("pinpop.auth.credential-digest-keys",
				() -> "k1=" + CREDENTIAL_KEY);
		registry.add("pinpop.auth.credential-digest-active-kid", () -> "k1");
		registry.add("pinpop.auth.binding-hmac-keys", () -> "k1=" + BINDING_KEY);
		registry.add("pinpop.auth.binding-hmac-active-kid", () -> "k1");
		registry.add("pinpop.auth.subject-lookup-key-v1", () -> SUBJECT_KEY);
		registry.add("pinpop.auth.login-attempt-keys", () -> "k1=" + LOGIN_ATTEMPT_KEY);
		registry.add("pinpop.auth.login-attempt-active-kid", () -> "k1");
		registry.add("pinpop.auth.pii-keys", () -> "k1=" + PII_KEY);
		registry.add("pinpop.auth.pii-active-kid", () -> "k1");
		registry.add("pinpop.auth.retry-envelope-keys", () -> "k1=" + RETRY_KEY);
		registry.add("pinpop.auth.retry-envelope-active-kid", () -> "k1");
	}

	void assertNoQueryGraph() {
		assertThat(this.applicationContext
				.getBeanNamesForType(SavedPlaceCardQueryRepository.class)).isEmpty();
		assertThat(this.applicationContext
				.getBeanNamesForType(SavedPlaceCardCursorPort.class)).isEmpty();
		assertThat(this.applicationContext
				.getBeanNamesForType(GetSavedPlaceCardDetailUseCase.class)).isEmpty();
		assertThat(this.applicationContext
				.getBeanNamesForType(ListSavedPlaceCardsUseCase.class)).isEmpty();
	}

	static void install(StubJdbc.Script script) throws SQLException {
		RecordingPostgresDriver.install();
		RecordingPostgresDriver.script(script);
	}

	static void installReadyDatabase(int version) throws Exception {
        // Healthy production scans need real named constraint metadata, not the count-only stub.
        readyDatabase = new com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase();
        try {
            readyDatabase.migrate(version);
            var path = java.nio.file.Path.of("..", "infra", "postgresql", "sql", "V22__add_native_apple_auth.sql");
            var sql = java.nio.file.Files.readString(path);
            try (var connection = readyDatabase.migrator.getConnection(); var statement = connection.createStatement()) {
                statement.execute(sql);
            }
            var checksum = new java.util.zip.CRC32();
            sql.lines().forEach(line -> checksum.update(line.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            readyDatabase.admin.sql("INSERT INTO public.flyway_schema_history VALUES('22',:script,:checksum,true)")
                .param("script", path.getFileName().toString()).param("checksum", (int) checksum.getValue()).update();
            readyDatabase.provision();
        } catch (Exception | AssertionError failure) {
            readyDatabase.close(); readyDatabase = null; throw failure;
        }
    }

    static void uninstall() throws SQLException {
        try { RecordingPostgresDriver.uninstall(); }
        finally { if (readyDatabase != null) { readyDatabase.close(); readyDatabase = null; } }
    }

	private static String key(int value) {
		byte[] bytes = new byte[32];
		Arrays.fill(bytes, (byte) value);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}

@TestPropertySource(properties = "test.query-bootstrap-case=up")
class SavedPlaceCardQueryProductionBootstrapUpTest
		extends SavedPlaceCardQueryProductionBootstrapSupport {

	@BeforeAll
	static void installReadyDatabase() throws Exception {
        installReadyDatabase(4);
    }

	@AfterAll
	static void removeDriver() throws SQLException {
		uninstall();
	}

	@Test
	void productionScanBindsPropertiesChecksV4InventoryAndRegistersOneGraph() {
		HealthIndicator readiness = this.applicationContext.getBean(
				"postgresqlAuthHealthIndicator", HealthIndicator.class);
		assertThat(readiness.health().getStatus()).isEqualTo(Status.UP);
		assertThat(this.applicationContext.getBeansOfType(AuthSchemaRequirement.class)
				.values()).anySatisfy(requirement -> {
					assertThat(requirement.requiredMigrationVersions()).contains("3", "4");
					assertThat(requirement.requiredIndexes()).extracting(
							AuthSchemaRequirement.IndexRequirement::index)
							.containsExactlyInAnyOrder(
									"pinpop.user_place_cards_owner_active_cursor_idx",
									"pinpop.user_place_card_sources_card_recent_idx");
				});
		assertThat(this.applicationContext
				.getBeanNamesForType(SavedPlaceCardQueryRepository.class)).hasSize(1);
		assertThat(this.applicationContext
				.getBeanNamesForType(SavedPlaceCardCursorPort.class)).hasSize(1);
		assertThat(this.applicationContext
				.getBeanNamesForType(GetSavedPlaceCardDetailUseCase.class)).hasSize(1);
		assertThat(this.applicationContext
				.getBeanNamesForType(ListSavedPlaceCardsUseCase.class)).hasSize(1);
	}
}

@TestPropertySource(properties = "test.query-bootstrap-case=down")
class SavedPlaceCardQueryProductionBootstrapDownTest
		extends SavedPlaceCardQueryProductionBootstrapSupport {

	@BeforeAll
	static void installDatabaseWithoutV4() throws SQLException {
		install(StubJdbc.Script.healthy().withSuccessfulExpectedVersion(3).withSuccessfulVersions("2", "3", "22"));
	}

	@AfterAll
	static void removeDriver() throws SQLException {
		uninstall();
	}

	@Test
	void productionScanBootsButKeepsGraphAbsentWhenV4IsMissing() {
        var readiness = this.applicationContext.getBean("postgresqlAuthHealthIndicator", HealthIndicator.class).health();
        assertThat(readiness.getStatus()).isEqualTo(Status.DOWN);
        assertThat(readiness.getDetails()).containsEntry("reason", "expected-migration-missing");
        assertNoQueryGraph();
	}
}

@TestPropertySource(properties = {
		"test.query-bootstrap-case=detail-v2-up",
		"pinpop.saved-place-card-detail-v2.enabled=true",
		"pinpop.place-enrichment.scheduling-enabled=true",
		"pinpop.saved-place-card-library-v2.enabled=false"
})
class SavedPlaceCardDetailV2ProductionBootstrapUpTest
		extends SavedPlaceCardQueryProductionBootstrapSupport {

	@MockitoBean
	PlaceEnrichmentRuntimeReadiness placeEnrichmentRuntimeReadiness;

	@BeforeAll
	static void installReadyV6Database() throws Exception {
        installReadyDatabase(6);
    }

	@AfterAll
	static void removeDriver() throws SQLException {
		uninstall();
	}

	@Test
	void detailAndSchedulingStartTogetherWhileLibraryV2RemainsOff() {
		assertThat(this.applicationContext.getBean(
				"postgresqlAuthHealthIndicator", HealthIndicator.class)
				.health().getStatus()).isEqualTo(Status.UP);
		assertThat(this.applicationContext.getBeansOfType(AuthSchemaRequirement.class)
				.values()).anySatisfy(requirement -> {
					assertThat(requirement.requiredMigrationVersions()).containsExactly("5", "6");
					assertThat(requirement.requiredRelations()).hasSize(10);
					assertThat(requirement.requiredTablePrivileges()).hasSize(20);
					assertThat(requirement.requiredColumnPrivileges()).hasSize(9);
				});
		assertThat(this.applicationContext
				.getBeanNamesForType(GetSavedPlaceCardDetailV2UseCase.class)).hasSize(1);
		assertThat(this.applicationContext
				.getBeanNamesForType(SchedulePlaceEnrichmentUseCase.class)).hasSize(1);
		assertThat(this.applicationContext
				.getBeanNamesForType(ListSavedPlaceLibraryCardsUseCase.class)).isEmpty();
	}
}

@TestPropertySource(properties = "test.query-bootstrap-case=unreadable")
class SavedPlaceCardQueryProductionBootstrapUnreadableTest
		extends SavedPlaceCardQueryProductionBootstrapSupport {

	@BeforeAll
	static void installSlowDatabase() throws SQLException {
		install(StubJdbc.Script.healthy()
				.withSuccessfulExpectedVersion(4).withSuccessfulVersions("2", "3", "4", "22")
				.withStatementDelayMillis(6_000));
	}

	@AfterAll
	static void removeDriver() throws SQLException {
		uninstall();
	}

	@Test
	void productionScanBootsButKeepsGraphAbsentWhenReadinessThrows() {
		assertNoQueryGraph();
	}
}
