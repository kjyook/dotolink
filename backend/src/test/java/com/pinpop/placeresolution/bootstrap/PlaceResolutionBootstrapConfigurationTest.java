package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.net.URI;
import java.net.http.HttpRequest;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.service.PlaceResolutionRuntimePolicy;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofKeyring;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofService;
import com.pinpop.placeresolution.bootstrap.database.SourceContextCacheSchemaRequirement;
import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBodyDeadline;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = {
			"PINPOP_SOURCE_CONTEXT_CACHE_AUTHORIZATION_REGISTRY_VERSION=not-a-build",
			"PINPOP_SOURCE_CONTEXT_CACHE_AUTHORIZATION_HMAC_SECRET=malformed",
			"PINPOP_SOURCE_CONTEXT_CACHE_AUTHORIZATION_ENTRIES=malformed"
		})
class PlaceResolutionBootstrapConfigurationTest {

	@Autowired
	private ConfigurableApplicationContext applicationContext;

	@Autowired
	private PlaceResolutionProperties properties;

	@Autowired
	private PlaceResolutionRuntimePolicy runtimePolicy;

	@Autowired
	private KakaoHttpTransport transport;

	@Autowired
	private List<PlaceLookup> placeLookups;

	@Autowired
	private List<CollectionContextExtraction> contextExtractions;

	@Autowired
	private List<ResolvePlaceCandidatesUseCase> useCases;

	@Autowired
	private List<VerifyPlaceSaveProofUseCase> proofVerifiers;

	@Autowired
	private PlaceSaveProofService proofService;

	@Autowired
	private List<OpenCaptionAcquisitionUseCase> captionAcquisitionUseCases;

	@Autowired
	private List<ProviderConcurrencyCoordinator> concurrencyCoordinators;

	@Test
	void bootsDefaultOffWithOneBindingPerPortAndNoCredentialDisclosure() throws Exception {
		assertThat(this.properties.isEnabled()).isFalse();
		assertThat(this.properties.getKakao().isEnabled()).isFalse();
		assertThat(this.properties.isKakaoConfigured()).isFalse();
		assertThat(this.properties.toString())
				.doesNotContain("rest-api-key", "active-kid", "authorization")
				.contains("keys=<redacted>", "activeKid=<redacted>");
		assertThat(java.util.Arrays.stream(
				PlaceResolutionProperties.SourceContextCache.class.getDeclaredFields())
				.map(java.lang.reflect.Field::getName))
				.containsExactly("enabled", "flightsEnabled", "flightWaitMillis");
        assertThat(this.properties.getSourceContextCache().isFlightsEnabled()).isFalse();
        assertThat(this.properties.getSourceContextCache().getFlightWaitMillis()).isEqualTo(20_000);
		assertThat(this.proofService.capability())
				.isEqualTo(PlaceSaveProofKeyring.Capability.DISABLED);
		assertThat(this.proofVerifiers).hasSize(2).contains(this.proofService);
        assertThat(this.proofVerifiers.stream().filter(p -> p instanceof com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV4Service)).hasSize(1);
		assertThat(this.runtimePolicy)
			.isEqualTo(new PlaceResolutionRuntimePolicy(false, false, false));
		assertThat(this.placeLookups).singleElement()
			.isInstanceOf(ConfiguredKakaoPlaceLookup.class)
			.satisfies(binding -> assertThat(
					((ConfiguredKakaoPlaceLookup) binding).configured()).isFalse());
		assertThat(this.contextExtractions).singleElement()
			.isInstanceOf(ModelInferenceCollectionContextBridge.class);
		assertThat(this.useCases).hasSize(1);
		assertThat(this.captionAcquisitionUseCases).hasSize(1);
		assertThat(this.concurrencyCoordinators).hasSize(1);
		assertThat(factoryBeanName("openCaptionAcquisitionUseCase"))
			.isEqualTo("extractionBootstrapConfiguration");
		assertThat(factoryBeanName("providerConcurrencyCoordinator"))
			.isEqualTo("providerConcurrencyBootstrapConfiguration");
		assertThat(factoryBeanName("placeLookup"))
			.isEqualTo("placeResolutionBootstrapConfiguration");
		assertThat(factoryBeanName("collectionContextExtraction"))
			.isEqualTo("placeResolutionBootstrapConfiguration");
		assertThat(factoryBeanName("resolvePlaceCandidatesUseCase"))
			.isEqualTo("placeResolutionBootstrapConfiguration");
		assertThat(factoryBeanName("placeSaveProofService"))
			.isEqualTo("placeResolutionBootstrapConfiguration");
		assertThat(PlaceResolutionBootstrapConfiguration.class
			.getDeclaredMethod("placeResolutionProperties")
			.isAnnotationPresent(ConfigurationProperties.class)).isTrue();
		assertThat(PlaceResolutionProperties.class
			.isAnnotationPresent(ConfigurationProperties.class)).isFalse();
	}

	@Test
	void testTransportRejectsTheProductionKakaoOriginBeforeNetwork() {
		HttpRequest request = HttpRequest.newBuilder(
				URI.create("https://dapi.kakao.com/v2/local/search/keyword.json?query=x"))
			.timeout(Duration.ofSeconds(1))
			.GET()
			.build();

		assertThatThrownBy(() -> this.transport.send(request, 1024))
			.isInstanceOf(AssertionError.class)
			.hasMessage("test transport blocked a non-loopback Kakao request");
	}

	@Test
	void beanDependenciesOrderDispatcherDrainBeforeClientAndTimerShutdown() throws Exception {
		var beans = this.applicationContext.getBeanFactory();

		assertThat(beans.getDependenciesForBean("kakaoLookupDispatcher"))
				.contains("placeLookup", "providerConcurrencyCoordinator");
		assertThat(beans.getDependenciesForBean("placeLookup"))
				.contains("testKakaoHttpTransport");
		assertThat(PlaceResolutionBootstrapConfiguration.class
				.getDeclaredMethod("kakaoHttpTransport", KakaoBodyDeadline.class)
				.getParameterTypes()).containsExactly(KakaoBodyDeadline.class);
	}

	@Test
	void noArgumentTransportFactoryKeepsLiveCalibrationReflectionCompatible()
			throws Exception {
		var method = PlaceResolutionBootstrapConfiguration.class
				.getDeclaredMethod("kakaoHttpTransport");
		assertThat(method.trySetAccessible()).isTrue();

		try (KakaoHttpTransport production = (KakaoHttpTransport) method.invoke(
				new PlaceResolutionBootstrapConfiguration())) {
			assertThat(production).isInstanceOf(JdkKakaoHttpTransport.class);
		}
	}

	@Test
	void cacheReadinessUsesItsOwnV5AndNineRelationProbe() throws Exception {
		DataSource dataSource = mock(DataSource.class);
		Connection connection = mock(Connection.class);
		PreparedStatement migrationStatement = mock(PreparedStatement.class);
		PreparedStatement relationStatement = mock(PreparedStatement.class);
		PreparedStatement indexStatement = mock(PreparedStatement.class);
		PreparedStatement privilegeStatement = mock(PreparedStatement.class);
		ResultSet migrationResult = mock(ResultSet.class);
		ResultSet relationResult = mock(ResultSet.class);
		ResultSet indexResult = mock(ResultSet.class);
		ResultSet privilegeResult = mock(ResultSet.class);
		List<Object[]> arrayValues = new ArrayList<>();
		Array successfulVersions = mock(Array.class);
		List<String> statements = new ArrayList<>();
		List<PreparedStatement> prepared = List.of(
				migrationStatement, relationStatement, indexStatement, privilegeStatement);
		when(dataSource.getConnection()).thenReturn(connection);
		when(connection.createArrayOf(
				org.mockito.ArgumentMatchers.eq("text"),
				org.mockito.ArgumentMatchers.any(Object[].class)))
				.thenAnswer(invocation -> {
					arrayValues.add(invocation.getArgument(1));
					return mock(Array.class);
				});
		when(connection.prepareStatement(org.mockito.ArgumentMatchers.anyString()))
				.thenAnswer(invocation -> {
					statements.add(invocation.getArgument(0));
					return prepared.get((statements.size() - 1) % prepared.size());
				});
		when(migrationStatement.executeQuery()).thenReturn(migrationResult);
		when(relationStatement.executeQuery()).thenReturn(relationResult);
		when(indexStatement.executeQuery()).thenReturn(indexResult);
		when(privilegeStatement.executeQuery()).thenReturn(privilegeResult);
		when(migrationResult.next()).thenReturn(true);
		when(migrationResult.getLong("retained_failures")).thenReturn(0L);
		when(migrationResult.getLong("successful")).thenReturn(2L);
		when(migrationResult.getArray("successful_versions")).thenReturn(successfulVersions);
		when(successfulVersions.getArray()).thenReturn(new Object[] { "3", "5" });
		when(relationResult.next()).thenReturn(true);
		when(relationResult.getLong(1)).thenReturn(0L);
		when(indexResult.next()).thenReturn(true);
		when(indexResult.getLong(1)).thenReturn(0L);
		when(privilegeResult.next()).thenReturn(true);
		when(privilegeResult.getLong(1)).thenReturn(0L);

		assertThat(PlaceResolutionBootstrapConfiguration
				.sourceContextCacheSchemaReady(dataSource)).isTrue();
		assertThat(arrayValues).hasSize(6);
		assertThat(arrayValues.get(0)).containsExactly("3", "5");
		assertThat(arrayValues.get(1)).hasSize(9)
				.contains("pinpop.provider_places", "pinpop.source_context_snapshots");
		assertThat(arrayValues.get(2)).containsExactly(
				"pinpop.user_place_card_sources_source_context_index"
						+ "|pinpop.user_place_card_sources");
		assertThat(arrayValues.get(3)).hasSize(9);
		assertThat(arrayValues.get(4)).hasSize(18);
		assertThat(arrayValues.get(5)).hasSize(5);
		assertThat(statements).hasSize(4);
		assertThat(statements.get(2)).contains("indisvalid", "indisready");
		assertThat(statements.get(3)).contains(
				"MAINTAIN", "aclexplode", "pg_auth_members", "is_grantable");
		assertThat(this.applicationContext
				.getBeansOfType(SourceContextCacheSchemaRequirement.class)).isEmpty();

		arrayValues.clear();
		statements.clear();
		when(successfulVersions.getArray()).thenReturn(new Object[] { "3", "5", "9" });
		assertThat(PlaceResolutionBootstrapConfiguration
				.sourceContextCacheSchemaReady(dataSource)).isTrue();
		assertThat(arrayValues.get(5)).hasSize(8).contains(
				"pinpop.user_place_cards|storage_state|UPDATE",
				"pinpop.user_place_cards|is_favorite|UPDATE",
				"pinpop.user_place_cards|removed_at|UPDATE");

		arrayValues.clear();
		statements.clear();
		when(successfulVersions.getArray()).thenReturn(
				new Object[] { "3", "5", "9", "15" });
		assertThat(PlaceResolutionBootstrapConfiguration
				.sourceContextCacheSchemaReady(dataSource)).isTrue();
		assertThat(arrayValues.get(5)).hasSize(9).contains(
				"pinpop.user_place_cards|selected_source_information_source_id|UPDATE");

		when(migrationResult.getLong("retained_failures")).thenReturn(1L);
		assertThat(PlaceResolutionBootstrapConfiguration
				.sourceContextCacheSchemaReady(dataSource)).isFalse();

		when(dataSource.getConnection()).thenThrow(new java.sql.SQLException("unavailable"));
		assertThat(PlaceResolutionBootstrapConfiguration
				.sourceContextCacheSchemaReady(dataSource)).isFalse();
	}

	@Test
	void cacheReadinessAcceptsOnlyExistingNonSuperuserCreatorRelationship() throws Exception {
		String runtimePassword = UUID.randomUUID().toString();
		try (var postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop").withUsername("postgres")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", runtimePassword)) {
			postgres.start();
			var bootstrap = JdbcClient.create(new DriverManagerDataSource(
					postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
			String password = UUID.randomUUID().toString();
			bootstrap.sql("create role pinpop_migrator login nosuperuser createdb createrole noinherit password '"
					+ password + "'").update();
			bootstrap.sql("alter database pinpop owner to pinpop_migrator").update();
			var migrator = new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_migrator", password);
			List<String> migrations = List.of("V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql", "V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql", "V5__add_source_context_snapshot_cache.sql",
					"V6__add_place_enrichment_pipeline.sql", "V7__add_user_place_visit_plan_and_records.sql",
					"V8__add_saved_place_library_search_terms.sql", "V9__add_saved_place_library_user_state.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql");
			try (var connection = migrator.getConnection(); var statement = connection.createStatement()) {
				for (String migration : migrations) {
					connection.setAutoCommit(false);
					statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", migration)));
					connection.commit();
				}
				statement.execute("create table public.flyway_schema_history(version varchar(50), success boolean not null)");
				statement.execute("insert into public.flyway_schema_history select n::text, true from generate_series(1,10) n");
				connection.commit();
			}
			postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
					"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")), "/tmp/provision.sql");
			for (int attempt = 0; attempt < 2; attempt++) {
				var provision = postgres.execInContainer("psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
						"-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
				assertThat(provision.getExitCode()).withFailMessage("%s", provision.getStderr()).isZero();
			}
			var runtime = new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_auth_runtime", runtimePassword);
			assertThat(PlaceResolutionBootstrapConfiguration.sourceContextCacheSchemaReady(runtime)).isTrue();
			for (String option : List.of("admin false", "inherit true", "set true")) {
				try {
					bootstrap.sql("grant pinpop_auth_runtime to pinpop_migrator with " + option).update();
					assertThat(PlaceResolutionBootstrapConfiguration.sourceContextCacheSchemaReady(runtime)).as(option).isFalse();
				}
				finally {
					bootstrap.sql("grant pinpop_auth_runtime to pinpop_migrator with admin true, inherit false, set false").update();
				}
			}
			bootstrap.sql("create role unrelated").update();
			for (String relation : List.of("unrelated to pinpop_auth_runtime", "pinpop_auth_runtime to unrelated")) {
				try {
					bootstrap.sql("grant " + relation + " with admin true, inherit false, set false").update();
					assertThat(PlaceResolutionBootstrapConfiguration.sourceContextCacheSchemaReady(runtime)).as(relation).isFalse();
				}
				finally {
					bootstrap.sql("revoke " + relation.replace(" to ", " from ")).update();
				}
			}
			bootstrap.sql("revoke pinpop_auth_runtime from pinpop_migrator").update();
			assertThat(PlaceResolutionBootstrapConfiguration.sourceContextCacheSchemaReady(runtime)).isTrue();
		}
	}

	private String factoryBeanName(String beanName) {
		return this.applicationContext.getBeanFactory().getBeanDefinition(beanName)
			.getFactoryBeanName();
	}
}
