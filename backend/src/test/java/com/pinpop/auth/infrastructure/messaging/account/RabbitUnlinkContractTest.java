package com.pinpop.auth.infrastructure.messaging.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.worker.account.RabbitUnlinkListener;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import com.rabbitmq.client.Channel;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

class RabbitUnlinkContractTest {

	private final RabbitUnlinkEventCodec codec = new RabbitUnlinkEventCodec();

	private ProcessUnlinkEventUseCase processor;

	private PublishUnlinkEventPort publisher;

	private Channel channel;

	private AuthUnlinkInvariantReadiness readiness;

	private UnlinkEvent event;

	@BeforeEach
	void setUp() {
		this.processor = mock(ProcessUnlinkEventUseCase.class);
		this.publisher = mock(PublishUnlinkEventPort.class);
		this.channel = mock(Channel.class);
		this.readiness = new AuthUnlinkInvariantReadiness(
				mock(AuthUnlinkPersistencePort.class));
		this.event = new UnlinkEvent(UUID.randomUUID(), 0,
				new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]),
				Instant.parse("2026-08-19T00:00:00.123456Z"), UnlinkReferrer.OTHER);
	}

	@Test
	void codecRoundTripPreservesThePseudonymousEventExactly() {
		byte[] wire = this.codec.encode(this.event);

		assertThat(this.codec.decode(wire)).isEqualTo(this.event);
		assertThat(new String(wire, StandardCharsets.UTF_8))
				.doesNotContain("userId", "email", "name", "subject\"");
	}

	@Test
	void codecRejectsDuplicateFieldsAndNonCanonicalPrecision() {
		String duplicate = new String(this.codec.encode(this.event), StandardCharsets.UTF_8)
				.replace("\"eventId\":", "\"eventId\":\"" + this.event.eventId()
						+ "\",\"eventId\":");
		assertThatThrownBy(() -> this.codec.decode(duplicate.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(IllegalArgumentException.class);

		String nanos = new String(this.codec.encode(this.event), StandardCharsets.UTF_8)
				.replace("2026-08-19T00:00:00.123456Z",
						"2026-08-19T00:00:00.123456789Z");
		assertThatThrownBy(() -> this.codec.decode(nanos.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void nonCanonicalUuidIsDirectlyRejectedWithoutCallingTheProcessor() throws Exception {
		String shortened = new String(this.codec.encode(this.event), StandardCharsets.UTF_8)
				.replace(this.event.eventId().toString(), "1-1-1-1-1");

		listener()
				.receive(new Message(shortened.getBytes(StandardCharsets.UTF_8),
						properties(13)), this.channel);

		verify(this.channel).basicReject(13, false);
		verifyNoInteractions(this.processor, this.publisher);
	}

	@Test
	void committedWorkerOutcomeIsAckedOnlyAfterTheProcessorReturns() throws Exception {
		when(this.processor.process(this.event))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.COMMITTED);

		listener()
				.receive(message(this.event, 7), this.channel);

		verify(this.processor).process(this.event);
		verify(this.channel).basicAck(7, false);
		verify(this.publisher, never()).publishConfirmed(any(), any(), any());
	}

	@Test
	void cleanedProcessedReceiptDuplicateIsAckedWithoutRepublish() throws Exception {
		when(this.processor.process(this.event))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.DUPLICATE);

		listener()
				.receive(message(this.event, 14), this.channel);

		verify(this.channel).basicAck(14, false);
		verify(this.publisher, never()).publishConfirmed(any(), any(), any());
	}

	@Test
	void futureEventIsAckedOnlyAfterConfirmedRetryPublish() throws Exception {
		when(this.processor.process(this.event))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.FUTURE_RETRY);
		when(this.publisher.publishConfirmed(any(),
				eq(PublishUnlinkEventPort.Route.RETRY_1M), eq(Duration.ofMillis(750))))
				.thenReturn(true);

		listener()
				.receive(message(this.event, 8), this.channel);

		verify(this.publisher).publishConfirmed(eq(this.event.nextAttempt()),
				eq(PublishUnlinkEventPort.Route.RETRY_1M), eq(Duration.ofMillis(750)));
		verify(this.channel).basicAck(8, false);
	}

	@Test
	void failedRetryPublishNacksForBrokerRedelivery() throws Exception {
		when(this.processor.process(this.event))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.FUTURE_RETRY);
		when(this.publisher.publishConfirmed(any(), any(), any())).thenReturn(false);

		listener()
				.receive(message(this.event, 9), this.channel);

		verify(this.channel).basicNack(9, false, true);
		verify(this.channel, never()).basicAck(9, false);
	}

	@Test
	void thrownRetryPublishIsAttemptedOnceAndCannotLoopInApplicationCode() throws Exception {
		when(this.processor.process(this.event))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.FUTURE_RETRY);
		doThrow(new IllegalStateException("broker unavailable")).when(this.publisher)
				.publishConfirmed(any(), any(), any());

		listener()
				.receive(message(this.event, 12), this.channel);

		verify(this.publisher, times(1)).publishConfirmed(any(), any(), any());
		verify(this.channel).basicNack(12, false, true);
	}

	@Test
	void unexpectedProcessorFailureRequeuesTheOriginalAttemptWithoutRepublishing()
			throws Exception {
		UnlinkEvent secondAttempt = new UnlinkEvent(this.event.eventId(), 2,
				this.event.subjectLookup(), this.event.receivedAt(), this.event.referrer());
		when(this.processor.process(secondAttempt))
				.thenThrow(new IllegalStateException("database unavailable"));

		listener()
				.receive(message(secondAttempt, 15), this.channel);

		verify(this.channel).basicNack(15, false, true);
		verify(this.channel, never()).basicAck(15, false);
		verify(this.channel, never()).basicReject(15, false);
		verifyNoInteractions(this.publisher);
	}

	@Test
	void malformedEnvelopeAndExhaustedRetryAreRejectedToTheDlq() throws Exception {
		Message malformed = new Message("{}".getBytes(StandardCharsets.UTF_8),
				properties(10));
		RabbitUnlinkListener listener = listener();
		listener.receive(malformed, this.channel);
		verify(this.channel).basicReject(10, false);
		assertThat(this.readiness.status())
				.isEqualTo(AuthUnlinkInvariantReadiness.Status.READY);

		UnlinkEvent exhausted = new UnlinkEvent(this.event.eventId(), 3,
				this.event.subjectLookup(), this.event.receivedAt(), this.event.referrer());
		when(this.processor.process(exhausted))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.FUTURE_RETRY);
		listener.receive(message(exhausted, 11), this.channel);
		verify(this.channel).basicReject(11, false);
		assertThat(this.readiness.status())
				.isEqualTo(AuthUnlinkInvariantReadiness.Status.READY);
	}

	@Test
	void terminalReceiptInvariantRejectsAndMonotonicallyMarksReadinessDown()
			throws Exception {
		when(this.processor.process(this.event))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.TERMINAL_INVARIANT);

		listener().receive(message(this.event, 16), this.channel);

		verify(this.channel).basicReject(16, false);
		assertThat(this.readiness.status())
				.isEqualTo(AuthUnlinkInvariantReadiness.Status.DOWN);
		when(this.processor.process(this.event))
				.thenReturn(ProcessUnlinkEventUseCase.Outcome.COMMITTED);
		listener().receive(message(this.event, 17), this.channel);
		verify(this.channel).basicAck(17, false);
		assertThat(this.readiness.status())
				.isEqualTo(AuthUnlinkInvariantReadiness.Status.DOWN);
	}

	@Test
	void publisherRequiresMandatoryConfirmAndClosesItsPerAttemptChannel() throws Exception {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel publishChannel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(publishChannel);
		when(publishChannel.waitForConfirms(any(Long.class))).thenReturn(true);
		try (RabbitUnlinkPublisher publisher =
				new RabbitUnlinkPublisher(connections, this.codec)) {
			assertThat(publisher.publishConfirmed(this.event,
					PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(200))).isTrue();
		}
		verify(publishChannel).confirmSelect();
		verify(publishChannel).basicPublish(eq(RabbitUnlinkTopology.EXCHANGE),
				eq(RabbitUnlinkTopology.PRIMARY), eq(true), any(), any(byte[].class));
		verify(publishChannel).abort();
		verify(connection).close();
	}

	@Test
	void publisherCloseJoinsTrackedCleanupWithoutDelayingTheRequestResult() throws Exception {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel publishChannel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(publishChannel);
		when(publishChannel.waitForConfirms(any(Long.class))).thenReturn(true);
		CountDownLatch cleanupEntered = new CountDownLatch(1);
		CountDownLatch releaseCleanup = new CountDownLatch(1);
		doAnswer(invocation -> {
			cleanupEntered.countDown();
			releaseCleanup.await();
			return null;
		}).when(publishChannel).abort();
		ExecutorService publishExecutor = Executors.newSingleThreadExecutor();
		ExecutorService cleanupExecutor = Executors.newSingleThreadExecutor();
		RabbitUnlinkPublisher publisher = new RabbitUnlinkPublisher(connections, this.codec,
				publishExecutor, cleanupExecutor, Duration.ofSeconds(2));
		try {
			assertThat(publisher.publishConfirmed(this.event,
					PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(200))).isTrue();
			assertThat(cleanupEntered.await(1, TimeUnit.SECONDS)).isTrue();
			CompletableFuture<Void> firstClose = CompletableFuture.runAsync(publisher::close);
			CompletableFuture<Void> secondClose = CompletableFuture.runAsync(publisher::close);
			assertThatThrownBy(() -> firstClose.get(100, TimeUnit.MILLISECONDS))
					.isInstanceOf(TimeoutException.class);
			assertThatThrownBy(() -> secondClose.get(100, TimeUnit.MILLISECONDS))
					.isInstanceOf(TimeoutException.class);
			releaseCleanup.countDown();
			firstClose.get(1, TimeUnit.SECONDS);
			secondClose.get(1, TimeUnit.SECONDS);
			publisher.close();
		}
		finally {
			releaseCleanup.countDown();
		}
		verify(publishChannel, times(1)).abort();
		verify(connection, times(1)).close();
	}

	@Test
	void publisherCloseTimeoutIsExplicitAndCanBeRetriedAfterCleanupRecovers() throws Exception {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel publishChannel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(publishChannel);
		when(publishChannel.waitForConfirms(any(Long.class))).thenReturn(true);
		CountDownLatch cleanupEntered = new CountDownLatch(1);
		CountDownLatch releaseCleanup = new CountDownLatch(1);
		doAnswer(invocation -> {
			cleanupEntered.countDown();
			releaseCleanup.await();
			return null;
		}).when(publishChannel).abort();
		RabbitUnlinkPublisher publisher = new RabbitUnlinkPublisher(connections, this.codec,
				Executors.newSingleThreadExecutor(), Executors.newSingleThreadExecutor(),
				Duration.ofMillis(100));
		try {
			assertThat(publisher.publishConfirmed(this.event,
					PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(50))).isTrue();
			assertThat(cleanupEntered.await(1, TimeUnit.SECONDS)).isTrue();
			assertThatThrownBy(publisher::close).isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("timed out");
			releaseCleanup.countDown();
			publisher.close();
		}
		finally {
			releaseCleanup.countDown();
		}
		verify(publishChannel, times(1)).abort();
		verify(connection, times(1)).close();
	}

	@Test
	void publisherCleanupFailureCannotBeReportedAsAClosedPublisher() throws Exception {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel publishChannel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(publishChannel);
		when(publishChannel.waitForConfirms(any(Long.class))).thenReturn(true);
		doThrow(new java.io.IOException("abort failed")).when(publishChannel).abort();
		doThrow(new IllegalStateException("connection close failed")).when(connection).close();
		ExecutorService publishExecutor = Executors.newSingleThreadExecutor();
		ExecutorService cleanupExecutor = Executors.newSingleThreadExecutor();
		RabbitUnlinkPublisher publisher = new RabbitUnlinkPublisher(connections, this.codec,
				publishExecutor, cleanupExecutor, Duration.ofSeconds(1));
		try {
			assertThat(publisher.publishConfirmed(this.event,
					PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(200))).isTrue();
			assertThatThrownBy(publisher::close).isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("cleanup failed");
			assertThatThrownBy(publisher::close).isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("cleanup failed");
		}
		finally {
			publishExecutor.shutdownNow();
			cleanupExecutor.shutdownNow();
		}
		verify(publishChannel, times(1)).abort();
		verify(connection, times(1)).close();
	}

	@Test
	void publisherRejectsNewAdmissionAfterCloseWithoutOpeningAConnection() {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		RabbitUnlinkPublisher publisher = new RabbitUnlinkPublisher(connections, this.codec);

		publisher.close();

		assertThat(publisher.publishConfirmed(this.event,
				PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(50))).isFalse();
		publisher.close();
		verifyNoInteractions(connections);
	}

	@Test
	void publisherTimeoutInterruptsAndAbortsTheInFlightChannel() throws Exception {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel publishChannel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(publishChannel);
		CountDownLatch entered = new CountDownLatch(1);
		doAnswer(invocation -> {
			entered.countDown();
			try {
				Thread.sleep(10_000);
			}
			catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
				throw new java.io.IOException("interrupted");
			}
			return null;
		}).when(publishChannel).basicPublish(any(), any(), eq(true), any(), any(byte[].class));

		try (RabbitUnlinkPublisher publisher =
				new RabbitUnlinkPublisher(connections, this.codec)) {
			assertThat(publisher.publishConfirmed(this.event,
					PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(25))).isFalse();
			assertThat(entered.await(1, TimeUnit.SECONDS)).isTrue();
		}
		verify(publishChannel, timeout(1_000)).abort();
	}

	private RabbitUnlinkListener listener() {
		return new RabbitUnlinkListener(this.processor, this.publisher, this.codec,
				this.readiness);
	}

	@Test
	void cancellationBeforeThePublishStartCasCannotLatePublish() throws Exception {
		ConnectionFactory connections = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel publishChannel = mock(Channel.class);
		when(connections.createConnection()).thenReturn(connection);
		when(connection.createChannel(false)).thenReturn(publishChannel);
		CountDownLatch enteredSetup = new CountDownLatch(1);
		CountDownLatch releaseSetup = new CountDownLatch(1);
		doAnswer(invocation -> {
			enteredSetup.countDown();
			while (true) {
				try {
					releaseSetup.await();
					break;
				}
				catch (InterruptedException ignored) {
					// Model setup that ignores cancellation before the publish-start CAS.
				}
			}
			return null;
		}).when(publishChannel).confirmSelect();
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try (RabbitUnlinkPublisher publisher =
				new RabbitUnlinkPublisher(connections, this.codec, executor)) {
			assertThat(publisher.publishConfirmed(this.event,
					PublishUnlinkEventPort.Route.PRIMARY, Duration.ofMillis(25))).isFalse();
			assertThat(enteredSetup.await(1, TimeUnit.SECONDS)).isTrue();
			releaseSetup.countDown();
			executor.submit(() -> { }).get(1, TimeUnit.SECONDS);
			verify(publishChannel, never()).basicPublish(any(), any(), eq(true), any(),
					any(byte[].class));
		}
	}

	private Message message(UnlinkEvent value, long tag) {
		return new Message(this.codec.encode(value), properties(tag));
	}

	private static MessageProperties properties(long tag) {
		MessageProperties properties = new MessageProperties();
		properties.setDeliveryTag(tag);
		return properties;
	}
}
