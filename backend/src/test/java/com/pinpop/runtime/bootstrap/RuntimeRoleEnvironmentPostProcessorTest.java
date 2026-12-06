package com.pinpop.runtime.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;

class RuntimeRoleEnvironmentPostProcessorTest {

	private static final SideEffectCounters SIDE_EFFECTS = new SideEffectCounters();

	@BeforeEach
	void resetSideEffects() {
		SIDE_EFFECTS.reset();
	}

	@Test
	void runsImmediatelyAfterConfigDataProcessing() {
		RuntimeRoleEnvironmentPostProcessor processor = new RuntimeRoleEnvironmentPostProcessor();

		assertThat(processor.getOrder()).isEqualTo(ConfigDataEnvironmentPostProcessor.ORDER + 1);
	}

	@Test
	void invalidProfilesFailBeforeContextOrSideEffectSentinels() {
		assertEarlyFailure("--spring.profiles.active=api,worker,credential-do-not-log");
	}

	@Test
	void invalidDefaultProfilesFailBeforeContextOrSideEffectSentinels() {
		assertEarlyFailure("--spring.profiles.default=api,worker,credential-do-not-log");
	}

	private void assertEarlyFailure(String profileArgument) {
		SpringApplication application = new SpringApplication(SentinelApplication.class);
		application.setWebApplicationType(WebApplicationType.NONE);
		application.setBannerMode(Banner.Mode.OFF);
		application.setLogStartupInfo(false);
		application.setRegisterShutdownHook(false);
		application.setApplicationContextFactory(webApplicationType -> {
			SIDE_EFFECTS.contextCreations.incrementAndGet();
			return new AnnotationConfigApplicationContext();
		});

		Throwable failure = catchThrowable(() -> application.run(profileArgument));

		assertThat(failure).isNotNull();
		assertThat(rootCause(failure))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage(RuntimeRoleValidator.INVALID_SELECTION_MESSAGE)
				.hasMessageNotContaining("credential-do-not-log");
		assertThat(SIDE_EFFECTS.contextCreations).hasValue(0);
		assertThat(SIDE_EFFECTS.applicationBeans).hasValue(0);
		assertThat(SIDE_EFFECTS.providerCalls).hasValue(0);
		assertThat(SIDE_EFFECTS.databaseConnections).hasValue(0);
		assertThat(SIDE_EFFECTS.brokerConnections).hasValue(0);
	}

	private static Throwable rootCause(Throwable failure) {
		Throwable current = failure;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current;
	}

	@SpringBootConfiguration(proxyBeanMethods = false)
	static class SentinelApplication {

		@Bean
		Object applicationBeanSentinel() {
			SIDE_EFFECTS.applicationBeans.incrementAndGet();
			return new Object();
		}

		@Bean
		ProviderSentinel providerSentinel() {
			SIDE_EFFECTS.providerCalls.incrementAndGet();
			return new ProviderSentinel();
		}

		@Bean
		DatabaseSentinel databaseSentinel() {
			SIDE_EFFECTS.databaseConnections.incrementAndGet();
			return new DatabaseSentinel();
		}

		@Bean
		BrokerSentinel brokerSentinel() {
			SIDE_EFFECTS.brokerConnections.incrementAndGet();
			return new BrokerSentinel();
		}
	}

	private static final class SideEffectCounters {

		private final AtomicInteger contextCreations = new AtomicInteger();
		private final AtomicInteger applicationBeans = new AtomicInteger();
		private final AtomicInteger providerCalls = new AtomicInteger();
		private final AtomicInteger databaseConnections = new AtomicInteger();
		private final AtomicInteger brokerConnections = new AtomicInteger();

		private void reset() {
			this.contextCreations.set(0);
			this.applicationBeans.set(0);
			this.providerCalls.set(0);
			this.databaseConnections.set(0);
			this.brokerConnections.set(0);
		}
	}

	private static final class ProviderSentinel {
	}

	private static final class DatabaseSentinel {
	}

	private static final class BrokerSentinel {
	}
}
