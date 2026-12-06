package com.pinpop.worker.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("api")
class ApiProfileConfigurationTest {

	@Autowired
	private Environment environment;

	@Autowired
	private HealthContributorRegistry healthContributorRegistry;

	@Test
	void apiProfileUsesPort8080WithoutRabbitHealth() {
		assertThat(this.environment.getProperty("server.port", Integer.class)).isEqualTo(8080);
		assertThat(this.environment.getProperty("management.health.rabbit.enabled", Boolean.class)).isFalse();
		assertThat(this.healthContributorRegistry.getContributor("rabbit")).isNull();
	}

}
