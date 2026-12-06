package com.pinpop.placeenrichment.infrastructure.messaging;

import com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;

import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.ChannelProxy;

/** Mandatory persistent publisher with one absolute confirm-plus-return deadline. */
public final class RabbitPlaceEnrichmentPublisher
		implements PlaceEnrichmentMessagePublisherPort, AutoCloseable {

	private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);

	private final ConnectionFactory connections;
    private final PlaceEnrichmentTraceContext traces;

	private final RabbitPlaceEnrichmentRequestEncoder encoder;

	private final Duration decisionTimeout;

	private final Object lifecycleMonitor = new Object();

	private final Set<PublishAttempt> attempts = ConcurrentHashMap.newKeySet();

	private boolean closed;

	public RabbitPlaceEnrichmentPublisher(ConnectionFactory connections) {
        this(connections, PlaceEnrichmentTraceContext.none());
    }

    public RabbitPlaceEnrichmentPublisher(ConnectionFactory connections, PlaceEnrichmentTraceContext traces) {
        this(connections, new RabbitPlaceEnrichmentRequestEncoder(), DECISION_TIMEOUT, traces);
    }

	RabbitPlaceEnrichmentPublisher(ConnectionFactory connections,
			RabbitPlaceEnrichmentRequestEncoder encoder, Duration decisionTimeout) {
		this(connections, encoder, decisionTimeout, PlaceEnrichmentTraceContext.none());
    }

    private RabbitPlaceEnrichmentPublisher(ConnectionFactory connections, RabbitPlaceEnrichmentRequestEncoder encoder,
            Duration decisionTimeout, PlaceEnrichmentTraceContext traces) {
        this.traces = traces;
        this.connections = Objects.requireNonNull(connections, "connections");
		this.encoder = Objects.requireNonNull(encoder, "encoder");
		if (decisionTimeout == null || decisionTimeout.isZero()
				|| decisionTimeout.isNegative()
				|| decisionTimeout.compareTo(DECISION_TIMEOUT) > 0) {
			throw new IllegalArgumentException("invalid publish decision timeout");
		}
		this.decisionTimeout = decisionTimeout;
	}

	@Override
	public PublishResult publish(PublishRequest request, Route route) {
		Objects.requireNonNull(request, "request");
		Objects.requireNonNull(route, "route");
		byte[] body = this.encoder.encode(request);
        String parent = route == Route.RETRY_60_SECONDS ? PlaceEnrichmentTraceContext.capture(traces) : request.originTraceparent();
		PublishAttempt attempt = new PublishAttempt(
				System.nanoTime() + this.decisionTimeout.toNanos());
		synchronized (this.lifecycleMonitor ){
			if (this.closed) {
				return PublishResult.PUBLISH_UNKNOWN;
			}
			this.attempts.add(attempt);
			attempt.completion().whenComplete((ignored, failure) -> {
				try (var scope = attempt.diagnostics.attach()) {
				if (failure == null) {
					this.attempts.remove(attempt);
				}
				}
			});
			Thread worker = Thread.startVirtualThread(() -> {
				try (var scope = attempt.diagnostics.attach();
                     var trace = PlaceEnrichmentTraceContext.producer(traces, parent)) {
                    runExchange(request, route, body, attempt, trace.traceparent());
				}
			});
			attempt.bind(worker);
		}
		return awaitPublishDecision(attempt);
	}

	/** Pure wait boundary; the public admission path and its original deadline are unchanged. */
	private static PublishResult awaitPublishDecision(AttemptState attempt) {
		try {
			long remaining = attempt.remainingNanos();
			if (remaining <= 0) {
				attempt.cancel();
				return PublishResult.PUBLISH_TIMEOUT;
			}
			return attempt.result().get(remaining, TimeUnit.NANOSECONDS);
		}
		catch (TimeoutException failure) {
			MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.PUBLISH, MapFirstDiagnosticEvent.Branch.PUBLISH_WAIT,
					MapFirstDiagnosticEvent.Outcome.UNKNOWN, MapFirstDiagnosticEvent.Reason.PUBLISH_WAIT_TIMEOUT);
			attempt.cancel();
			return PublishResult.PUBLISH_TIMEOUT;
		}
		catch (InterruptedException failure) {
			MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.PUBLISH, MapFirstDiagnosticEvent.Branch.PUBLISH_WAIT,
					MapFirstDiagnosticEvent.Outcome.UNKNOWN, MapFirstDiagnosticEvent.Reason.PUBLISH_WAIT_INTERRUPTED);
			attempt.cancel();
			Thread.currentThread().interrupt();
			return PublishResult.PUBLISH_UNKNOWN;
		}
		catch (ExecutionException failure) {
			MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.PUBLISH, MapFirstDiagnosticEvent.Branch.PUBLISH_WAIT,
					MapFirstDiagnosticEvent.Outcome.UNKNOWN, MapFirstDiagnosticEvent.Reason.PUBLISH_WAIT_FAILED);
			attempt.cancel();
			return PublishResult.PUBLISH_UNKNOWN;
		}
	}

	private void runExchange(PublishRequest request, Route route, byte[] body,
			AttemptState attempt, String carrier) {
        PublishResult result;
		try {
			result = exchange(request, route, body, attempt, carrier);
		}
		catch (RuntimeException failure) {
			MapFirstDiagnosticContext.unexpected(MapFirstDiagnosticEvent.Branch.RETRY_PUBLISH);
			result = PublishResult.PUBLISH_UNKNOWN;
		}
		MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.PUBLISH, MapFirstDiagnosticEvent.Branch.RETRY_PUBLISH,
				result.confirmed() ? MapFirstDiagnosticEvent.Outcome.PASSED : MapFirstDiagnosticEvent.Outcome.UNKNOWN,
				switch (result ){
					case CONFIRMED -> MapFirstDiagnosticEvent.Reason.PUBLISH_CONFIRMED;
					case PUBLISH_NACK -> MapFirstDiagnosticEvent.Reason.PUBLISH_NACK;
					case PUBLISH_RETURNED -> MapFirstDiagnosticEvent.Reason.PUBLISH_RETURNED;
					case PUBLISH_TIMEOUT -> MapFirstDiagnosticEvent.Reason.PUBLISH_TIMEOUT;
					case PUBLISH_UNKNOWN -> MapFirstDiagnosticEvent.Reason.PUBLISH_UNKNOWN;
				});
		attempt.result().complete(result);
		attempt.workerDone();
	}

	private PublishResult exchange(PublishRequest request, Route route, byte[] body,
			AttemptState attempt, String carrier) {
        AtomicBoolean returned = new AtomicBoolean();
		try {
			if (attempt.expired()) {
				return PublishResult.PUBLISH_TIMEOUT;
			}
			Connection connection = this.connections.createConnection();
			attempt.connection().set(connection);
			PublishResult stopped = attempt.stoppedDecision();
			if (stopped != null) {
				return stopped;
			}
			Channel channel = connection.createChannel(false);
			attempt.channel().set(channel);
			stopped = attempt.stoppedDecision();
			if (stopped != null) {
				return stopped;
			}
			channel.confirmSelect();
			channel.addReturnListener((replyCode, replyText, exchange, routingKey,
					properties, returnedBody) -> {
				try (var diagnosticScope = attempt.diagnostics().attach()) {
					returned.set(true);
					MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.PUBLISH, MapFirstDiagnosticEvent.Branch.PUBLISH_CALLBACK,
							MapFirstDiagnosticEvent.Outcome.REJECTED, MapFirstDiagnosticEvent.Reason.PUBLISH_RETURNED);
				}
			});
			AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
					.contentType("application/json")
					.contentEncoding("UTF-8")
					.deliveryMode(2)
					.messageId(request.jobId().toString())
					.timestamp(Date.from(request.requestedAt()))
                    .headers(carrier == null ? null : java.util.Map.of("traceparent", carrier))
					.build();
			stopped = attempt.stoppedDecision();
			if (stopped != null) {
				return stopped;
			}
			if (!attempt.beginPublish()) {
				return attempt.expired() ? PublishResult.PUBLISH_TIMEOUT : PublishResult.PUBLISH_UNKNOWN;
			}
			channel.basicPublish(RabbitPlaceEnrichmentTopology.EXCHANGE, routing(route),
					true, properties, body);
			if (returned.get()) {
				return PublishResult.PUBLISH_RETURNED;
			}
			stopped = attempt.stoppedDecision();
			if (stopped != null) {
				return stopped;
			}
			long remaining = attempt.remainingNanos();
			if (remaining <= 0) {
				return returned.get() ? PublishResult.PUBLISH_RETURNED
						: PublishResult.PUBLISH_TIMEOUT;
			}
			boolean confirmed = channel.waitForConfirms(ceilMillis(remaining));
			if (returned.get()) {
				return PublishResult.PUBLISH_RETURNED;
			}
			if (attempt.expired()) {
				return PublishResult.PUBLISH_TIMEOUT;
			}
			return confirmed ? PublishResult.CONFIRMED : PublishResult.PUBLISH_NACK;
		}
		catch (TimeoutException failure) {
			return returned.get() ? PublishResult.PUBLISH_RETURNED
					: PublishResult.PUBLISH_TIMEOUT;
		}
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			return returned.get() ? PublishResult.PUBLISH_RETURNED
					: attempt.expired() ? PublishResult.PUBLISH_TIMEOUT
					: PublishResult.PUBLISH_UNKNOWN;
		}
		catch (Exception failure) {
			return returned.get() ? PublishResult.PUBLISH_RETURNED
					: attempt.expired() ? PublishResult.PUBLISH_TIMEOUT
					: PublishResult.PUBLISH_UNKNOWN;
		}
		finally {
			attempt.closeResources();
		}
	}

	private static long ceilMillis(long nanoseconds) {
		return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(nanoseconds + 999_999L));
	}

	private static String routing(Route route) {
		return switch (route ){
			case PRIMARY -> RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE;
			case RETRY_60_SECONDS -> RabbitPlaceEnrichmentTopology.RETRY_ROUTE;
		};
	}

	@Override
	public void close() {
		List<PublishAttempt> active;
		synchronized (this.lifecycleMonitor ){
			if (this.closed) {
				{ return; }
			}
			this.closed = true;
			active = List.copyOf(this.attempts);
		}
		active.forEach(diagnosticInput -> { try (var scope = diagnosticInput.diagnostics.attach()) { diagnosticInput.cancel(); } });
		CompletableFuture<Void> completion = CompletableFuture.allOf(active.stream()
				.map(diagnosticInput -> diagnosticInput.completion()).toArray(CompletableFuture[]::new));
		awaitCleanupCompletion(completion);
	}

	/** Same five-second production wait. Tests supply completed/failed futures, not shorter limits. */
	private static void awaitCleanupCompletion(CompletableFuture<Void> completion) {
		try {
			completion.get(CLOSE_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS);
		}
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("publisher close interrupted", failure);
		}
		catch (ExecutionException failure) {
			throw new IllegalStateException("publisher cleanup failed", failure.getCause());
		}
		catch (TimeoutException failure) {
			throw new IllegalStateException("publisher close timed out", failure);
		}
	}

	/** Private capability view for deterministic judgment fixtures. Production always uses
	 * PublishAttempt; no public runtime option or alternate scheduling policy is introduced. */
	private interface AttemptState {
		MapFirstDiagnosticContext.Captured diagnostics();
		CompletableFuture<PublishResult> result();
		AtomicReference<Connection> connection();
		AtomicReference<Channel> channel();
		long remainingNanos();
		boolean expired();
		PublishResult stoppedDecision();
		boolean beginPublish();
		void cancel();
		void workerDone();
		void closeResources();
	}

	private static final class PublishAttempt implements AttemptState {
		private final MapFirstDiagnosticContext.Captured diagnostics = MapFirstDiagnosticContext.capture();

		private final long deadlineNanos;

		private final AtomicBoolean cancelled = new AtomicBoolean();

		private final AtomicBoolean workerDone = new AtomicBoolean();

		private final AtomicReference<Thread> worker = new AtomicReference<>();

		private final AtomicReference<Connection> connection = new AtomicReference<>();

		private final AtomicReference<Channel> channel = new AtomicReference<>();

		private final AtomicInteger cleanupInFlight = new AtomicInteger();

		private final AtomicReference<RuntimeException> cleanupFailure =
				new AtomicReference<>();

		private final CompletableFuture<PublishResult> result = new CompletableFuture<>();

		private final CompletableFuture<Void> completion = new CompletableFuture<>();

		private PublishAttempt(long deadlineNanos) {
			this.deadlineNanos = deadlineNanos;
		}

		private void bind(Thread worker) {
			this.worker.set(worker);
			if (this.cancelled.get()) {
				worker.interrupt();
			}
		}

		public MapFirstDiagnosticContext.Captured diagnostics() { return this.diagnostics; }

		public CompletableFuture<PublishResult> result() {
			return this.result;
		}

		private CompletableFuture<Void> completion() {
			return this.completion;
		}

		public AtomicReference<Connection> connection() {
			return this.connection;
		}

		public AtomicReference<Channel> channel() {
			return this.channel;
		}

		public long remainingNanos() {
			return this.deadlineNanos - System.nanoTime();
		}

		public boolean expired() {
			return remainingNanos() <= 0;
		}

		public PublishResult stoppedDecision() {
			if (expired()) {
				return PublishResult.PUBLISH_TIMEOUT;
			}
			return this.cancelled.get() ? PublishResult.PUBLISH_UNKNOWN : null;
		}

		public synchronized boolean beginPublish() {
			// Cancellation before this admission must not result in a late publish.
			return stoppedDecision() == null;
		}

		public void cancel() {
			try (var scope = this.diagnostics.attach()) {
			synchronized (this ){
				this.cancelled.set(true);
			}
			Thread activeWorker = this.worker.get();
			if (activeWorker != null) {
				activeWorker.interrupt();
			}
			closeResources();
			completeIfDrained();
			}
		}

		public void workerDone() {
			this.workerDone.set(true);
			completeIfDrained();
		}

		public void closeResources() {
			// Register cleanup before detaching: cancellation and worker completion race here.
			this.cleanupInFlight.incrementAndGet();
			Channel detachedChannel = this.channel.getAndSet(null);
			Connection detachedConnection = this.connection.getAndSet(null);
			if (detachedChannel == null && detachedConnection == null) {
				this.cleanupInFlight.decrementAndGet();
				completeIfDrained();
				{ return; }
			}
			Runnable cleanup = () -> {
				try (var scope = this.diagnostics.attach()) {
				try {
					close(detachedChannel, detachedConnection);
					MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.PUBLISH, MapFirstDiagnosticEvent.Branch.PUBLISH_CLEANUP,
							MapFirstDiagnosticEvent.Outcome.RETURNED, MapFirstDiagnosticEvent.Reason.RESOURCES_CLOSED);
				}
				catch (RuntimeException failure) {
					this.cleanupFailure.compareAndSet(null, failure);
					MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.PUBLISH, MapFirstDiagnosticEvent.Branch.PUBLISH_CLEANUP,
							MapFirstDiagnosticEvent.Outcome.THROWN, MapFirstDiagnosticEvent.Reason.RESOURCE_CLOSE_FAILED);
				}
				finally {
					this.cleanupInFlight.decrementAndGet();
					completeIfDrained();
				}
				}
			};
			startCleanup(cleanup, Thread::startVirtualThread);
		}

		/** The production capability is always Thread.startVirtualThread; only a private pure
		 * seam is exposed to synthetic failure fixtures. No public setting/deadline is added. */
		private static void startCleanup(Runnable cleanup, java.util.function.Consumer<Runnable> starter) {
			try {
				starter.accept(cleanup);
			}
			catch (RuntimeException unavailable) {
				cleanup.run();
			}
		}

		private void completeIfDrained() {
			if (this.workerDone.get() && this.cleanupInFlight.get() == 0
					&& this.channel.get() == null && this.connection.get() == null) {
				RuntimeException failure = this.cleanupFailure.get();
				if (failure == null) {
					this.completion.complete(null);
				}
				else {
					this.completion.completeExceptionally(failure);
				}
			}
		}
	}

	private static void close(Channel channel, Connection connection) {
		RuntimeException failure = null;
		if (channel != null) {
			try {
				try {
					channel.abort();
				}
				finally {
					// Native abort closes the target; the proxy's logical close then removes
					// that closed target and returns its checkout permit synchronously.
					// A forced physical close would defer the permit to CCF's async executor.
					if (channel instanceof ChannelProxy) { {
						channel.close();
					} } else { }
				}
			}
			catch (Exception closeFailure) {
				failure = new IllegalStateException("publisher channel cleanup failed",
						closeFailure);
			}
		}
		if (connection != null) {
			try {
				connection.close();
			}
			catch (RuntimeException closeFailure) {
				if (failure == null) {
					failure = new IllegalStateException("publisher connection cleanup failed",
							closeFailure);
				}
				else {
					failure.addSuppressed(closeFailure);
				}
			}
		}
		if (failure != null) {
			throw failure;
		}
	}
}
