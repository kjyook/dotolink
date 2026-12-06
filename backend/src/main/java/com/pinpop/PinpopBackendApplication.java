package com.pinpop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

/**
 * The JDBC starter and the PostgreSQL driver are on the classpath for the auth runtime, and Spring
 * would otherwise build a DataSource purely because it detects them. Every API and Worker boot in
 * this snapshot runs with auth capabilities off, so an auto-configured pool would open connections
 * no feature asked for and turn a missing database into a startup failure.
 *
 * <p>The exclusion is permanent. The auth DataSource is declared explicitly and conditionally by
 * the runtime foundation work rather than inferred from the classpath, so this is never relaxed.
 */
@SpringBootConfiguration
@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
@ComponentScan(excludeFilters = {
		@ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class),
		@ComponentScan.Filter(
				type = FilterType.CUSTOM,
				classes = AutoConfigurationExcludeFilter.class),
		@ComponentScan.Filter(
				type = FilterType.REGEX,
				pattern = "com\\.pinpop\\.[^.]+\\.(?:api|worker)(?:\\..*)?")
})
public class PinpopBackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(PinpopBackendApplication.class, args);
	}

}
