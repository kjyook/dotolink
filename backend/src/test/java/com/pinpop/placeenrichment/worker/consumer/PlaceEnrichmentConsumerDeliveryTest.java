package com.pinpop.placeenrichment.worker.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Consumption;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldResolution;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldState;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import com.pinpop.placeenrichment.worker.messaging.StrictPlaceEnrichmentMessagePropertiesConverter;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;

class PlaceEnrichmentConsumerDeliveryTest {

	private static final UUID JOB_ID =
			UUID.fromString("18300000-0000-0000-0000-000000000183");

	private static final Instant REQUESTED_AT = Instant.parse("2026-09-03T02:30:00Z");

	@Test
	void holdMarksDownSleepsBeforeEveryProbeAndReturnsOnlyAfterTheFullUnionIsReady() {
		AtomicInteger probes = new AtomicInteger();
		List<Duration> sleeps = new ArrayList<>();
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		PlaceEnrichmentConsumerHoldRecovery recovery = new PlaceEnrichmentConsumerHoldRecovery(
				() -> {
					int probe = probes.incrementAndGet();
					if (probe == 1) {
						throw new IllegalStateException("probe failure must remain inside hold");
					}
					return probe == 3 ? PlaceEnrichmentConsumerPrerequisites.Check.up()
							: PlaceEnrichmentConsumerPrerequisites.Check.down(
									HoldReason.RABBIT_NOT_READY);
				},
				readiness, sleeps::add);

		var held = readiness.beginHold(HoldReason.DATABASE_NOT_READY);
		assertThat(recovery.awaitReady(HoldReason.DATABASE_NOT_READY)).isTrue();

		assertThat(sleeps).containsExactly(
				Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5));
		assertThat(probes).hasValue(3);
		assertThat(readiness.state().status())
				.isEqualTo(PlaceEnrichmentConsumerReadiness.Status.DOWN);
		assertThat(readiness.state().reason())
				.isEqualTo(HoldReason.RABBIT_NOT_READY);
		assertThat(new PlaceEnrichmentConsumerHealthIndicator(
				PlaceEnrichmentConsumerPrerequisites.Check::up, readiness).health()
				.getDetails()).containsEntry("reason", HoldReason.RABBIT_NOT_READY.name());

		held.complete(true);
		held.close();

		assertThat(readiness.state()).isEqualTo(new PlaceEnrichmentConsumerReadiness.State(
				PlaceEnrichmentConsumerReadiness.Status.READY, HoldReason.NONE));
	}

	@Test
	void poisonRejectsWithoutApplicationCallOrImplicitChannelAction() throws Exception {
		ConsumePlaceEnrichmentJobUseCase consumer = mock(ConsumePlaceEnrichmentJobUseCase.class);
		Channel channel = mock(Channel.class);
		RabbitPlaceEnrichmentListener listener = listener(
				consumer, PlaceEnrichmentConsumerPrerequisites.Check::up,
				new PlaceEnrichmentConsumerReadiness(),
				new PlaceEnrichmentConsumerHoldRecovery(
						PlaceEnrichmentConsumerPrerequisites.Check::up,
						new PlaceEnrichmentConsumerReadiness(), ignored -> { }));

		listener.receive(new Message("not-json".getBytes(StandardCharsets.UTF_8),
				properties(11L)), channel);

		verify(channel).basicReject(11L, false);
		verifyNoMoreInteractions(channel);
		verifyNoInteractions(consumer);
	}

	@Test
	void ownedOutcomesMapToExactlyAckRejectOrFiveSecondGatedNack() throws Exception {
		for (ConsumePlaceEnrichmentJobUseCase.Outcome outcome :
				ConsumePlaceEnrichmentJobUseCase.Outcome.values()) {
			ConsumePlaceEnrichmentJobUseCase consumer = mock(
					ConsumePlaceEnrichmentJobUseCase.class);
			when(consumer.consume(any())).thenReturn(switch (outcome) {
				case ACK -> Consumption.ack();
				case REJECT_NO_REQUEUE -> Consumption.reject();
				case HOLD_THEN_NACK_REQUEUE -> Consumption.hold(HoldReason.PUBLISH_TIMEOUT);
			});
			Channel channel = mock(Channel.class);
			AtomicInteger probes = new AtomicInteger();
			List<Duration> sleeps = new ArrayList<>();
			PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
			PlaceEnrichmentConsumerHoldRecovery hold = new PlaceEnrichmentConsumerHoldRecovery(
					() -> probes.incrementAndGet() == 1
							? PlaceEnrichmentConsumerPrerequisites.Check.up()
							: PlaceEnrichmentConsumerPrerequisites.Check.down(
									HoldReason.PROVIDER_NOT_READY),
					readiness, sleeps::add);
			RabbitPlaceEnrichmentListener listener = listener(
					consumer, PlaceEnrichmentConsumerPrerequisites.Check::up,
					readiness, hold);

			listener.receive(canonical(12L), channel);

			switch (outcome) {
				case ACK -> verify(channel).basicAck(12L, false);
				case REJECT_NO_REQUEUE -> verify(channel).basicReject(12L, false);
				case HOLD_THEN_NACK_REQUEUE -> {
					assertThat(sleeps).containsExactly(Duration.ofSeconds(5));
					assertThat(probes).hasValue(1);
					verify(channel).basicNack(12L, false, true);
				}
			}
			verifyNoMoreInteractions(channel);
		}
	}

	@Test
	void prerequisiteLossAcceptsNoApplicationWorkAndNacksOnlyAfterRecovery() throws Exception {
		ConsumePlaceEnrichmentJobUseCase consumer = mock(ConsumePlaceEnrichmentJobUseCase.class);
		Channel channel = mock(Channel.class);
		List<Duration> sleeps = new ArrayList<>();
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		PlaceEnrichmentConsumerHoldRecovery hold = new PlaceEnrichmentConsumerHoldRecovery(
				PlaceEnrichmentConsumerPrerequisites.Check::up,
				readiness, sleeps::add);
		RabbitPlaceEnrichmentListener listener = listener(consumer,
				() -> PlaceEnrichmentConsumerPrerequisites.Check.down(
						HoldReason.TOPOLOGY_NOT_READY),
				readiness, hold);

		listener.receive(canonical(13L), channel);

		assertThat(sleeps).containsExactly(Duration.ofSeconds(5));
		verify(channel).basicNack(13L, false, true);
		verifyNoMoreInteractions(channel);
		verifyNoInteractions(consumer);
	}

	@Test
	void thrownInitialPrerequisiteProbeUsesFiveSecondHoldAndExplicitNack() throws Exception {
		ConsumePlaceEnrichmentJobUseCase consumer = mock(ConsumePlaceEnrichmentJobUseCase.class);
		Channel channel = mock(Channel.class);
		List<Duration> sleeps = new ArrayList<>();
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		PlaceEnrichmentConsumerHoldRecovery hold = new PlaceEnrichmentConsumerHoldRecovery(
				PlaceEnrichmentConsumerPrerequisites.Check::up,
				readiness, sleeps::add);
		RabbitPlaceEnrichmentListener listener = listener(consumer, () -> {
			throw new IllegalStateException("private prerequisite failure");
		}, readiness, hold);

		listener.receive(canonical(15L), channel);

		assertThat(sleeps).containsExactly(Duration.ofSeconds(5));
		verify(channel).basicNack(15L, false, true);
		verifyNoMoreInteractions(channel);
		verifyNoInteractions(consumer);
	}

	@Test
	void interruptedHoldMarksDownAndNacksExplicitlyWithoutApplicationWork() throws Exception {
		ConsumePlaceEnrichmentJobUseCase consumer = mock(ConsumePlaceEnrichmentJobUseCase.class);
		Channel channel = mock(Channel.class);
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		PlaceEnrichmentConsumerHoldRecovery hold = new PlaceEnrichmentConsumerHoldRecovery(
				PlaceEnrichmentConsumerPrerequisites.Check::up,
				readiness, ignored -> {
					throw new InterruptedException("worker shutdown");
				});
		RabbitPlaceEnrichmentListener listener = listener(consumer,
				() -> PlaceEnrichmentConsumerPrerequisites.Check.down(
						HoldReason.DATABASE_NOT_READY),
				readiness, hold);

		try {
			listener.receive(canonical(16L), channel);

			assertThat(Thread.currentThread().isInterrupted()).isTrue();
			assertThat(readiness.state()).isEqualTo(new PlaceEnrichmentConsumerReadiness.State(
					PlaceEnrichmentConsumerReadiness.Status.DOWN,
					HoldReason.UNEXPECTED_INTERNAL));
			verify(channel).basicNack(16L, false, true);
			verifyNoMoreInteractions(channel);
			verifyNoInteractions(consumer);
		}
		finally {
			Thread.interrupted();
		}
		assertThat(readiness.ready().status()).isEqualTo(PlaceEnrichmentConsumerReadiness.Status.READY);
	}

	@Test
	void authoritativeHoldRereadsAfterEachCooldownAndUsesTerminalDisposition() throws Exception {
		ConsumePlaceEnrichmentJobUseCase consumer = mock(ConsumePlaceEnrichmentJobUseCase.class);
		HoldState state = new HoldState(JOB_ID, 2L, UUID.randomUUID(),
				HoldState.Kind.FINAL_WRITE);
		when(consumer.consume(any())).thenReturn(Consumption.hold(
				HoldReason.DATABASE_NOT_READY, state));
		when(consumer.reconcile(state)).thenReturn(
				HoldResolution.retry(HoldReason.DATABASE_NOT_READY),
				HoldResolution.resolved(HoldResolution.Status.ACK));
		Channel channel = mock(Channel.class);
		List<Duration> sleeps = new ArrayList<>();
		PlaceEnrichmentConsumerReadiness readiness = new PlaceEnrichmentConsumerReadiness();
		RabbitPlaceEnrichmentListener listener = listener(consumer,
				PlaceEnrichmentConsumerPrerequisites.Check::up, readiness,
				new PlaceEnrichmentConsumerHoldRecovery(
						PlaceEnrichmentConsumerPrerequisites.Check::up,
						readiness, sleeps::add));

		listener.receive(canonical(14L), channel);

		assertThat(sleeps).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(5));
		verify(consumer, org.mockito.Mockito.times(2)).reconcile(state);
		verify(channel).basicAck(14L, false);
		verifyNoMoreInteractions(channel);
	}

	@Test
	void overlappingHoldsKeepHealthDownUntilTheLastDeliveryCompletes() {
		var readiness = new PlaceEnrichmentConsumerReadiness();
		var first = readiness.beginHold(HoldReason.DATABASE_NOT_READY);
		var second = readiness.beginHold(HoldReason.PROVIDER_NOT_READY);
		first.complete(true);
		first.close();
		assertThat(readiness.ready().status()).isEqualTo(PlaceEnrichmentConsumerReadiness.Status.DOWN);
		assertThat(new PlaceEnrichmentConsumerHealthIndicator(
				PlaceEnrichmentConsumerPrerequisites.Check::up, readiness).health().getStatus().getCode()).isEqualTo("DOWN");
		second.complete(true);
		second.close();
		assertThat(readiness.state().status()).isEqualTo(PlaceEnrichmentConsumerReadiness.Status.READY);
		try (var third = readiness.beginHold(HoldReason.DATABASE_NOT_READY)) {
			assertThat(readiness.ready().status()).isEqualTo(PlaceEnrichmentConsumerReadiness.Status.DOWN);
		}
		assertThat(readiness.ready().status()).isEqualTo(PlaceEnrichmentConsumerReadiness.Status.READY);
	}

	@Test
	void failedAcknowledgementReleasesOnlyItsOwnHoldLease() throws Exception {
		var readiness = new PlaceEnrichmentConsumerReadiness();
		var other = readiness.beginHold(HoldReason.PROVIDER_NOT_READY);
		var consumer = mock(ConsumePlaceEnrichmentJobUseCase.class);
		var held = new HoldState(JOB_ID, 2L, UUID.randomUUID(), HoldState.Kind.FINAL_WRITE);
		when(consumer.consume(any())).thenReturn(Consumption.hold(HoldReason.DATABASE_NOT_READY, held));
		when(consumer.reconcile(held)).thenReturn(HoldResolution.resolved(HoldResolution.Status.ACK));
		var channel = mock(Channel.class);
		org.mockito.Mockito.doThrow(new java.io.IOException("fixture acknowledgement failure"))
				.when(channel).basicAck(18L, false);
		var listener = listener(consumer, PlaceEnrichmentConsumerPrerequisites.Check::up, readiness,
				new PlaceEnrichmentConsumerHoldRecovery(PlaceEnrichmentConsumerPrerequisites.Check::up, readiness, ignored -> { }));
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> listener.receive(canonical(18L), channel))
				.isInstanceOf(java.io.IOException.class);
		assertThat(readiness.ready().status()).isEqualTo(PlaceEnrichmentConsumerReadiness.Status.DOWN);
		other.complete(true);
		assertThat(readiness.state().status()).isEqualTo(PlaceEnrichmentConsumerReadiness.Status.READY);
	}

	private static RabbitPlaceEnrichmentListener listener(
			ConsumePlaceEnrichmentJobUseCase consumer,
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness,
			PlaceEnrichmentConsumerHoldRecovery hold) {
		return new RabbitPlaceEnrichmentListener(
				new PlaceEnrichmentRequestDecoder(), consumer,
				new ManualPlaceEnrichmentDelivery(), prerequisites, readiness, hold,
				ObservePlaceEnrichmentConsumerUseCase.noop());
	}

	private static Message canonical(long deliveryTag) {
		String body = "{\"schemaVersion\":\"place-enrichment-request.v1\","
				+ "\"jobId\":\"" + JOB_ID + "\",\"provider\":\"KAKAO\","
				+ "\"providerPlaceId\":\"123456789\","
				+ "\"requestedAt\":\"2026-09-03T02:30:00Z\"}";
		return new Message(body.getBytes(StandardCharsets.UTF_8), properties(deliveryTag));
	}

	private static org.springframework.amqp.core.MessageProperties properties(long deliveryTag) {
		AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
				.contentType("application/json")
				.contentEncoding("UTF-8")
				.deliveryMode(2)
				.messageId(JOB_ID.toString())
				.timestamp(Date.from(REQUESTED_AT))
				.build();
		return new StrictPlaceEnrichmentMessagePropertiesConverter().toMessageProperties(
				properties,
				new Envelope(deliveryTag, false, RabbitPlaceEnrichmentTopology.EXCHANGE,
						RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE),
				"UTF-8");
	}
}
