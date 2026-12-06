package com.pinpop.worker.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.health.contributor.Status;

class WorkerRabbitHealthConfigurationTest {

	@Test
	void healthUsesOnlyControlsWhileConsumerAndPublisherAreSaturated() throws Exception {
		ConnectionFactory consumer = mock(ConnectionFactory.class);
		ConnectionFactory publisher = mock(ConnectionFactory.class);
		ConnectionFactory auth = mock(ConnectionFactory.class);
		ConnectionFactory enrichment = mock(ConnectionFactory.class);
		Connection authConnection = mock(Connection.class);
		Connection enrichmentConnection = mock(Connection.class);
		Channel authChannel = mock(Channel.class);
		Channel enrichmentChannel = mock(Channel.class);
		when(auth.createConnection()).thenReturn(authConnection);
		when(enrichment.createConnection()).thenReturn(enrichmentConnection);
		when(authConnection.createChannel(false)).thenReturn(authChannel);
		when(enrichmentConnection.createChannel(false)).thenReturn(enrichmentChannel);
		when(authChannel.isOpen()).thenReturn(true);
		when(enrichmentChannel.isOpen()).thenReturn(true);
		var indicator = new WorkerRabbitHealthConfiguration().workerRabbitHealthIndicator(Map.of(
				"workerAuthRabbitConnectionFactory", auth,
				"placeEnrichmentControlConnectionFactory", enrichment,
				"placeEnrichmentConsumerConnectionFactory", consumer,
				"placeEnrichmentPublisherConnectionFactory", publisher));
		assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
		verify(authChannel).close();
		verify(enrichmentChannel).close();
		verifyNoInteractions(consumer, publisher);
		when(enrichment.createConnection()).thenThrow(new IllegalStateException("private-secret"));
		assertThat(indicator.health().getStatus()).isEqualTo(Status.DOWN);
		assertThat(indicator.health().toString()).doesNotContain("private-secret");
	}

	@Test
	void idleWorkerRetainsItsDefaultConnectionProbe() {
		ConnectionFactory idle = mock(ConnectionFactory.class);
		assertThat(WorkerRabbitHealthConfiguration.controlConnections(
				Map.of("rabbitConnectionFactory", idle))).containsExactly(idle);
	}

	@Test
	void everyCapabilityCombinationSelectsOnlyControlsInStableOrder() {
		List<String> names = List.of("workerAuthRabbitConnectionFactory",
				"placeEnrichmentControlConnectionFactory", "extractionJobControlConnectionFactory");
		for (int mask = 1; mask < 8; mask++) {
			Map<String, ConnectionFactory> factories = new LinkedHashMap<>();
			ConnectionFactory consumer = mock(ConnectionFactory.class), publisher = mock(ConnectionFactory.class);
			factories.put("extractionJobConsumerConnectionFactory", consumer);
			factories.put("extractionJobPublisherConnectionFactory", publisher);
			// Reverse insertion order must not change the chosen startup control.
			for (int i = names.size() - 1; i >= 0; i--) {
				if ((mask & (1 << i)) != 0) factories.put(names.get(i), mock(ConnectionFactory.class));
			}
			List<ConnectionFactory> expected = names.stream().filter(factories::containsKey).map(factories::get).toList();
			assertThat(WorkerRabbitHealthConfiguration.controlConnections(factories)).containsExactlyElementsOf(expected);
			verifyNoInteractions(consumer, publisher);
		}
	}

	@Test
	void sharedControlIsCheckedOnceAndUnknownMultipleFactoriesStillFail() {
		ConnectionFactory shared = mock(ConnectionFactory.class), enrichment = mock(ConnectionFactory.class);
		assertThat(WorkerRabbitHealthConfiguration.controlConnections(Map.of(
				"workerAuthRabbitConnectionFactory", shared,
				"placeEnrichmentControlConnectionFactory", enrichment,
				"extractionJobControlConnectionFactory", shared))).containsExactly(shared, enrichment);
		assertThatThrownBy(() -> WorkerRabbitHealthConfiguration.controlConnections(Map.of(
				"unknownConsumer", shared, "unknownPublisher", enrichment)))
				.isInstanceOf(IllegalStateException.class).hasMessage("Worker Rabbit control connection is not configured");
		assertThatThrownBy(() -> WorkerRabbitHealthConfiguration.controlConnections(Map.of()))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void eachControlFailureMakesHealthDownWithoutLeakingOrBorrowingWorkChannels() throws Exception {
		List<String> names = List.of("workerAuthRabbitConnectionFactory",
				"placeEnrichmentControlConnectionFactory", "extractionJobControlConnectionFactory");
		for (int failing = 0; failing < names.size(); failing++) {
			for (boolean closedChannel : List.of(false, true)) {
				Map<String, ConnectionFactory> factories = new LinkedHashMap<>();
				List<ConnectionFactory> controls = new ArrayList<>();
				List<Channel> channels = new ArrayList<>();
				for (String name : names) {
					ConnectionFactory factory = mock(ConnectionFactory.class);
					Connection connection = mock(Connection.class); Channel channel = mock(Channel.class);
					when(factory.createConnection()).thenReturn(connection);
					when(connection.createChannel(false)).thenReturn(channel); when(channel.isOpen()).thenReturn(true);
					factories.put(name, factory); controls.add(factory); channels.add(channel);
				}
				ConnectionFactory consumer = mock(ConnectionFactory.class), publisher = mock(ConnectionFactory.class);
				factories.put("extractionJobConsumerConnectionFactory", consumer);
				factories.put("extractionJobPublisherConnectionFactory", publisher);
				var indicator = new WorkerRabbitHealthConfiguration().workerRabbitHealthIndicator(factories);
				assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
				for (Channel channel : channels) verify(channel).close();
				if (closedChannel) when(channels.get(failing).isOpen()).thenReturn(false);
				else when(controls.get(failing).createConnection()).thenThrow(new IllegalStateException("private-secret"));
				var health = indicator.health();
				assertThat(health.getStatus()).isEqualTo(Status.DOWN);
				assertThat(health.getDetails()).containsExactlyEntriesOf(Map.of("reason", "RABBIT_NOT_READY"));
				assertThat(health.toString()).doesNotContain("private-secret");
				verifyNoInteractions(consumer, publisher);
			}
		}
	}
}
