package com.pinpop.extractionjob.worker.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

class RabbitExtractionJobListenerTest {

	@Test
	void springImportSelectsTheRuntimeDependencyConstructor() {
		new ApplicationContextRunner()
				.withUserConfiguration(ImportedListenerConfiguration.class)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(RabbitExtractionJobListener.class);
				});
	}

	@Test
	void transientFailureKeepsTheMessageUnackedDuringRecoveryBackoff() throws Exception {
		ExtractionJobMessageCodec codec = new ExtractionJobMessageCodec();
		RunExtractionJobUseCase jobs = jobId -> {
			throw new IllegalStateException("database unavailable");
		};
		AtomicInteger backoffs = new AtomicInteger();
		RabbitExtractionJobListener listener = new RabbitExtractionJobListener(
				codec, jobs, () -> backoffs.incrementAndGet());
		MessageProperties properties = new MessageProperties();
		properties.setDeliveryTag(17);
		Message message = new Message(codec.encode(java.util.UUID.randomUUID()), properties);
		Channel channel = mock(Channel.class);

		listener.receive(message, channel);

		assertThat(backoffs).hasValue(1);
		verify(channel).basicNack(17, false, true);
	}

	@Test
	void activeLeaseOutcomeUsesTheSameBoundedRecoveryPath() throws Exception {
		ExtractionJobMessageCodec codec = mock(ExtractionJobMessageCodec.class);
		when(codec.decode(org.mockito.ArgumentMatchers.any(Message.class)))
				.thenReturn(java.util.UUID.randomUUID());
		RunExtractionJobUseCase jobs = jobId -> RunExtractionJobUseCase.Outcome.NACK_REQUEUE;
		AtomicInteger backoffs = new AtomicInteger();
		RabbitExtractionJobListener listener = new RabbitExtractionJobListener(
				codec, jobs, () -> backoffs.incrementAndGet());
		MessageProperties properties = new MessageProperties();
		properties.setDeliveryTag(18);
		Channel channel = mock(Channel.class);

		listener.receive(new Message(new byte[0], properties), channel);

		assertThat(backoffs).hasValue(1);
		verify(channel).basicNack(18, false, true);
	}

	@Configuration(proxyBeanMethods = false)
	@Import(RabbitExtractionJobListener.class)
	static class ImportedListenerConfiguration {
		@Bean ExtractionJobMessageCodec extractionJobMessageCodec() {
			return new ExtractionJobMessageCodec();
		}

		@Bean RunExtractionJobUseCase runExtractionJobUseCase() {
			return jobId -> RunExtractionJobUseCase.Outcome.ACK;
		}
	}
}
