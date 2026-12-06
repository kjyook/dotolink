package com.pinpop.auth.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkPublisher;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

class RabbitUnlinkPublisherMetricTimestampTest {

	@Test
	void canonicalReceivedAtIsTheBrokerHeadAgeTimestamp() throws Exception {
		Instant receivedAt = Instant.parse("2026-08-23T03:00:00.123Z");
		UnlinkEvent event = new UnlinkEvent(UUID.randomUUID(), 0,
				new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]), receivedAt,
				UnlinkReferrer.OTHER);
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel channel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(channel);
		when(channel.waitForConfirms(anyLong())).thenReturn(true);

		try (RabbitUnlinkPublisher publisher =
				new RabbitUnlinkPublisher(connections, new RabbitUnlinkEventCodec())) {
			assertThat(publisher.publishConfirmed(event,
					PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(200))).isTrue();
		}

		ArgumentCaptor<AMQP.BasicProperties> properties =
				ArgumentCaptor.forClass(AMQP.BasicProperties.class);
		verify(channel).basicPublish(anyString(), anyString(), anyBoolean(),
				properties.capture(), any(byte[].class));
		assertThat(properties.getValue().getTimestamp().toInstant()).isEqualTo(receivedAt);
	}
}
