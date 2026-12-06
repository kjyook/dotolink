package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.readiness.AuthRoutinePrivilegeReadiness;
import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Pins the two states this configuration has: a capability-on process with exactly one of each
 * database bean, and every other process with none of them and no connection attempt.
 */
class AuthDatabaseBootstrapConfigurationTest {

	private static final String URL = "pinpop.auth.db.jdbc-url=jdbc:postgresql://127.0.0.1:5432/pinpop";

	private static final String USERNAME = "pinpop.auth.db.username=pinpop_auth_runtime";

	private static final String PASSWORD = "pinpop.auth.db.password=configured-password";

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(AuthDatabaseBootstrapConfiguration.class);

	@BeforeAll
	static void installDriver() throws SQLException {
		RecordingPostgresDriver.install();
	}

	@AfterAll
	static void removeDriver() throws SQLException {
		RecordingPostgresDriver.uninstall();
	}

	@BeforeEach
	void resetDriverRecording() {
		RecordingPostgresDriver.resetAttempts();
		RecordingPostgresDriver.forgetConnectProperties();
	}

	@Test
	void anEnabledApiHoldsExactlyOneOfEachDatabaseBean() {
			enabledApi().run(context -> {
			assertThat(context.getBeanNamesForType(DataSource.class))
				.describedAs("the process holds more than one pool, which hides that a saturated"
						+ " database is saturated for every path at once")
				.hasSize(1);
			assertThat(context.getBeanNamesForType(JdbcClient.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(PlatformTransactionManager.class))
				.describedAs("a second transaction manager can split one logical write in two")
				.hasSize(1);
			assertThat(context.getBean(PlatformTransactionManager.class))
				.isInstanceOf(JdbcTransactionManager.class);
			assertThat(context.getBeanNamesForType(PostgresqlAuthHealthIndicator.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(PostgresqlRoutinePrivilegeReadiness.class))
				.hasSize(1);
			assertThat(context.getBeanNamesForType(AuthRoutinePrivilegeReadiness.class)).hasSize(1);
			assertThat(context.getBean(AuthRoutinePrivilegeReadiness.class))
				.isSameAs(context.getBean(PostgresqlRoutinePrivilegeReadiness.class));
		});
	}

	@Test
	void theReadinessContributorIsNamedForTheHealthComponentItReports() {
		enabledApi().run(context -> assertThat(context.containsBean("postgresqlAuthHealthIndicator"))
			.describedAs("the health endpoint reports this contributor under a different id than the"
					+ " approved postgresqlAuth")
			.isTrue());
	}

	@Test
	void theWorkerGetsTheSameRuntimeFromItsOwnFlag() {
		this.runner
			.withPropertyValues("spring.profiles.active=worker", "pinpop.auth.enabled=true",
					"pinpop.auth.operations-enabled=true", URL, USERNAME, PASSWORD)
			.run(context -> assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1));
	}

	@Test
	void thePoolCarriesTheApprovedBounds() {
		enabledApi().run(context -> {
			HikariDataSource pool = context.getBean(HikariDataSource.class);

			assertThat(pool.getMaximumPoolSize()).isEqualTo(5);
			assertThat(pool.getMinimumIdle()).isEqualTo(0);
			assertThat(pool.getConnectionTimeout())
				.describedAs("the checkout bound is what turns saturation into a typed failure"
						+ " instead of a hang")
				.isEqualTo(500L);
			assertThat(pool.getValidationTimeout()).isEqualTo(250L);
			assertThat(pool.getInitializationFailTimeout()).isEqualTo(5_000L);
		});
	}

	@Test
	void thePoolClosesWithTheContext() {
		AtomicReference<HikariDataSource> captured = new AtomicReference<>();
		enabledApi().run(context -> captured.set(context.getBean(HikariDataSource.class)));

		assertThat(captured.get().isClosed())
			.describedAs("the pool outlived its context and kept connections open")
			.isTrue();
	}

	@Test
	void everyCapabilityOffContextHoldsNoBeanAndOpensNoConnection() {
		record Context(String name, String[] properties) {
		}

		Context[] contexts = {
			new Context("default", new String[] {}),
			new Context("api with the subsystem off",
					new String[] { "spring.profiles.active=api", "pinpop.auth.serving-enabled=true" }),
			new Context("api with no duty flag",
					new String[] { "spring.profiles.active=api", "pinpop.auth.enabled=true" }),
			new Context("api carrying only the worker flag",
					new String[] { "spring.profiles.active=api", "pinpop.auth.enabled=true",
						"pinpop.auth.operations-enabled=true" }),
			new Context("worker with operations off",
					new String[] { "spring.profiles.active=worker", "pinpop.auth.enabled=true" }),
			new Context("worker carrying only the api flags",
					new String[] { "spring.profiles.active=worker", "pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=true",
						"pinpop.auth.kakao.unlink-ingress-enabled=true" }),
			new Context("both profiles at once",
					new String[] { "spring.profiles.active=api,worker", "pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=true", "pinpop.auth.operations-enabled=true" }),
		};

		for (Context off : contexts) {
			RecordingPostgresDriver.resetAttempts();
			String[] properties = new String[off.properties().length + 3];
			System.arraycopy(off.properties(), 0, properties, 0, off.properties().length);
			properties[properties.length - 3] = URL;
			properties[properties.length - 2] = USERNAME;
			properties[properties.length - 1] = PASSWORD;

			this.runner.withPropertyValues(properties).run(context -> {
				assertThat(context.getBeanNamesForType(DataSource.class))
					.describedAs("%s built a DataSource", off.name())
					.isEmpty();
				assertThat(context.getBeanNamesForType(JdbcClient.class))
					.describedAs("%s built a JdbcClient", off.name())
					.isEmpty();
				assertThat(context.getBeanNamesForType(PlatformTransactionManager.class))
					.describedAs("%s built a transaction manager", off.name())
					.isEmpty();
				assertThat(context.getBeanNamesForType(PostgresqlAuthHealthIndicator.class))
					.describedAs("%s registered a database health contributor", off.name())
					.isEmpty();
				assertThat(context.getBeanNamesForType(AuthRoutinePrivilegeReadiness.class))
					.describedAs("%s registered routine readiness without an auth database", off.name())
					.isEmpty();
			});

			assertThat(RecordingPostgresDriver.attempts())
				.describedAs("%s reached the driver, so a capability-off process would open a"
						+ " connection no enabled feature asked for", off.name())
				.isZero();
		}
	}

	@Test
	void aMalformedEndpointFailsTheContextBeforeTheDriverIsReached() {
		this.runner
			.withPropertyValues("spring.profiles.active=api", "pinpop.auth.enabled=true",
					"pinpop.auth.serving-enabled=true",
					"pinpop.auth.db.jdbc-url=jdbc:postgresql://db:5432/pinpop?sslmode=disable",
					USERNAME, PASSWORD)
			.run(context -> {
				assertThat(context).hasFailed();
				assertThat(RecordingPostgresDriver.attempts())
					.describedAs("the endpoint was validated after the pool had already been handed"
							+ " to the driver, so a rejected endpoint still opened a connection")
					.isZero();
			});
	}

	/**
	 * The approved verification plan names the rejection conditions as a list: a schema or transport
	 * query parameter, and a missing or wrong profile, host, port, database or user, each of which
	 * must fail startup without the driver being reached.
	 *
	 * <p>That list is transcribed here on purpose. Collapsing it into one representative case is
	 * how a condition goes unchecked: an earlier version of this suite covered a query parameter
	 * and nothing else, so a malformed host literal reached the driver for several rounds, and the
	 * first version of this list still omitted three conditions. A missing condition should show up
	 * as a missing row rather than as an absence of thought, so anything added to that sentence is
	 * added here.
	 *
	 * <p>Two conditions in the sentence deliberately have no row. An absent profile and any other
	 * non-loopback plaintext endpoint are not rejections at all: the policy answers them by
	 * requiring transport. {@code transportSecurityReachesTheDriverAsAProperty} shows the general
	 * rule, and {@code AuthJdbcEndpointPolicyTest} pins the sharp case, where the Compose endpoint
	 * appears without the profile that would have excused its plaintext.
	 *
	 * <p>A blank password has no row either, for a different reason: the sentence names the user
	 * and not the password. Its refusal is covered where the other blank values are.
	 */
	@Test
	void everyNamedRejectionFailsStartupWithoutReachingTheDriver() {
		record Rejection(String condition, String url, String username, String[] profile) {
		}

		String[] noProfile = { "spring.profiles.active=api" };
		String[] localCompose = { "spring.profiles.active=api,local-compose" };
		String good = "jdbc:postgresql://auth-db.internal:5432/pinpop";

		Rejection[] rejections = {
			new Rejection("host is missing",
					"jdbc:postgresql:///pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("host is a malformed IPv4 literal",
					"jdbc:postgresql://999.999.999.999:5432/pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("host is a malformed IPv6 literal",
					"jdbc:postgresql://[:::]:5432/pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("host label starts with a hyphen",
					"jdbc:postgresql://-db.internal:5432/pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("host has an empty label",
					"jdbc:postgresql://db..internal:5432/pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("port is missing",
					"jdbc:postgresql://auth-db.internal/pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("port is out of range",
					"jdbc:postgresql://auth-db.internal:65536/pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("port is not canonical",
					"jdbc:postgresql://auth-db.internal:05432/pinpop", "pinpop_auth_runtime", noProfile),
			new Rejection("database is missing",
					"jdbc:postgresql://auth-db.internal:5432/", "pinpop_auth_runtime", noProfile),
			new Rejection("database is not the approved one",
					"jdbc:postgresql://auth-db.internal:5432/other", "pinpop_auth_runtime", noProfile),
			new Rejection("schema is chosen through the URL",
					"jdbc:postgresql://auth-db.internal:5432/pinpop?currentSchema=pinpop",
					"pinpop_auth_runtime", noProfile),
			new Rejection("the search path is chosen through the URL",
					"jdbc:postgresql://auth-db.internal:5432/pinpop?search_path=pinpop,public",
					"pinpop_auth_runtime", noProfile),
			new Rejection("transport is requested through the URL",
					"jdbc:postgresql://auth-db.internal:5432/pinpop?sslmode=disable",
					"pinpop_auth_runtime", noProfile),
			new Rejection("user is blank", good, " ", noProfile),
			new Rejection("the local Compose profile is on with another endpoint",
					"jdbc:postgresql://elsewhere:5432/pinpop", "pinpop_auth_runtime", localCompose),
			new Rejection("the local Compose profile is on with another user",
					"jdbc:postgresql://postgres:5432/pinpop", "postgres", localCompose),
		};

		for (Rejection rejection : rejections) {
			RecordingPostgresDriver.resetAttempts();
			String[] properties = {
				rejection.profile()[0],
				"pinpop.auth.enabled=true",
				"pinpop.auth.serving-enabled=true",
				"pinpop.auth.db.jdbc-url=" + rejection.url(),
				"pinpop.auth.db.username=" + rejection.username(),
				PASSWORD,
			};

			this.runner.withPropertyValues(properties)
				.run(context -> assertThat(context)
					.describedAs("%s was accepted", rejection.condition())
					.hasFailed());

			assertThat(RecordingPostgresDriver.attempts())
				.describedAs("%s reached the driver instead of being refused before any connection"
						+ " was attempted", rejection.condition())
				.isZero();
		}
	}

	@Test
	void transportSecurityReachesTheDriverAsAProperty() {
		this.runner
			.withPropertyValues("spring.profiles.active=api", "pinpop.auth.enabled=true",
					"pinpop.auth.serving-enabled=true",
					"pinpop.auth.db.jdbc-url=jdbc:postgresql://auth-db.internal:5432/pinpop",
					USERNAME, PASSWORD)
			.run(context -> {
				assertThat(context).hasNotFailed();
				// Every "no attempt was made" assertion in this class rests on this counter moving
				// when a connection is genuinely opened. Without an accepting case to prove that,
				// deleting the increment would leave all of those zeros silently true.
				assertThat(RecordingPostgresDriver.attempts())
					.describedAs("an accepted endpoint recorded no attempt, so the counter that"
							+ " every refusal assertion reads is not actually moving")
					.isPositive();
				assertThat(RecordingPostgresDriver.lastConnectProperties())
					.describedAs("a remote endpoint was reached without verifying transport, which"
							+ " the URL cannot express because it has to stay queryless")
					.containsEntry("ssl", "true")
					.containsEntry("sslmode", "verify-full")
					.containsEntry("loginTimeout", "5");
			});
	}

	@Test
	void loopbackReachesTheDriverWithoutTransportProperties() {
		enabledApi().run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(RecordingPostgresDriver.lastConnectProperties())
				.describedAs("loopback was forced onto TLS it cannot terminate")
				.doesNotContainKey("ssl")
				.doesNotContainKey("sslmode")
				.describedAs("the boot-time connect bound is not TLS-specific and a plaintext"
						+ " endpoint can blackhole just as easily")
				.containsEntry("loginTimeout", "5");
		});
	}

	@Test
	void forbiddenPersistenceTechnologiesAreAbsent() {
		String[] forbidden = {
			"jakarta.persistence.EntityManagerFactory",
			"org.hibernate.SessionFactory",
			"org.springframework.data.repository.Repository",
			"org.flywaydb.core.Flyway",
			"org.h2.Driver",
			"io.r2dbc.spi.ConnectionFactory",
			"jakarta.transaction.TransactionManager",
		};

		for (String className : forbidden) {
			assertThat(canLoad(className))
				.describedAs("%s reached the classpath, which changes how this runtime persists or"
						+ " migrates without any approved decision", className)
				.isFalse();
		}
	}

	private ApplicationContextRunner enabledApi() {
		return this.runner.withPropertyValues("spring.profiles.active=api",
				"pinpop.auth.enabled=true", "pinpop.auth.serving-enabled=true", URL, USERNAME,
				PASSWORD);
	}

	private static boolean canLoad(String className) {
		try {
			Class.forName(className, false,
					AuthDatabaseBootstrapConfigurationTest.class.getClassLoader());
			return true;
		}
		catch (ClassNotFoundException exception) {
			return false;
		}
	}

}
