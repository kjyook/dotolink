package com.pinpop.extractionjob.worker.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

class ExtractionJobRabbitPublisherTest {

	@Test
	void finalEligibilityIsCheckedAfterChannelSetupAndBeforeBrokerWrite() throws Exception {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel channel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(channel);
		var publisher = new ExtractionJobRabbitPublisher(
				connections, new ExtractionJobMessageCodec());

		assertThat(publisher.publish(UUID.randomUUID(), () -> false)).isFalse();

		verify(channel).confirmSelect();
		verify(channel, never()).basicPublish(
				anyString(), anyString(), anyBoolean(), any(), any(byte[].class));
		verify(channel, never()).waitForConfirms(anyLong());
	}
}
