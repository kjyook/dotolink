package com.pinpop.auth.dependencies;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import com.pinpop.PinpopBackendApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/**
 * The auth runtime needs JDBC, a connection pool and the PostgreSQL driver on the classpath long
 * before any auth feature is switched on. Spring builds a DataSource from exactly that evidence, so
 * merely declaring the dependencies would make every API and Worker boot open a pool for a database
 * no enabled feature uses, and turn an absent database into a startup failure.
 *
 * <p>These assertions pin the dependency-only state: the libraries are present, and nothing in the
 * running context has been inferred from them. The DataSource that the auth runtime eventually uses
 * is declared explicitly and conditionally by later work, never auto-configured, so the exclusion
 * here is permanent rather than a temporary shim.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AuthRuntimeDependencyFootprintTest {

	@Autowired
	private ApplicationContext applicationContext;

	@Test
	void theApprovedJdbcAndDriverLibrariesAreOnTheClasspath() {
		assertThat(canLoad("com.zaxxer.hikari.HikariDataSource"))
			.describedAs("the JDBC starter no longer contributes HikariCP, so the auth runtime has no pool")
			.isTrue();
		assertThat(canLoad("org.postgresql.Driver"))
			.describedAs("the PostgreSQL driver is missing, so the auth runtime cannot reach its database")
			.isTrue();
	}

	@Test
	void theRootApplicationExcludesDataSourceAutoConfigurationPermanently() {
		EnableAutoConfiguration declaration =
				PinpopBackendApplication.class.getAnnotation(EnableAutoConfiguration.class);

		assertThat(declaration).isNotNull();
		assertThat(declaration.exclude())
			.describedAs("dropping the exclusion lets the classpath alone create a DataSource for every boot")
			.contains(DataSourceAutoConfiguration.class);
	}

	@Test
	void havingTheLibrariesOnTheClasspathCreatesNoDataSource() {
		assertThat(this.applicationContext.getBeanNamesForType(DataSource.class))
			.describedAs("a DataSource was created without any enabled feature asking for one")
			.isEmpty();
	}

	@Test
	void noDatabaseHealthProbeIsRegisteredWhileTheAuthRuntimeIsOff() {
		assertThat(this.applicationContext.containsBean("dbHealthContributor"))
			.describedAs("a database health probe would make health checks open connections on every poll")
			.isFalse();
	}

	@Test
	void springSecurityArrivesWithItsExplicitChainWork() {
		assertThat(canLoad("org.springframework.security.web.SecurityFilterChain"))
			.describedAs("PP-130 no longer has the Spring Security classes needed by its explicit chain")
			.isTrue();
	}

	private static boolean canLoad(String className) {
		try {
			Class.forName(className, false, AuthRuntimeDependencyFootprintTest.class.getClassLoader());
			return true;
		}
		catch (ClassNotFoundException exception) {
			return false;
		}
	}
}
