package com.pinpop.worker.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.ConnectException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class WorkerRabbitConnectionProbeTest {

	private static final String SECRET = "must-not-appear";

	@Test
	void successfulConnectionCompletesWithoutRetry() {
		ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		WorkerRabbitConnectionProbe.Sleeper sleeper = mock(WorkerRabbitConnectionProbe.Sleeper.class);
		when(connectionFactory.createConnection()).thenReturn(connection);

		WorkerRabbitConnectionProbe probe = new WorkerRabbitConnectionProbe(
				connectionFactory,
				properties(),
				sleeper
		);

		probe.run(null);

		verify(connectionFactory).createConnection();
		verify(connection).close();
		verifyNoInteractions(sleeper);
	}

	@Test
	void unavailableBrokerRetriesFiveTimesThenFailsWithoutLoggingCredentials(CapturedOutput output) {
		ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
		when(connectionFactory.createConnection()).thenThrow(
				new AmqpConnectException(new ConnectException("connection refused " + SECRET))
		);
		List<Duration> sleeps = new ArrayList<>();
		WorkerRabbitConnectionProbe probe = new WorkerRabbitConnectionProbe(
				connectionFactory,
				properties(),
				sleeps::add
		);

		assertThatThrownBy(() -> probe.run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("RabbitMQ startup connection probe failed after 5 attempts "
						+ "(failure_type=ConnectException)")
				.hasMessageNotContaining(SECRET)
				.hasNoCause();

		verify(connectionFactory, times(5)).createConnection();
		assertThat(sleeps).containsExactly(
				Duration.ofSeconds(5),
				Duration.ofSeconds(5),
				Duration.ofSeconds(5),
				Duration.ofSeconds(5)
		);
		assertThat(output.getAll())
				.contains("event=worker_rabbitmq_connection_probe")
				.contains("outcome=failed")
				.contains("failure_type=ConnectException")
				.doesNotContain(SECRET);
	}

	private WorkerRabbitProbeProperties properties() {
		return new WorkerRabbitProbeProperties(
				"rabbitmq",
				5672,
				"/pinpop"
		);
	}

}
