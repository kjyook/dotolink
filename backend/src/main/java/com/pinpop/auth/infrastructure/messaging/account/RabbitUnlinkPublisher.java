package com.pinpop.auth.infrastructure.messaging.account;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.domain.account.UnlinkEvent;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;

import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.ChannelProxy;

/** Persistent mandatory publisher that succeeds only after an ack and no return. */
public final class RabbitUnlinkPublisher implements PublishUnlinkEventPort, AutoCloseable {

	private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);

	private final ConnectionFactory connections;

	private final RabbitUnlinkEventCodec codec;

	private final ExecutorService executor;

	private final ExecutorService cleanupExecutor;

	private final Duration closeTimeout;

	private final Object lifecycleMonitor = new Object();

	private final Set<PublishAttempt> attempts = ConcurrentHashMap.newKeySet();

	private Lifecycle lifecycle = Lifecycle.OPEN;

	private CompletableFuture<Void> closeCompletion = CompletableFuture.completedFuture(null);

	public RabbitUnlinkPublisher(ConnectionFactory connections, RabbitUnlinkEventCodec codec) {
		this(connections, codec, virtualExecutor("pinpop-auth-unlink-publish-"),
				virtualExecutor("pinpop-auth-unlink-cleanup-"));
	}

	RabbitUnlinkPublisher(ConnectionFactory connections, RabbitUnlinkEventCodec codec,
			ExecutorService executor) {
		this(connections, codec, executor,
				virtualExecutor("pinpop-auth-unlink-cleanup-"));
	}

	RabbitUnlinkPublisher(ConnectionFactory connections, RabbitUnlinkEventCodec codec,
			ExecutorService executor, ExecutorService cleanupExecutor) {
		this(connections, codec, executor, cleanupExecutor, CLOSE_TIMEOUT);
	}

	RabbitUnlinkPublisher(ConnectionFactory connections, RabbitUnlinkEventCodec codec,
			ExecutorService executor, ExecutorService cleanupExecutor, Duration closeTimeout) {
		this.connections = connections;
		this.codec = codec;
		this.executor = executor;
		this.cleanupExecutor = cleanupExecutor;
		if (closeTimeout == null || closeTimeout.isZero() || closeTimeout.isNegative()) {
			throw new IllegalArgumentException("invalid unlink publisher close timeout");
		}
		this.closeTimeout = closeTimeout;
	}

	@Override
	public boolean publishConfirmed(UnlinkEvent event, Route route, Duration timeout) {
		if (timeout == null || timeout.isZero() || timeout.isNegative()
				|| timeout.compareTo(Duration.ofMillis(750)) > 0) {
			throw new IllegalArgumentException("invalid unlink publish timeout");
		}
		PublishAttempt attempt = new PublishAttempt(System.nanoTime() + timeout.toNanos());
		Future<Boolean> exchange;
		synchronized (this.lifecycleMonitor) {
			if (this.lifecycle != Lifecycle.OPEN) {
				return false;
			}
			this.attempts.add(attempt);
			attempt.completion().whenComplete((ignored, failure) -> {
				if (failure == null) {
					this.attempts.remove(attempt);
				}
			});
			try {
				exchange = this.executor.submit(() -> runExchange(event, route, attempt));
				attempt.bind(exchange);
			}
			catch (RejectedExecutionException rejected) {
				attempt.cancelBeforeStart();
				return false;
			}
		}
		try {
			long remaining = attempt.remainingNanos();
			if (remaining <= 0) {
				attempt.cancel(exchange, this.cleanupExecutor);
				return false;
			}
			return exchange.get(remaining, TimeUnit.NANOSECONDS);
		}
		catch (InterruptedException failure) {
			attempt.cancel(exchange, this.cleanupExecutor);
			Thread.currentThread().interrupt();
			return false;
		}
		catch (Exception failure) {
			attempt.cancel(exchange, this.cleanupExecutor);
			return false;
		}
	}

	private boolean runExchange(UnlinkEvent event, Route route, PublishAttempt attempt) {
		if (!attempt.startWorker()) {
			return false;
		}
		try {
			return exchange(event, route, attempt);
		}
		finally {
			attempt.workerDone();
		}
	}

	private boolean exchange(UnlinkEvent event, Route route, PublishAttempt attempt) {
		AtomicBoolean returned = new AtomicBoolean();
		try {
			Connection connection = this.connections.createConnection();
			attempt.connection.set(connection);
			if (attempt.cancelled()) {
				return false;
			}
			Channel channel = connection.createChannel(false);
			attempt.channel.set(channel);
			if (attempt.cancelled()) {
				return false;
			}
			channel.confirmSelect();
			channel.addReturnListener((replyCode, replyText, exchange, routingKey,
					properties, body) -> returned.set(true));
			AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
					.contentType("application/json").contentEncoding("UTF-8")
					.deliveryMode(2).messageId(event.eventId().toString())
					.timestamp(Date.from(event.receivedAt())).build();
			byte[] body = this.codec.encode(event);
			if (!attempt.beginPublish()) {
				return false;
			}
			channel.basicPublish(RabbitUnlinkTopology.EXCHANGE, routing(route), true,
					properties, body);
			long remaining = attempt.remainingNanos();
			if (remaining <= 0) {
				return false;
			}
			boolean confirmed = channel.waitForConfirms(
					Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining)));
			return attempt.finishPublish(confirmed && !returned.get());
		}
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			return false;
		}
		catch (Exception failure) {
			return false;
		}
		finally {
			attempt.closeResources(this.cleanupExecutor);
		}
	}

	private static final class PublishAttempt {

		private enum WorkerState {
			WAITING,
			RUNNING,
			DONE,
			CANCELLED
		}

		private enum State {
			OPEN,
			PUBLISHING,
			CANCELLED_BEFORE_PUBLISH,
			CANCELLING_IN_FLIGHT,
			DONE
		}

		private final long deadlineNanos;

		private final AtomicReference<State> state = new AtomicReference<>(State.OPEN);

		private final AtomicReference<WorkerState> workerState =
				new AtomicReference<>(WorkerState.WAITING);

		private final AtomicReference<Future<?>> task = new AtomicReference<>();

		private final AtomicReference<Connection> connection = new AtomicReference<>();

		private final AtomicReference<Channel> channel = new AtomicReference<>();

		private final AtomicInteger cleanupInFlight = new AtomicInteger();

		private final AtomicReference<RuntimeException> cleanupFailure =
				new AtomicReference<>();

		private final CompletableFuture<Void> completion = new CompletableFuture<>();

		private PublishAttempt(long deadlineNanos) {
			this.deadlineNanos = deadlineNanos;
		}

		private CompletableFuture<Void> completion() {
			return this.completion;
		}

		private void bind(Future<?> task) {
			this.task.set(task);
		}

		private boolean startWorker() {
			return this.workerState.compareAndSet(WorkerState.WAITING, WorkerState.RUNNING);
		}

		private void workerDone() {
			this.workerState.set(WorkerState.DONE);
			completeIfDrained();
		}

		private boolean cancelled() {
			State current = this.state.get();
			return current == State.CANCELLED_BEFORE_PUBLISH
					|| current == State.CANCELLING_IN_FLIGHT;
		}

		private boolean beginPublish() {
			if (remainingNanos() <= 0) {
				this.state.compareAndSet(State.OPEN, State.CANCELLED_BEFORE_PUBLISH);
				return false;
			}
			if (!this.state.compareAndSet(State.OPEN, State.PUBLISHING)) {
				return false;
			}
			if (remainingNanos() <= 0) {
				this.state.compareAndSet(State.PUBLISHING,
						State.CANCELLED_BEFORE_PUBLISH);
				return false;
			}
			return this.state.get() == State.PUBLISHING;
		}

		private boolean finishPublish(boolean successful) {
			if (!successful || remainingNanos() <= 0) {
				this.state.compareAndSet(State.PUBLISHING, State.DONE);
				return false;
			}
			return this.state.compareAndSet(State.PUBLISHING, State.DONE);
		}

		private long remainingNanos() {
			return this.deadlineNanos - System.nanoTime();
		}

		private void cancel(Future<?> task, ExecutorService cleanupExecutor) {
			bind(task);
			cancel(cleanupExecutor);
		}

		private void cancel(ExecutorService cleanupExecutor) {
			this.state.getAndUpdate(current -> switch (current) {
				case OPEN -> State.CANCELLED_BEFORE_PUBLISH;
				case PUBLISHING -> State.CANCELLING_IN_FLIGHT;
				default -> current;
			});
			Future<?> currentTask = this.task.get();
			if (currentTask != null) {
				currentTask.cancel(true);
			}
			this.workerState.compareAndSet(WorkerState.WAITING, WorkerState.CANCELLED);
			closeResources(cleanupExecutor);
			completeIfDrained();
		}

		private void cancelBeforeStart() {
			this.state.set(State.CANCELLED_BEFORE_PUBLISH);
			this.workerState.compareAndSet(WorkerState.WAITING, WorkerState.CANCELLED);
			completeIfDrained();
		}

		private void closeResources(ExecutorService cleanupExecutor) {
			this.cleanupInFlight.incrementAndGet();
			Channel detachedChannel = this.channel.getAndSet(null);
			Connection detachedConnection = this.connection.getAndSet(null);
			if (detachedChannel == null && detachedConnection == null) {
				this.cleanupInFlight.decrementAndGet();
				completeIfDrained();
				return;
			}
			Runnable cleanup = () -> {
				try {
					close(detachedChannel, detachedConnection);
				}
				catch (RuntimeException failure) {
					recordCleanupFailure(failure);
				}
				finally {
					this.cleanupInFlight.decrementAndGet();
					completeIfDrained();
				}
			};
			try {
				cleanupExecutor.execute(cleanup);
			}
			catch (RuntimeException rejected) {
				try {
					Thread.startVirtualThread(cleanup);
				}
				catch (RuntimeException unavailable) {
					cleanup.run();
				}
			}
		}

		private void recordCleanupFailure(RuntimeException failure) {
			RuntimeException existing = this.cleanupFailure.get();
			if (existing == null && this.cleanupFailure.compareAndSet(null, failure)) {
				return;
			}
			existing = this.cleanupFailure.get();
			if (existing != null && existing != failure) {
				existing.addSuppressed(failure);
			}
		}

		private void completeIfDrained() {
			WorkerState worker = this.workerState.get();
			if ((worker == WorkerState.DONE || worker == WorkerState.CANCELLED)
					&& this.cleanupInFlight.get() == 0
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
					// The closed target makes CCF's logical proxy close synchronously remove
					// the lease. Forced physical close defers permit return asynchronously.
					if (channel instanceof ChannelProxy) {
						channel.close();
					}
				}
			}
			catch (Exception closeFailure) {
				failure = new IllegalStateException("unlink publisher channel cleanup failed",
						closeFailure);
			}
		}
		if (connection != null) {
			try {
				connection.close();
			}
			catch (RuntimeException closeFailure) {
				if (failure == null) {
					failure = new IllegalStateException(
							"unlink publisher connection cleanup failed", closeFailure);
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

	@Override
	public void close() {
		CloseRun run = beginClose();
		if (!run.owner()) {
			awaitClose(run.completion());
			return;
		}
		try {
			long deadlineNanos = System.nanoTime() + this.closeTimeout.toNanos();
			List<PublishAttempt> active = List.copyOf(this.attempts);
			active.forEach(attempt -> attempt.cancel(this.cleanupExecutor));
			this.executor.shutdownNow();
			awaitTermination(this.executor, deadlineNanos, "publish executor");
			awaitAttempts(active, deadlineNanos);
			this.cleanupExecutor.shutdown();
			awaitTermination(this.cleanupExecutor, deadlineNanos, "cleanup executor");
			completeClose(run.completion());
		}
		catch (RuntimeException failure) {
			failClose(run.completion(), failure);
			throw failure;
		}
	}

	private CloseRun beginClose() {
		synchronized (this.lifecycleMonitor) {
			if (this.lifecycle == Lifecycle.CLOSED) {
				return new CloseRun(false, CompletableFuture.completedFuture(null));
			}
			if (this.lifecycle == Lifecycle.CLOSING) {
				return new CloseRun(false, this.closeCompletion);
			}
			this.lifecycle = Lifecycle.CLOSING;
			this.closeCompletion = new CompletableFuture<>();
			return new CloseRun(true, this.closeCompletion);
		}
	}

	private void completeClose(CompletableFuture<Void> completion) {
		synchronized (this.lifecycleMonitor) {
			this.lifecycle = Lifecycle.CLOSED;
		}
		completion.complete(null);
	}

	private void failClose(CompletableFuture<Void> completion, RuntimeException failure) {
		synchronized (this.lifecycleMonitor) {
			this.lifecycle = Lifecycle.FAILED;
		}
		completion.completeExceptionally(failure);
	}

	private void awaitClose(CompletableFuture<Void> completion) {
		try {
			completion.get(this.closeTimeout.toNanos(), TimeUnit.NANOSECONDS);
		}
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("unlink publisher close interrupted", failure);
		}
		catch (ExecutionException failure) {
			Throwable cause = failure.getCause();
			if (cause instanceof RuntimeException runtime) {
				throw runtime;
			}
			throw new IllegalStateException("unlink publisher close failed", cause);
		}
		catch (TimeoutException failure) {
			throw new IllegalStateException("unlink publisher close timed out", failure);
		}
	}

	private static void awaitAttempts(List<PublishAttempt> active, long deadlineNanos) {
		CompletableFuture<Void> completion = CompletableFuture.allOf(active.stream()
				.map(PublishAttempt::completion).toArray(CompletableFuture[]::new));
		try {
			completion.get(remaining(deadlineNanos), TimeUnit.NANOSECONDS);
		}
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("unlink publisher cleanup interrupted", failure);
		}
		catch (ExecutionException failure) {
			throw new IllegalStateException("unlink publisher cleanup failed", failure.getCause());
		}
		catch (TimeoutException failure) {
			throw new IllegalStateException("unlink publisher cleanup timed out", failure);
		}
	}

	private static void awaitTermination(ExecutorService executor, long deadlineNanos,
			String label) {
		try {
			if (!executor.awaitTermination(remaining(deadlineNanos), TimeUnit.NANOSECONDS)) {
				throw new IllegalStateException("unlink publisher " + label + " did not stop");
			}
		}
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("unlink publisher " + label + " interrupted", failure);
		}
	}

	private static long remaining(long deadlineNanos) {
		long remaining = deadlineNanos - System.nanoTime();
		if (remaining <= 0) {
			throw new IllegalStateException("unlink publisher close timed out");
		}
		return remaining;
	}

	private enum Lifecycle {
		OPEN,
		CLOSING,
		CLOSED,
		FAILED
	}

	private record CloseRun(boolean owner, CompletableFuture<Void> completion) {
	}

	private static ExecutorService virtualExecutor(String namePrefix) {
		return Executors.newThreadPerTaskExecutor(
				Thread.ofVirtual().name(namePrefix, 0).factory());
	}

	private static String routing(Route route) {
		return switch (route) {
			case PRIMARY -> RabbitUnlinkTopology.PRIMARY;
			case RETRY_1M -> RabbitUnlinkTopology.RETRY_1M;
			case RETRY_5M -> RabbitUnlinkTopology.RETRY_5M;
			case RETRY_30M -> RabbitUnlinkTopology.RETRY_30M;
		};
	}
}
