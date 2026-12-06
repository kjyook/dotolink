package com.pinpop.savedplacecard.bootstrap.visit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitController;
import com.pinpop.savedplacecard.application.port.in.visit.CancelSavedPlaceVisitPlanUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.GetSavedPlaceVisitStateUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.MarkSavedPlaceVisitedUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.UpsertSavedPlaceVisitPlanUseCase;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitMutationService;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitStateService;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitCatalogReadiness;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitSchemaRequirement;
import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.DirectFieldAccessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.config.annotation.web.configuration.WebSecurityCustomizer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Real V1..V7 plus Apple auth schema proof that visit composition reuses the sole Auth JDBC runtime. */
class SavedPlaceVisitProductionContextIntegrationTest {

	private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

	private static final List<String> MIGRATIONS = List.of(
			"V1__initialize_pinpop_schema.sql",
			"V2__create_auth_session_lifecycle.sql",
			"V3__create_saved_place_card_persistence.sql",
			"V4__add_saved_place_card_query_indexes.sql",
			"V5__add_source_context_snapshot_cache.sql",
			"V6__add_place_enrichment_pipeline.sql",
			"V7__add_user_place_visit_plan_and_records.sql",
			"V22__add_native_apple_auth.sql");

	private static PostgreSQLContainer postgres;

	private static DataSource migrator;

	private static ConfigurableApplicationContext context;

	@BeforeAll
	static void startProductionContext() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString())
				.withEnv("PINPOP_AUTH_DB_PASSWORD", RUNTIME_PASSWORD);
		postgres.start();
		String jdbcUrl = "jdbc:postgresql://127.0.0.1:"
				+ postgres.getMappedPort(5432) + "/pinpop";
		migrator = new DriverManagerDataSource(
				jdbcUrl, postgres.getUsername(), postgres.getPassword());
		try (var connection = migrator.getConnection()) {
			for (String migration : MIGRATIONS) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
			ScriptUtils.executeSqlScript(connection, new ByteArrayResource("""
					create table public.flyway_schema_history (
					  version varchar(50), success boolean not null
					);
					insert into public.flyway_schema_history (version, success)
					values ('1', true), ('2', true), ('3', true), ('4', true),
					       ('5', true), ('6', true), ('7', true), ('22', true);
					""".getBytes(StandardCharsets.UTF_8)));
		}
		postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
				"..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
				"/tmp/provision-auth-runtime.sql");
		provisionRuntime();
		context = startApi(properties(jdbcUrl));
	}

	@AfterAll
	static void stopProductionContext() {
		if (context != null) {
			context.close();
		}
		if (postgres != null && postgres.isRunning()) {
			postgres.stop();
		}
	}

	@Test
	void flagOnGraphReusesTheOnlyAuthDatabaseAndCompletesReadinessAtStartup() {
		assertThat(context.getBean("savedPlaceVisitWebSecurityCustomizer"))
				.isInstanceOf(WebSecurityCustomizer.class);
		DataSource dataSource = context.getBean("authDataSource", DataSource.class);
		JdbcClient jdbc = context.getBean("authJdbcClient", JdbcClient.class);
		JdbcTransactionManager manager = context.getBean(
				"transactionManager", JdbcTransactionManager.class);
		HealthIndicator readiness = context.getBean(
				"postgresqlAuthHealthIndicator", HealthIndicator.class);
		SavedPlaceVisitSchemaRequirement requirement = context.getBean(
				SavedPlaceVisitSchemaRequirement.class);

		assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(HikariDataSource.class)).hasSize(1);
		assertThat(dataSource).isInstanceOf(HikariDataSource.class);
		assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(JdbcTransactionManager.class)).hasSize(1);
		assertThat(context.getBeanNamesForType(PlatformTransactionManager.class)).hasSize(1);
		assertThat(manager.getDataSource()).isSameAs(dataSource);
		assertThat(readiness.health().getStatus()).isEqualTo(Status.UP);
		assertThat(context.containsBean("dbHealthContributor")).isFalse();

		@SuppressWarnings("unchecked")
		List<Object> requirements = (List<Object>) new DirectFieldAccessor(readiness)
				.getPropertyValue("requirements");
		assertThat(requirements).anySatisfy(candidate ->
				assertThat(candidate).isSameAs(requirement));
		assertThat(requirements.stream()
				.filter(SavedPlaceVisitSchemaRequirement.class::isInstance))
				.hasSize(1);
		assertThat(context.getBeanNamesForType(SavedPlaceVisitCatalogReadiness.class))
				.isEmpty();

		assertThat(context.containsBean("savedPlaceVisitStore")).isTrue();
		assertThat(context.containsBean("savedPlaceVisitTransactions")).isTrue();
		assertThat(context.containsBean("savedPlaceVisitIdGenerator")).isTrue();
		assertThat(context.containsBean("savedPlaceVisitMutationUseCases")).isTrue();
		assertThat(context.containsBean("savedPlaceVisitStateUseCase")).isTrue();

		SavedPlaceVisitStore store = context.getBean(
				"savedPlaceVisitStore", SavedPlaceVisitStore.class);
		assertThat(new DirectFieldAccessor(store).getPropertyValue("jdbc")).isSameAs(jdbc);
		SavedPlaceVisitTransactionPort transactionPort = context.getBean(
				"savedPlaceVisitTransactions", SavedPlaceVisitTransactionPort.class);
		DirectFieldAccessor transactionFields = new DirectFieldAccessor(transactionPort);
		TransactionTemplate mutations = (TransactionTemplate) transactionFields
				.getPropertyValue("mutations");
		TransactionTemplate reads = (TransactionTemplate) transactionFields
				.getPropertyValue("reads");
		assertThat(mutations.getTransactionManager()).isSameAs(manager);
		assertThat(reads.getTransactionManager()).isSameAs(manager);

		SavedPlaceVisitMutationService mutationService = context.getBean(
				"savedPlaceVisitMutationUseCases", SavedPlaceVisitMutationService.class);
		assertThat(context.getBean(UpsertSavedPlaceVisitPlanUseCase.class))
				.isSameAs(mutationService);
		assertThat(context.getBean(CancelSavedPlaceVisitPlanUseCase.class))
				.isSameAs(mutationService);
		assertThat(context.getBean(MarkSavedPlaceVisitedUseCase.class))
				.isSameAs(mutationService);
		SavedPlaceVisitStateService stateService = context.getBean(
				"savedPlaceVisitStateUseCase", SavedPlaceVisitStateService.class);
		assertThat(context.getBean(GetSavedPlaceVisitStateUseCase.class))
				.isSameAs(stateService);

		SavedPlaceVisitRuntimeState state = context.getBean(SavedPlaceVisitRuntimeState.class);
		assertThat(state.reason()).isEqualTo(
				com.pinpop.savedplacecard.api.visit.SavedPlaceVisitAvailability
						.ReadinessReason.READY);
		assertThat(new DirectFieldAccessor(state).getPropertyValue("database"))
				.isSameAs(readiness);
	}

	@Test
	void visitFlagTrueStillLeavesTheWorkerWithoutAnyVisitOrDatabaseGraph() {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("server.port", "0");
		values.put("pinpop.saved-place-visit.enabled", "true");
		values.put("PINPOP_RABBITMQ_PASSWORD", "__test_placeholder__");
		try (ConfigurableApplicationContext worker = new SpringApplicationBuilder(
				PinpopBackendApplication.class, RabbitStubConfiguration.class)
				.web(WebApplicationType.SERVLET)
				.profiles("worker", "test")
				.run(arguments(values))) {
			assertThat(worker.getBeanNamesForType(DataSource.class)).isEmpty();
			assertThat(worker.getBeanNamesForType(JdbcClient.class)).isEmpty();
			assertThat(worker.getBeanNamesForType(PlatformTransactionManager.class)).isEmpty();
			assertThat(worker.getBeanNamesForType(SavedPlaceVisitController.class)).isEmpty();
			assertThat(worker.getBeanNamesForType(SavedPlaceVisitStore.class)).isEmpty();
			assertThat(worker.getBeanNamesForType(SavedPlaceVisitTransactionPort.class))
					.isEmpty();
			assertThat(worker.getBeanNamesForType(SavedPlaceVisitSchemaRequirement.class))
					.isEmpty();
			assertThat(worker.containsBean("savedPlaceVisitSecurityFilterChain")).isFalse();
			assertThat(worker.containsBean("savedPlaceVisitWebSecurityCustomizer")).isFalse();
			assertThat(worker.containsBean("savedPlaceVisitGraphActivator")).isFalse();
			RequestMappingHandlerMapping mappings = worker.getBean(
					"requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
			assertThat(mappings.getHandlerMethods().keySet().stream()
					.flatMap(mapping -> mapping.getPatternValues().stream())
					.filter(path -> path.contains("/visit")))
					.isEmpty();
		}
	}

	@Test
	void flagOnStartupFailsClosedForMissingAuthMigrationOrRuntimeGrant()
			throws Exception {
		Map<String, String> authOff = properties(postgresJdbcUrl());
		authOff.put("pinpop.auth.enabled", "false");
		assertVisitStartupFailure(authOff);

		JdbcClient admin = JdbcClient.create(migrator);
		admin.sql("delete from public.flyway_schema_history where version = '7'").update();
		try {
			assertVisitStartupFailure(properties(postgresJdbcUrl()));
		}
		finally {
			admin.sql("""
					insert into public.flyway_schema_history (version, success)
					values ('7', true)
					""").update();
		}

		admin.sql("""
				revoke select on pinpop.user_place_visit_records
				from pinpop_auth_runtime
				""").update();
		try {
			assertVisitStartupFailure(properties(postgresJdbcUrl()));
		}
		finally {
			provisionRuntime();
		}
	}

	private static ConfigurableApplicationContext startApi(Map<String, String> values) {
		return new SpringApplicationBuilder(PinpopBackendApplication.class)
				.web(WebApplicationType.SERVLET)
				.profiles("api", "test")
				.run(arguments(values));
	}

	private static void assertVisitStartupFailure(Map<String, String> values) {
		RuntimeException failure;
		try (ConfigurableApplicationContext unexpected = startApi(values)) {
			throw new AssertionError("invalid visit runtime unexpectedly started");
		}
		catch (RuntimeException caught) {
			failure = caught;
		}
		Throwable root = failure;
		while (root.getCause() != null) {
			root = root.getCause();
		}
		assertThat(root).isInstanceOf(IllegalStateException.class)
				.hasMessage("saved-place visit readiness failed");
	}

	private static String[] arguments(Map<String, String> values) {
		return values.entrySet().stream()
				.map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
				.toArray(String[]::new);
	}

	private static String postgresJdbcUrl() {
		return "jdbc:postgresql://127.0.0.1:"
				+ postgres.getMappedPort(5432) + "/pinpop";
	}

	private static void provisionRuntime() throws Exception {
		var provisioned = postgres.execInContainer(
				"psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
				"-U", "pinpop_migrator", "-d", "pinpop",
				"-f", "/tmp/provision-auth-runtime.sql");
		assertThat(provisioned.getExitCode())
				.withFailMessage("runtime provisioner failed: %s", provisioned.getStderr())
				.isZero();
	}

	private static Map<String, String> properties(String jdbcUrl) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("server.port", "0");
		values.put("pinpop.auth.enabled", "true");
		values.put("pinpop.auth.serving-enabled", "true");
		values.put("pinpop.auth.db.jdbc-url", jdbcUrl);
		values.put("pinpop.auth.db.username", "pinpop_auth_runtime");
		values.put("pinpop.auth.db.password", RUNTIME_PASSWORD);
		values.put("pinpop.saved-place-visit.enabled", "true");
		values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080");
		values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1");
		values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
		values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
		values.put("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS", "credential=" + key(1));
		values.put("PINPOP_AUTH_CREDENTIAL_DIGEST_ACTIVE_KID", "credential");
		values.put("PINPOP_AUTH_BINDING_HMAC_KEYS", "binding=" + key(2));
		values.put("PINPOP_AUTH_BINDING_HMAC_ACTIVE_KID", "binding");
		values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", key(3));
		values.put("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS", "attempt=" + key(4));
		values.put("PINPOP_AUTH_LOGIN_ATTEMPT_ACTIVE_KID", "attempt");
		values.put("PINPOP_AUTH_PII_KEYS", "pii=" + key(5));
		values.put("PINPOP_AUTH_PII_ACTIVE_KID", "pii");
		values.put("PINPOP_AUTH_RETRY_ENVELOPE_KEYS", "retry=" + key(6));
		values.put("PINPOP_AUTH_RETRY_ENVELOPE_ACTIVE_KID", "retry");
		return values;
	}

	private static String key(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class RabbitStubConfiguration {

		@Bean
		@Primary
		ConnectionFactory runtimeIsolationConnectionFactory() {
			ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
			Connection connection = mock(Connection.class);
			when(connectionFactory.createConnection()).thenReturn(connection);
			return connectionFactory;
		}
	}

}
