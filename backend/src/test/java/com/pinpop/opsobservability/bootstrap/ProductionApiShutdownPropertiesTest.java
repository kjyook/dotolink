package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.server.Shutdown;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class ProductionApiShutdownPropertiesTest {
	@Test
	void apiTaskEnvironmentBindsGracefulPhase110WithoutChangingBusinessDeadlineOrWorkerDefaults() {
		var api = new MockEnvironment();
		api.getPropertySources().addFirst(new SystemEnvironmentPropertySource("task-systemEnvironment", Map.of(
				"SERVER_SHUTDOWN", "graceful", "SPRING_LIFECYCLE_TIMEOUTPERSHUTDOWNPHASE", "110s")));
		assertThat(Binder.get(api).bind("server", ServerProperties.class).get().getShutdown()).isEqualTo(Shutdown.GRACEFUL);
		assertThat(Binder.get(api).bind("spring.lifecycle", LifecycleProperties.class).get().getTimeoutPerShutdownPhase())
				.isEqualTo(Duration.ofSeconds(110));
		assertThat(new LifecycleProperties().getTimeoutPerShutdownPhase()).isEqualTo(Duration.ofSeconds(30));
	}
}
