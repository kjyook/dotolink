package com.pinpop.auth.bootstrap.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;

import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.service.session.SessionPolicy;
import com.pinpop.auth.bootstrap.session.AuthSessionBootstrapConfiguration;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkPublisher;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;
import com.pinpop.auth.worker.account.AuthOperationsWorker;
import com.pinpop.auth.worker.account.RabbitUnlinkListener;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.rabbitmq.client.Channel;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.SchedulingAwareRunnable;
import org.springframework.mock.env.MockEnvironment;

class AuthAccountCompositionTest {

	private final WebApplicationContextRunner context = new WebApplicationContextRunner()
			.withUserConfiguration(AuthApiUnlinkIngressBootstrapConfiguration.class,
					AuthRabbitConnectionConfiguration.class)
			.withBean(AuthPersistencePort.class, () -> mock(AuthPersistencePort.class));

	@Test
	void localComposeRabbitRequiresTheExactTrackedTupleEvenForLoopbackOrTls() {
		AuthRabbitSettings accepted = AuthRabbitSettings.from(localRabbit());
		assertThat(accepted.host()).isEqualTo("rabbitmq");
		assertThat(accepted.port()).isEqualTo(5_672);
		assertThat(accepted.virtualHost()).isEqualTo("/pinpop");
		assertThat(accepted.username()).isEqualTo("pinpop");
		assertThat(accepted.tls()).isFalse();

		for (String[] mismatch : List.of(
				new String[] { "PINPOP_RABBITMQ_HOST", "127.0.0.1" },
				new String[] { "PINPOP_RABBITMQ_PORT", "5671" },
				new String[] { "PINPOP_RABBITMQ_VHOST", "/other" },
				new String[] { "PINPOP_RABBITMQ_USERNAME", "other" })) {
			for (String tls : List.of("false", "true")) {
				MockEnvironment environment = localRabbit();
				environment.setProperty(mismatch[0], mismatch[1]);
				environment.setProperty("PINPOP_RABBITMQ_TLS_ENABLED", tls);
				assertThatThrownBy(() -> AuthRabbitSettings.from(environment))
						.as("%s=%s tls=%s", mismatch[0], mismatch[1], tls)
						.isInstanceOf(IllegalArgumentException.class)
						.hasMessage("local-compose Rabbit endpoint must match the exact tracked tuple");
			}
		}
		MockEnvironment localTls = localRabbit();
		localTls.setProperty("PINPOP_RABBITMQ_TLS_ENABLED", "true");
		assertThatThrownBy(() -> AuthRabbitSettings.from(localTls))
				.hasMessage("local-compose Rabbit endpoint must match the exact tracked tuple");

		MockEnvironment outside = localRabbit();
		outside.setActiveProfiles("worker");
		assertThatThrownBy(() -> AuthRabbitSettings.from(outside))
				.hasMessage("non-loopback Rabbit requires TLS");
		outside.setProperty("PINPOP_RABBITMQ_TLS_ENABLED", "true");
		assertThat(AuthRabbitSettings.from(outside).tls()).isTrue();
		outside.setProperty("PINPOP_RABBITMQ_TLS_ENABLED", "false");
		outside.setProperty("PINPOP_RABBITMQ_HOST", "127.0.0.1");
		assertThat(AuthRabbitSettings.from(outside).tls()).isFalse();
		outside.setProperty("PINPOP_RABBITMQ_HOST", "rabbit.example.test");
		outside.setProperty("PINPOP_RABBITMQ_TLS_ENABLED", "true");
		assertThat(AuthRabbitSettings.from(outside).tls()).isTrue();
	}

	@Test
	void ingressOffCreatesNoRabbitConnectionTopologyPublisherOrHandler() {
		this.context.withPropertyValues("pinpop.auth.enabled=true",
				"pinpop.auth.kakao.unlink-ingress-enabled=false")
				.run(result -> {
					assertThat(result).doesNotHaveBean(ConnectionFactory.class);
					assertThat(result).doesNotHaveBean(Declarables.class);
					assertThat(result).doesNotHaveBean(RabbitUnlinkPublisher.class);
					assertThat(result).doesNotHaveBean(
							com.pinpop.auth.application.service.account.UnlinkEventService.class);
				});
	}

	@Test
	void adminCredentialFollowsServingOrIngressWithoutBeanDiscoveryOrdering() {
		WebApplicationContextRunner credentials = new WebApplicationContextRunner()
				.withUserConfiguration(AuthApiKakaoCredentialBootstrapConfiguration.class)
				.withPropertyValues("PINPOP_KAKAO_LOGIN_ADMIN_KEY=admin-key");

		credentials.withPropertyValues("pinpop.auth.enabled=true",
				"pinpop.auth.serving-enabled=false",
				"pinpop.auth.kakao.unlink-ingress-enabled=true")
				.run(result -> assertThat(result).hasSingleBean(KakaoAdminCredential.class));
		credentials.withPropertyValues("pinpop.auth.enabled=true",
				"pinpop.auth.serving-enabled=false",
				"pinpop.auth.kakao.unlink-ingress-enabled=false")
				.run(result -> assertThat(result).doesNotHaveBean(KakaoAdminCredential.class));
	}

	@Test
	void apiAccountCapabilityFlagsRejectSpringBooleanAliases() {
		new WebApplicationContextRunner()
				.withUserConfiguration(AuthApiKakaoCredentialBootstrapConfiguration.class)
				.withPropertyValues("pinpop.auth.enabled=TRUE",
						"pinpop.auth.serving-enabled=true",
						"pinpop.auth.kakao.unlink-ingress-enabled=false",
						"PINPOP_KAKAO_LOGIN_ADMIN_KEY=admin-key")
				.run(result -> assertThat(result.getStartupFailure())
						.isInstanceOf(IllegalArgumentException.class)
						.hasMessage("pinpop.auth.enabled must be exact lowercase true or false"));
	}

	@Test
	void unlinkOnlyApiDoesNotResolveServingPolicyOrSessionServices() {
		new WebApplicationContextRunner()
				.withUserConfiguration(AuthSessionBootstrapConfiguration.class)
				.withBean(AuthPersistencePort.class, () -> mock(AuthPersistencePort.class))
				.withPropertyValues("pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=false",
						"pinpop.auth.kakao.unlink-ingress-enabled=true")
				.run(result -> {
					assertThat(result).hasNotFailed();
					assertThat(result).doesNotHaveBean(SessionPolicy.class);
				});
	}

	@Test
	void topologySignalRequiresTheExactTopologyAndRunningAttachedListener()
			throws Exception {
		Declarables topology = new AuthRabbitTopologyConfiguration().authUnlinkDeclarables();
		RabbitListenerEndpointRegistry registry = mock(RabbitListenerEndpointRegistry.class);
		SimpleMessageListenerContainer listener = mock(SimpleMessageListenerContainer.class);
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel channel = mock(Channel.class);
		when(registry.getListenerContainer(RabbitUnlinkListener.LISTENER_ID))
				.thenReturn(listener);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(channel);
		AuthUnlinkTopologyReadiness readiness =
				new AuthUnlinkTopologyReadiness(topology, registry, connections,
						healthyInvariants());

		assertThat(readiness.status()).isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);
		when(listener.isRunning()).thenReturn(true);
		when(listener.getActiveConsumerCount()).thenReturn(1);
		assertThat(readiness.status()).isEqualTo(AuthUnlinkTopologyReadiness.Status.READY);
		DirectExchange exchange = topology.getDeclarablesByType(DirectExchange.class).get(0);
		verify(channel).exchangeDeclare(exchange.getName(), "direct", exchange.isDurable(),
				exchange.isAutoDelete(), exchange.isInternal(), exchange.getArguments());
		for (Queue queue : topology.getDeclarablesByType(Queue.class)) {
			verify(channel).queueDeclare(queue.getName(), queue.isDurable(),
					queue.isExclusive(), queue.isAutoDelete(), queue.getArguments());
		}
		for (Binding binding : topology.getDeclarablesByType(Binding.class)) {
			verify(channel).queueBind(binding.getDestination(), binding.getExchange(),
					binding.getRoutingKey(), java.util.Map.of());
		}
		assertThat(topology.getDeclarables().stream().map(Object::toString).toList())
				.anySatisfy(value -> assertThat(value)
						.contains(RabbitUnlinkTopology.EXCHANGE));
	}

	@Test
	void retainedReceiptInvariantAndProbeFailureKeepReadinessDown() {
		AuthUnlinkPersistencePort retained = mock(AuthUnlinkPersistencePort.class);
		when(retained.hasRetainedReceiptInvariant()).thenReturn(true, false);
		AuthUnlinkInvariantReadiness sticky = new AuthUnlinkInvariantReadiness(retained);
		assertThat(sticky.status()).isEqualTo(AuthUnlinkInvariantReadiness.Status.DOWN);
		assertThat(sticky.status()).isEqualTo(AuthUnlinkInvariantReadiness.Status.DOWN);

		AuthUnlinkPersistencePort unavailable = mock(AuthUnlinkPersistencePort.class);
		when(unavailable.hasRetainedReceiptInvariant())
				.thenThrow(new IllegalStateException("database unavailable"));
		assertThat(new AuthUnlinkInvariantReadiness(unavailable).status())
				.isEqualTo(AuthUnlinkInvariantReadiness.Status.DOWN);
	}

	@Test
	void topologySignalRejectsHostileLocalPropertiesBeforeOpeningTheBroker() {
		Declarables exact = new AuthRabbitTopologyConfiguration().authUnlinkDeclarables();
		RabbitListenerEndpointRegistry registry = mock(RabbitListenerEndpointRegistry.class);
		SimpleMessageListenerContainer listener = mock(SimpleMessageListenerContainer.class);
		when(listener.isRunning()).thenReturn(true);
		when(listener.getActiveConsumerCount()).thenReturn(1);
		when(registry.getListenerContainer(RabbitUnlinkListener.LISTENER_ID))
				.thenReturn(listener);
		ConnectionFactory broker = mock(ConnectionFactory.class);

		List<Declarable> wrongExchange = exact.getDeclarables().stream()
				.map(value -> value instanceof DirectExchange
						? new DirectExchange(RabbitUnlinkTopology.EXCHANGE, false, false)
						: value)
				.toList();
		assertThat(new AuthUnlinkTopologyReadiness(new Declarables(wrongExchange),
				registry, broker, healthyInvariants()).status())
				.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);

		List<Declarable> wrongQueue = exact.getDeclarables().stream()
				.map(value -> value instanceof Queue queue
						&& RabbitUnlinkTopology.PRIMARY_QUEUE.equals(queue.getName())
						? new Queue(queue.getName(), true, false, false,
								java.util.Map.of("x-queue-type", "quorum"))
						: value)
				.toList();
		assertThat(new AuthUnlinkTopologyReadiness(new Declarables(wrongQueue),
				registry, broker, healthyInvariants()).status())
				.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);
		verify(broker, never()).createConnection();
	}

	@Test
	void topologySignalRejectsEveryMissingLocalOrBrokerQueue() throws Exception {
		Declarables exact = new AuthRabbitTopologyConfiguration().authUnlinkDeclarables();
		List<String> queueNames = exact.getDeclarablesByType(Queue.class).stream()
				.map(Queue::getName).toList();
		for (String missing : queueNames) {
			RabbitListenerEndpointRegistry registry = mock(RabbitListenerEndpointRegistry.class);
			SimpleMessageListenerContainer listener = mock(SimpleMessageListenerContainer.class);
			when(listener.isRunning()).thenReturn(true);
			when(listener.getActiveConsumerCount()).thenReturn(1);
			when(registry.getListenerContainer(RabbitUnlinkListener.LISTENER_ID))
					.thenReturn(listener);

			ConnectionFactory brokerMissingFactory = mock(ConnectionFactory.class);
			Connection brokerMissingConnection = mock(Connection.class);
			Channel brokerMissingChannel = mock(Channel.class);
			when(brokerMissingFactory.createConnection()).thenReturn(brokerMissingConnection);
			when(brokerMissingConnection.createChannel(false)).thenReturn(brokerMissingChannel);
			when(brokerMissingChannel.queueDeclarePassive(missing))
					.thenThrow(new IOException("missing queue"));
			assertThat(new AuthUnlinkTopologyReadiness(exact, registry,
					brokerMissingFactory, healthyInvariants()).status())
					.as("broker queue %s", missing)
					.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);

			List<Declarable> localWithoutQueue = exact.getDeclarables().stream()
					.filter(value -> !(value instanceof Queue queue)
							|| !missing.equals(queue.getName()))
					.toList();
			ConnectionFactory completeBroker = mock(ConnectionFactory.class);
			Connection completeConnection = mock(Connection.class);
			when(completeBroker.createConnection()).thenReturn(completeConnection);
			when(completeConnection.createChannel(false)).thenReturn(mock(Channel.class));
			assertThat(new AuthUnlinkTopologyReadiness(new Declarables(localWithoutQueue),
					registry, completeBroker, healthyInvariants()).status())
					.as("local queue %s", missing)
					.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);
		}
		for (Binding missing : exact.getDeclarablesByType(Binding.class)) {
			RabbitListenerEndpointRegistry registry = mock(RabbitListenerEndpointRegistry.class);
			SimpleMessageListenerContainer listener = mock(SimpleMessageListenerContainer.class);
			when(listener.isRunning()).thenReturn(true);
			when(listener.getActiveConsumerCount()).thenReturn(1);
			when(registry.getListenerContainer(RabbitUnlinkListener.LISTENER_ID))
					.thenReturn(listener);
			List<Declarable> localWithoutBinding = exact.getDeclarables().stream()
					.filter(value -> value != missing).toList();
			ConnectionFactory completeBroker = mock(ConnectionFactory.class);
			Connection completeConnection = mock(Connection.class);
			when(completeBroker.createConnection()).thenReturn(completeConnection);
			when(completeConnection.createChannel(false)).thenReturn(mock(Channel.class));
			assertThat(new AuthUnlinkTopologyReadiness(
					new Declarables(localWithoutBinding), registry, completeBroker,
					healthyInvariants()).status())
					.as("local binding %s", missing.getRoutingKey())
					.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);
		}

		Binding failed = exact.getDeclarablesByType(Binding.class).stream()
				.findFirst().orElseThrow();
		RabbitListenerEndpointRegistry registry = mock(RabbitListenerEndpointRegistry.class);
		SimpleMessageListenerContainer listener = mock(SimpleMessageListenerContainer.class);
		when(listener.isRunning()).thenReturn(true);
		when(listener.getActiveConsumerCount()).thenReturn(1);
		when(registry.getListenerContainer(RabbitUnlinkListener.LISTENER_ID))
				.thenReturn(listener);
		ConnectionFactory deniedFactory = mock(ConnectionFactory.class);
		Connection deniedConnection = mock(Connection.class);
		Channel deniedChannel = mock(Channel.class);
		when(deniedFactory.createConnection()).thenReturn(deniedConnection);
		when(deniedConnection.createChannel(false)).thenReturn(deniedChannel);
		when(deniedChannel.queueBind(failed.getDestination(), failed.getExchange(),
				failed.getRoutingKey(), java.util.Map.of()))
				.thenThrow(new IOException("binding denied"));
		assertThat(new AuthUnlinkTopologyReadiness(exact, registry, deniedFactory,
				healthyInvariants()).status())
				.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);

		Queue mismatched = exact.getDeclarablesByType(Queue.class).stream()
				.filter(queue -> RabbitUnlinkTopology.PRIMARY_QUEUE.equals(queue.getName()))
				.findFirst().orElseThrow();
		ConnectionFactory mismatchedFactory = mock(ConnectionFactory.class);
		Connection mismatchedConnection = mock(Connection.class);
		Channel mismatchedChannel = mock(Channel.class);
		when(mismatchedFactory.createConnection()).thenReturn(mismatchedConnection);
		when(mismatchedConnection.createChannel(false)).thenReturn(mismatchedChannel);
		when(mismatchedChannel.queueDeclare(mismatched.getName(), mismatched.isDurable(),
				mismatched.isExclusive(), mismatched.isAutoDelete(),
				mismatched.getArguments()))
				.thenThrow(new IOException("queue arguments differ"));
		assertThat(new AuthUnlinkTopologyReadiness(exact, registry,
				mismatchedFactory, healthyInvariants()).status())
				.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);
	}

	@Test
	void workerOperationsFlagRejectsSpringBooleanAliasesBeforeComposition() {
		new ApplicationContextRunner()
				.withUserConfiguration(AuthWorkerAccountBootstrapConfiguration.class)
				.withPropertyValues("pinpop.auth.operations-enabled=TRUE")
				.run(result -> assertThat(result.getStartupFailure())
						.isInstanceOf(IllegalArgumentException.class)
						.hasMessage("pinpop.auth.operations-enabled must be exact lowercase true or false"));
	}

	@Test
	void workerSubsystemFlagRejectsSpringBooleanAliasesBeforeComposition() {
		new ApplicationContextRunner()
				.withUserConfiguration(AuthWorkerAccountBootstrapConfiguration.class)
				.withPropertyValues("pinpop.auth.enabled=TRUE",
						"pinpop.auth.operations-enabled=true")
				.run(result -> {
					assertThat(result.getStartupFailure())
							.isInstanceOf(IllegalArgumentException.class)
							.hasMessage("pinpop.auth.enabled must be exact lowercase true or false");
				});
	}

	@Test
	void operationsFlagCannotEnableAWorkerWhenTheSubsystemIsOff() {
		new ApplicationContextRunner()
				.withUserConfiguration(AuthWorkerAccountBootstrapConfiguration.class)
				.withPropertyValues("pinpop.auth.enabled=false",
						"pinpop.auth.operations-enabled=true")
				.run(result -> {
					assertThat(result).hasNotFailed();
					assertThat(result).doesNotHaveBean(AuthOperationsWorker.class);
					assertThat(result).doesNotHaveBean("authOperationsTaskScheduler");
				});
	}

	@Test
	void enabledWorkerFailsStartupWhenRequiredDependenciesAreAbsent() {
		new ApplicationContextRunner()
				.withInitializer(context -> context.getEnvironment().setActiveProfiles("worker"))
				.withUserConfiguration(AuthWorkerAccountBootstrapConfiguration.class)
				.withPropertyValues("pinpop.auth.enabled=true",
						"pinpop.auth.operations-enabled=true",
						"PINPOP_RABBITMQ_HOST=127.0.0.1",
						"PINPOP_RABBITMQ_PORT=5672",
						"PINPOP_RABBITMQ_VHOST=/pinpop",
						"PINPOP_RABBITMQ_USERNAME=pinpop",
						"PINPOP_RABBITMQ_PASSWORD=__test_placeholder__",
						"PINPOP_RABBITMQ_TLS_ENABLED=false",
						"PINPOP_KAKAO_LOGIN_ADMIN_KEY=__test_placeholder__")
				.run(result -> assertThat(result).hasFailed());
	}

	@Test
	void eitherDisabledFlagKeepsTheAccountBootstrapAbsent() {
		for (String[] flags : List.of(new String[] { "false", "false" },
				new String[] { "false", "true" }, new String[] { "true", "false" })) {
			new ApplicationContextRunner()
					.withInitializer(context -> context.getEnvironment().setActiveProfiles("worker"))
					.withUserConfiguration(AuthWorkerAccountBootstrapConfiguration.class)
					.withPropertyValues("pinpop.auth.enabled=" + flags[0],
							"pinpop.auth.operations-enabled=" + flags[1])
					.run(result -> {
						assertThat(result).hasNotFailed();
						assertThat(result).doesNotHaveBean(AuthWorkerAccountBootstrapConfiguration.class);
						assertThat(result).doesNotHaveBean(AuthOperationsWorker.class);
						assertThat(result).doesNotHaveBean(ThreadPoolTaskScheduler.class);
					});
		}
	}

	@Test
	void authExecutionWrapperPreservesTaskMetadataAndLeavesForeignTasksUntouched() {
		var scheduler = new AuthWorkerAccountBootstrapConfiguration.AuthOperationsTaskScheduler();
		SchedulingAwareRunnable task = mock(SchedulingAwareRunnable.class);
		when(task.toString()).thenReturn(AuthOperationsWorker.class.getName() + ".maintain");
		when(task.getQualifier()).thenReturn(AuthOperationsWorker.SCHEDULER);
		when(task.isLongLived()).thenReturn(true);
		SchedulingAwareRunnable tracked = (SchedulingAwareRunnable) scheduler.trackExecution(task);
		assertThat(tracked.toString()).isEqualTo(task.toString());
		assertThat(tracked.getQualifier()).isEqualTo(AuthOperationsWorker.SCHEDULER);
		assertThat(tracked.isLongLived()).isTrue();
		Runnable foreign = () -> { };
		assertThat(scheduler.trackExecution(foreign)).isSameAs(foreign);
		assertThat(scheduler.isExecuting(foreign.toString())).isFalse();
	}

	@Test
	void workerOperationsUseIndependentSchedulerLanes() {
		ThreadPoolTaskScheduler scheduler = new AuthWorkerAccountBootstrapConfiguration()
				.authOperationsTaskScheduler();
		try {
			scheduler.initialize();
			assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize())
					.isEqualTo(4);
			assertThat(scheduler.getThreadNamePrefix())
					.isEqualTo("pinpop-auth-operations-");
			assertThat(AuthOperationsWorker.SCHEDULER)
					.isEqualTo("authOperationsTaskScheduler");
			assertThat(scheduler).isInstanceOf(
					AuthWorkerAccountBootstrapConfiguration.AuthOperationsTaskScheduler.class);
			assertThat(scheduler.getScheduledThreadPoolExecutor().getRemoveOnCancelPolicy()).isTrue();
			assertThat(scheduler.getScheduledThreadPoolExecutor()
					.getContinueExistingPeriodicTasksAfterShutdownPolicy()).isFalse();
		}
		finally {
			scheduler.shutdown();
		}
	}

	private static MockEnvironment localRabbit() {
		MockEnvironment environment = new MockEnvironment()
				.withProperty("PINPOP_RABBITMQ_HOST", "rabbitmq")
				.withProperty("PINPOP_RABBITMQ_PORT", "5672")
				.withProperty("PINPOP_RABBITMQ_VHOST", "/pinpop")
				.withProperty("PINPOP_RABBITMQ_USERNAME", "pinpop")
				.withProperty("PINPOP_RABBITMQ_PASSWORD", "local-password")
				.withProperty("PINPOP_RABBITMQ_TLS_ENABLED", "false");
		environment.setActiveProfiles("worker", "local-compose");
		return environment;
	}

	private static AuthUnlinkInvariantReadiness healthyInvariants() {
		return new AuthUnlinkInvariantReadiness(mock(AuthUnlinkPersistencePort.class));
	}
}
