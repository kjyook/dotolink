package com.pinpop.placeenrichment.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishResult;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.Route;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagingReadinessPort.Reason;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ReturnListener;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

class RabbitPlaceEnrichmentContractTest {

	private static final UUID JOB_ID =
			UUID.fromString("17800000-0000-0000-0000-000000000178");

	private static final Instant REQUESTED_AT = Instant.parse("2026-09-02T01:23:45Z");

	private ConnectionFactory connections;

	private Connection connection;

	private Channel channel;

	private PublishRequest request;

	@BeforeEach
	void setUp() {
		this.connections = mock(ConnectionFactory.class);
		this.connection = mock(Connection.class);
		this.channel = mock(Channel.class);
		this.request = new PublishRequest(JOB_ID, "123456789", REQUESTED_AT);
		when(this.connections.createConnection()).thenReturn(this.connection);
		when(this.connection.createChannel(false)).thenReturn(this.channel);
	}

	@Test
	void topologyIsTheExactDedicatedAtLeastOnceQuorumGraph() {
		Declarables topology = RabbitPlaceEnrichmentTopology.declarables();
		assertThat(topology.getDeclarablesByType(DirectExchange.class))
				.singleElement().satisfies(exchange -> {
					assertThat(exchange.getName())
							.isEqualTo(RabbitPlaceEnrichmentTopology.EXCHANGE);
					assertThat(exchange.isDurable()).isTrue();
					assertThat(exchange.isAutoDelete()).isFalse();
				});

		Map<String, Queue> queues = topology.getDeclarablesByType(Queue.class).stream()
				.collect(Collectors.toUnmodifiableMap(Queue::getName, Function.identity()));
		assertThat(queues).containsOnlyKeys(
				RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE,
				RabbitPlaceEnrichmentTopology.RETRY_QUEUE,
				RabbitPlaceEnrichmentTopology.DLQ);
		queues.values().forEach(queue -> {
			assertThat(queue.isDurable()).isTrue();
			assertThat(queue.isExclusive()).isFalse();
			assertThat(queue.isAutoDelete()).isFalse();
			assertThat(queue.getArguments())
					.containsEntry("x-queue-type", "quorum")
					.containsEntry("x-overflow", "reject-publish");
		});
		assertThat(queues.get(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE).getArguments())
				.containsEntry("x-dead-letter-exchange",
						RabbitPlaceEnrichmentTopology.EXCHANGE)
				.containsEntry("x-dead-letter-routing-key",
						RabbitPlaceEnrichmentTopology.DLQ_ROUTE)
				.containsEntry("x-dead-letter-strategy", "at-least-once")
				.containsEntry("x-delivery-limit", -1L)
				.doesNotContainKey("x-message-ttl");
		assertThat(queues.get(RabbitPlaceEnrichmentTopology.RETRY_QUEUE).getArguments())
				.containsEntry("x-dead-letter-exchange",
						RabbitPlaceEnrichmentTopology.EXCHANGE)
				.containsEntry("x-dead-letter-routing-key",
						RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE)
				.containsEntry("x-dead-letter-strategy", "at-least-once")
				.containsEntry("x-message-ttl", 60_000L)
				.doesNotContainKey("x-delivery-limit");
		assertThat(queues.get(RabbitPlaceEnrichmentTopology.DLQ).getArguments())
				.doesNotContainKeys("x-message-ttl", "x-dead-letter-exchange",
						"x-dead-letter-routing-key", "x-dead-letter-strategy");

		Set<String> bindings = topology.getDeclarablesByType(Binding.class).stream()
				.map(binding -> binding.getDestination() + "|" + binding.getExchange()
						+ "|" + binding.getRoutingKey())
				.collect(Collectors.toUnmodifiableSet());
		assertThat(bindings).containsExactlyInAnyOrder(
				RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE + "|"
						+ RabbitPlaceEnrichmentTopology.EXCHANGE + "|"
						+ RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE,
				RabbitPlaceEnrichmentTopology.RETRY_QUEUE + "|"
						+ RabbitPlaceEnrichmentTopology.EXCHANGE + "|"
						+ RabbitPlaceEnrichmentTopology.RETRY_ROUTE,
				RabbitPlaceEnrichmentTopology.DLQ + "|"
						+ RabbitPlaceEnrichmentTopology.EXCHANGE + "|"
						+ RabbitPlaceEnrichmentTopology.DLQ_ROUTE);
	}

	@Test
	void topologyNamesAndDeclarationsStayIsolatedFromAuthUnlink() {
		Set<String> enrichment = Set.of(
				RabbitPlaceEnrichmentTopology.EXCHANGE,
				RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE,
				RabbitPlaceEnrichmentTopology.RETRY_QUEUE,
				RabbitPlaceEnrichmentTopology.DLQ);
		Set<String> auth = Set.of(RabbitUnlinkTopology.EXCHANGE,
				RabbitUnlinkTopology.PRIMARY_QUEUE, RabbitUnlinkTopology.RETRY_1M_QUEUE,
				RabbitUnlinkTopology.RETRY_5M_QUEUE, RabbitUnlinkTopology.RETRY_30M_QUEUE,
				RabbitUnlinkTopology.DLQ);
		assertThat(enrichment).doesNotContainAnyElementsOf(auth);
		assertThat(RabbitPlaceEnrichmentTopology.declarables().getDeclarables())
				.allSatisfy(value -> assertThat(value.toString()).doesNotContain("auth.unlink"));
	}

	@Test
	void publisherEmitsCanonicalIdentifierOnlyBodyAndExactFiveProperties() throws Exception {
		when(this.channel.waitForConfirms(anyLong())).thenReturn(true);

		assertThat(new RabbitPlaceEnrichmentPublisher(this.connections)
				.publish(this.request, Route.PRIMARY)).isEqualTo(PublishResult.CONFIRMED);

		ArgumentCaptor<AMQP.BasicProperties> properties =
				ArgumentCaptor.forClass(AMQP.BasicProperties.class);
		ArgumentCaptor<byte[]> body = ArgumentCaptor.forClass(byte[].class);
		verify(this.channel).basicPublish(eq(RabbitPlaceEnrichmentTopology.EXCHANGE),
				eq(RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE), eq(true),
				properties.capture(), body.capture());
		assertThat(properties.getValue().getContentType()).isEqualTo("application/json");
		assertThat(properties.getValue().getContentEncoding()).isEqualTo("UTF-8");
		assertThat(properties.getValue().getDeliveryMode()).isEqualTo(2);
		assertThat(properties.getValue().getMessageId()).isEqualTo(JOB_ID.toString());
		assertThat(properties.getValue().getTimestamp().toInstant()).isEqualTo(REQUESTED_AT);
		assertThat(properties.getValue().getHeaders()).isNull();
		assertThat(properties.getValue().getCorrelationId()).isNull();
		assertThat(properties.getValue().getReplyTo()).isNull();
		assertThat(properties.getValue().getExpiration()).isNull();
		assertThat(properties.getValue().getPriority()).isNull();
		assertThat(properties.getValue().getType()).isNull();
		assertThat(properties.getValue().getUserId()).isNull();
		assertThat(properties.getValue().getAppId()).isNull();
		assertThat(properties.getValue().getClusterId()).isNull();

		String json = new String(body.getValue(), StandardCharsets.UTF_8);
		assertThat(json).isEqualTo("{\"schemaVersion\":\"place-enrichment-request.v1\","
				+ "\"jobId\":\"" + JOB_ID + "\",\"provider\":\"KAKAO\","
				+ "\"providerPlaceId\":\"123456789\","
				+ "\"requestedAt\":\"2026-09-02T01:23:45Z\"}");
		assertThat(json).doesNotContain("user", "card", "instagram", "caption",
				"gemini", "proof", "sourceContext", "payload", "retryCount");
		ArgumentCaptor<Long> confirmWait = ArgumentCaptor.forClass(Long.class);
		verify(this.channel).waitForConfirms(confirmWait.capture());
		assertThat(confirmWait.getValue()).isBetween(1L, 5_000L);
		verify(this.channel, timeout(1_000)).abort();
		verify(this.connection, timeout(1_000)).close();
	}

	@Test
	void publisherUsesTheRetryRouteWithoutMutatingTheCanonicalMessage() throws Exception {
		when(this.channel.waitForConfirms(anyLong())).thenReturn(true);

		assertThat(new RabbitPlaceEnrichmentPublisher(this.connections)
				.publish(this.request, Route.RETRY_60_SECONDS))
				.isEqualTo(PublishResult.CONFIRMED);

		verify(this.channel).basicPublish(eq(RabbitPlaceEnrichmentTopology.EXCHANGE),
				eq(RabbitPlaceEnrichmentTopology.RETRY_ROUTE), eq(true), any(), any());
	}

	@Test
	void publisherClosesKnownNackReturnTimeoutAndUnknownDistinctly() throws Exception {
		when(this.channel.waitForConfirms(anyLong())).thenReturn(false);
		assertThat(new RabbitPlaceEnrichmentPublisher(this.connections)
				.publish(this.request, Route.PRIMARY)).isEqualTo(PublishResult.PUBLISH_NACK);

		resetBroker();
		AtomicReference<ReturnListener> listener = new AtomicReference<>();
		doAnswer(invocation -> {
			listener.set(invocation.getArgument(0));
			return null;
		}).when(this.channel).addReturnListener(any(ReturnListener.class));
		doAnswer(invocation -> {
			listener.get().handleReturn(312, "NO_ROUTE",
					RabbitPlaceEnrichmentTopology.EXCHANGE,
					RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE,
					invocation.getArgument(3), invocation.getArgument(4));
			return null;
		}).when(this.channel).basicPublish(any(), any(), anyBoolean(), any(), any());
		when(this.channel.waitForConfirms(anyLong())).thenReturn(true);
		assertThat(new RabbitPlaceEnrichmentPublisher(this.connections)
				.publish(this.request, Route.PRIMARY))
				.isEqualTo(PublishResult.PUBLISH_RETURNED);

		resetBroker();
		when(this.channel.waitForConfirms(anyLong())).thenThrow(new TimeoutException());
		assertThat(new RabbitPlaceEnrichmentPublisher(this.connections)
				.publish(this.request, Route.PRIMARY))
				.isEqualTo(PublishResult.PUBLISH_TIMEOUT);

		ConnectionFactory unavailable = mock(ConnectionFactory.class);
		when(unavailable.createConnection()).thenThrow(new IllegalStateException("offline"));
		assertThat(new RabbitPlaceEnrichmentPublisher(unavailable)
				.publish(this.request, Route.PRIMARY))
				.isEqualTo(PublishResult.PUBLISH_UNKNOWN);
	}

	@Test
	void absoluteDeadlineAlsoBoundsABlockedPublishBeforeConfirmWait() throws Exception {
		CountDownLatch publishEntered = new CountDownLatch(1);
		CountDownLatch releasePublish = new CountDownLatch(1);
		CountDownLatch cleanupEntered = new CountDownLatch(1);
		CountDownLatch releaseCleanup = new CountDownLatch(1);
		doAnswer(invocation -> {
			publishEntered.countDown();
			awaitIgnoringInterrupt(releasePublish);
			return null;
		}).when(this.channel).basicPublish(any(), any(), anyBoolean(), any(), any());
		doAnswer(invocation -> {
			cleanupEntered.countDown();
			awaitIgnoringInterrupt(releaseCleanup);
			return null;
		}).when(this.channel).abort();
		RabbitPlaceEnrichmentPublisher publisher = new RabbitPlaceEnrichmentPublisher(
				this.connections, new RabbitPlaceEnrichmentRequestEncoder(),
				Duration.ofMillis(50));
		long started = System.nanoTime();
		try {
			assertThat(publisher.publish(this.request, Route.PRIMARY))
					.isEqualTo(PublishResult.PUBLISH_TIMEOUT);
			assertThat(publishEntered.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(cleanupEntered.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(Duration.ofNanos(System.nanoTime() - started))
					.isLessThan(Duration.ofSeconds(1));
		}
		finally {
			releasePublish.countDown();
			releaseCleanup.countDown();
			publisher.close();
		}
		verify(this.channel, never()).waitForConfirms(anyLong());
	}

	@Test
	void timedOutConnectionAcquisitionCannotLatePublishAndReturnsItsLease() throws Exception {
		CountDownLatch acquisitionEntered = new CountDownLatch(1);
		CountDownLatch releaseAcquisition = new CountDownLatch(1);
		when(this.connections.createConnection()).thenAnswer(invocation -> {
			acquisitionEntered.countDown();
			awaitIgnoringInterrupt(releaseAcquisition);
			return this.connection;
		});
		RabbitPlaceEnrichmentPublisher publisher = new RabbitPlaceEnrichmentPublisher(
				this.connections, new RabbitPlaceEnrichmentRequestEncoder(),
				Duration.ofSeconds(2));
		CompletableFuture<PublishResult> result = CompletableFuture.supplyAsync(
				() -> publisher.publish(this.request, Route.PRIMARY));
		try {
			assertThat(acquisitionEntered.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(result.get(5, TimeUnit.SECONDS))
					.isEqualTo(PublishResult.PUBLISH_TIMEOUT);
			verifyNoInteractions(this.connection, this.channel);
		}
		finally {
			releaseAcquisition.countDown();
			publisher.close();
		}
		verify(this.connection).close();
		verify(this.connection, never()).createChannel(anyBoolean());
		verify(this.channel, never()).basicPublish(any(), any(), anyBoolean(), any(), any());
		verify(this.channel, never()).waitForConfirms(anyLong());
	}

	@Test
	void cancellationBeforePublishAdmissionCannotLatePublishAfterConfirmSetup() throws Exception {
		CountDownLatch setupEntered = new CountDownLatch(1);
		CountDownLatch releaseSetup = new CountDownLatch(1);
		doAnswer(invocation -> {
			setupEntered.countDown();
			awaitIgnoringInterrupt(releaseSetup);
			return null;
		}).when(this.channel).confirmSelect();
		RabbitPlaceEnrichmentPublisher publisher =
				new RabbitPlaceEnrichmentPublisher(this.connections);
		CompletableFuture<PublishResult> result = new CompletableFuture<>();
		Thread caller = Thread.startVirtualThread(
				() -> result.complete(publisher.publish(this.request, Route.PRIMARY)));
		try {
			assertThat(setupEntered.await(1, TimeUnit.SECONDS)).isTrue();
			caller.interrupt();
			assertThat(result.get(1, TimeUnit.SECONDS))
					.isEqualTo(PublishResult.PUBLISH_UNKNOWN);
		}
		finally {
			caller.interrupt();
			releaseSetup.countDown();
			caller.join(5_000);
			publisher.close();
		}
		verify(this.channel).abort();
		verify(this.connection).close();
		verify(this.channel, never()).basicPublish(any(), any(), anyBoolean(), any(), any());
		verify(this.channel, never()).waitForConfirms(anyLong());
	}

	@Test
	void lifecycleCloseBeforeDeadlineIsUnknownRatherThanTimeout() throws Exception {
		CountDownLatch publishEntered = new CountDownLatch(1);
		CountDownLatch releasePublish = new CountDownLatch(1);
		doAnswer(invocation -> {
			publishEntered.countDown();
			awaitIgnoringInterrupt(releasePublish);
			return null;
		}).when(this.channel).basicPublish(any(), any(), anyBoolean(), any(), any());
		RabbitPlaceEnrichmentPublisher publisher =
				new RabbitPlaceEnrichmentPublisher(this.connections);
		CompletableFuture<PublishResult> result = CompletableFuture.supplyAsync(
				() -> publisher.publish(this.request, Route.PRIMARY));
		assertThat(publishEntered.await(1, TimeUnit.SECONDS)).isTrue();

		CompletableFuture<Void> closing = CompletableFuture.runAsync(publisher::close);
		verify(this.channel, timeout(1_000)).abort();
		releasePublish.countDown();

		assertThat(result.get(1, TimeUnit.SECONDS))
				.isEqualTo(PublishResult.PUBLISH_UNKNOWN);
		closing.get(1, TimeUnit.SECONDS);
		verify(this.channel, never()).waitForConfirms(anyLong());
	}

	@Test
	void publisherPortRejectsNonCanonicalInputsAndKeepsClosedTelemetryReasons() {
		assertThatThrownBy(() -> new PublishRequest(JOB_ID, "", REQUESTED_AT))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PublishRequest(JOB_ID, "1".repeat(33), REQUESTED_AT))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PublishRequest(JOB_ID, "１", REQUESTED_AT))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PublishRequest(JOB_ID, "1",
				REQUESTED_AT.plusNanos(1)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(List.of(PublishResult.values()).stream()
				.map(PublishResult::telemetryReason).toList())
				.containsExactly("NONE", "PUBLISH_NACK", "PUBLISH_RETURNED",
						"PUBLISH_TIMEOUT", "PUBLISH_UNKNOWN");
	}

	@Test
	void readinessRequiresTheFeatureFlagBeforeTouchingRabbit() {
		var readiness = new RabbitPlaceEnrichmentTopologyReadiness(
				RabbitPlaceEnrichmentTopology.declarables(), this.connections, () -> false);

		assertThat(readiness.check().ready()).isFalse();
		assertThat(readiness.check().reason()).isEqualTo(Reason.RABBIT_NOT_READY);
		verifyNoInteractions(this.connections);
	}

	@Test
	void readinessRejectsHostileLocalTopologyBeforeFeatureOrBrokerProbes() {
		Declarables exact = RabbitPlaceEnrichmentTopology.declarables();
		List<Declarable> hostile = new ArrayList<>(exact.getDeclarables());
		hostile.removeIf(value -> value instanceof Queue queue
				&& RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE.equals(queue.getName()));
		AtomicReference<Boolean> featureCalled = new AtomicReference<>(false);
		var readiness = new RabbitPlaceEnrichmentTopologyReadiness(
				new Declarables(hostile), this.connections, () -> {
					featureCalled.set(true);
					return true;
				});

		assertThat(readiness.check().reason()).isEqualTo(Reason.TOPOLOGY_NOT_READY);
		assertThat(featureCalled).hasValue(false);
		verifyNoInteractions(this.connections);
	}

	@Test
	void readinessReassertsEveryExactBrokerResourceOnlyAfterFlagPasses() throws Exception {
		var readiness = new RabbitPlaceEnrichmentTopologyReadiness(
				RabbitPlaceEnrichmentTopology.declarables(), this.connections, () -> true);

		assertThat(readiness.check().ready()).isTrue();
		verify(this.channel).exchangeDeclarePassive(RabbitPlaceEnrichmentTopology.EXCHANGE);
		for (Queue queue : RabbitPlaceEnrichmentTopology.declarables()
				.getDeclarablesByType(Queue.class)) {
			verify(this.channel).queueDeclarePassive(queue.getName());
			verify(this.channel).queueDeclare(queue.getName(), queue.isDurable(),
					queue.isExclusive(), queue.isAutoDelete(), queue.getArguments());
		}
		for (Binding binding : RabbitPlaceEnrichmentTopology.declarables()
				.getDeclarablesByType(Binding.class)) {
			verify(this.channel).queueBind(binding.getDestination(), binding.getExchange(),
					binding.getRoutingKey(), Map.of());
		}
	}

	private void resetBroker() {
		this.connections = mock(ConnectionFactory.class);
		this.connection = mock(Connection.class);
		this.channel = mock(Channel.class);
		when(this.connections.createConnection()).thenReturn(this.connection);
		when(this.connection.createChannel(false)).thenReturn(this.channel);
	}

	private static void awaitIgnoringInterrupt(CountDownLatch latch) {
		boolean interrupted = false;
		while (true) {
			try {
				latch.await();
				break;
			}
			catch (InterruptedException failure) {
				interrupted = true;
			}
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}

    @Test void retryProducerExplicitlyTransfersTheConsumerParentIntoTheVirtualThread() throws Exception {
        String parent="00-0123456789abcdef0123456789abcdef-0123456789abcdef-01", child="00-0123456789abcdef0123456789abcdef-aaaaaaaaaaaaaaaa-01";
        var callerContext=new ThreadLocal<String>();callerContext.set(parent);
        var seen=new AtomicReference<String>();var closed=new CompletableFuture<Void>();
        var traces=new com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext(){
            public String capture(){return callerContext.get();}
            public Scope producer(String value){seen.set(value);assertThat(callerContext.get()).isNull();return new Scope(){
                public String traceparent(){return child;}
                public void close(){closed.complete(null);}
            };}
        };
        when(channel.waitForConfirms(anyLong())).thenReturn(true);
        try(var publisher=new RabbitPlaceEnrichmentPublisher(connections,traces)){
            assertThat(publisher.publish(request,Route.RETRY_60_SECONDS)).isEqualTo(PublishResult.CONFIRMED);
        }finally{callerContext.remove();}
        closed.get(1,TimeUnit.SECONDS);assertThat(seen).hasValue(parent);
        var properties=ArgumentCaptor.forClass(AMQP.BasicProperties.class);var body=ArgumentCaptor.forClass(byte[].class);
        verify(channel).basicPublish(eq(RabbitPlaceEnrichmentTopology.EXCHANGE),eq(RabbitPlaceEnrichmentTopology.RETRY_ROUTE),eq(true),properties.capture(),body.capture());
        assertThat(properties.getValue().getHeaders()).containsExactlyEntriesOf(Map.of("traceparent",child));
        assertThat(new String(body.getValue(),StandardCharsets.UTF_8)).doesNotContain("traceparent",parent,child);
    }
}
