package com.pinpop.auth.application.service.account;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort.Route;
import com.pinpop.auth.application.port.out.account.UnlinkTransactionBudgetPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.NewUnlinkFence;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.ReceiptStatus;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.ReceiptTimeClass;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.Source;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

/** API fast path and Worker replay path sharing one subject-first DB transaction. */
public final class UnlinkEventService
		implements AcceptUnlinkWebhookUseCase, ProcessUnlinkEventUseCase, AutoCloseable {

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthUnlinkPersistencePort unlink;

	private final AuthCryptoPort crypto;

	private final PublishUnlinkEventPort publisher;

	private final UnlinkTransactionBudgetPort budget;

	private final Clock clock;

	private final LongSupplier monotonicNanos;

	private final ExecutorService databaseExecutor;

	public UnlinkEventService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, PublishUnlinkEventPort publisher,
			UnlinkTransactionBudgetPort budget) {
		this(transactions, persistence, unlink, crypto, publisher, budget,
				Clock.systemUTC(), System::nanoTime, newDatabaseExecutor());
	}

	UnlinkEventService(AuthTransactionPort transactions, AuthPersistencePort persistence,
			AuthUnlinkPersistencePort unlink, AuthCryptoPort crypto,
			PublishUnlinkEventPort publisher, UnlinkTransactionBudgetPort budget,
			Clock clock, LongSupplier monotonicNanos) {
		this(transactions, persistence, unlink, crypto, publisher, budget, clock,
				monotonicNanos, newDatabaseExecutor());
	}

	UnlinkEventService(AuthTransactionPort transactions, AuthPersistencePort persistence,
			AuthUnlinkPersistencePort unlink, AuthCryptoPort crypto,
			PublishUnlinkEventPort publisher, UnlinkTransactionBudgetPort budget,
			Clock clock, LongSupplier monotonicNanos, ExecutorService databaseExecutor) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.unlink = unlink;
		this.crypto = crypto;
		this.publisher = publisher;
		this.budget = budget;
		this.clock = clock;
		this.monotonicNanos = monotonicNanos;
		this.databaseExecutor = databaseExecutor;
	}

	@Override
	public Receipt accept(CanonicalKakaoSubject subject, UnlinkReferrer referrer,
			long requestStartedNanos) {
		long started = requestStartedNanos;
		Instant receivedAt = this.clock.instant().truncatedTo(ChronoUnit.MICROS);
		UnlinkEvent event = new UnlinkEvent(UUID.randomUUID(), 0,
				this.crypto.subjectLookup(subject), receivedAt, referrer);
		boolean durable = databaseFastPath(event, started);
		if (!durable) {
			Duration remaining = remaining(started, 2_000, 750);
			durable = !remaining.isZero()
					&& this.publisher.publishConfirmed(event, Route.PRIMARY, remaining);
		}
		return new Receipt(durable);
	}

	private boolean databaseFastPath(UnlinkEvent event, long started) {
		Duration remaining = remaining(started, 1_250, 1_250);
		if (remaining.isZero()) {
			return false;
		}
		Future<Outcome> task = this.databaseExecutor.submit(
				() -> this.transactions.required(() -> processLive(event, started)));
		try {
			return task.get(remaining.toNanos(), TimeUnit.NANOSECONDS) == Outcome.COMMITTED;
		}
		catch (InterruptedException failure) {
			task.cancel(true);
			Thread.currentThread().interrupt();
			return false;
		}
		catch (ExecutionException | TimeoutException failure) {
			task.cancel(true);
			return false;
		}
	}

	@Override
	public Outcome process(UnlinkEvent event) {
		return this.transactions.required(() -> processWorker(event));
	}

	private Outcome processWorker(UnlinkEvent event) {
		var existing = this.unlink.findReceiptForUpdate(event.eventId());
		if (existing.isPresent()) {
			return matchesProcessedReceipt(existing.orElseThrow(), event)
					? Outcome.DUPLICATE : Outcome.TERMINAL_INVARIANT;
		}
		this.persistence.acquireSubjectLock(event.subjectLookup());
		var concurrent = this.unlink.findReceiptForUpdate(event.eventId());
		if (concurrent.isPresent()) {
			return matchesProcessedReceipt(concurrent.orElseThrow(), event)
					? Outcome.DUPLICATE : Outcome.TERMINAL_INVARIANT;
		}
		ReceiptTimeClass timeClass = this.unlink.classifyReceiptTime(event.receivedAt());
		if (timeClass == ReceiptTimeClass.FUTURE_RETRY) {
			return Outcome.FUTURE_RETRY;
		}
		if (timeClass == ReceiptTimeClass.STALE) {
			return Outcome.STALE_ACK;
		}
		return processLiveLocked(event);
	}

	private Outcome processLive(UnlinkEvent event, long started) {
		Duration remaining = remaining(started, 1_250, 1_250);
		if (remaining.isZero()) {
			throw new IllegalStateException("unlink DB hard deadline elapsed");
		}
		this.budget.apply(remaining);
		boolean locked = this.persistence.tryAcquireSubjectLock(event.subjectLookup());
		if (!locked) {
			return Outcome.FUTURE_RETRY;
		}
		var concurrent = this.unlink.findReceiptForUpdate(event.eventId());
		if (concurrent.isPresent()) {
			return matchesProcessedReceipt(concurrent.orElseThrow(), event)
					? Outcome.DUPLICATE : Outcome.TERMINAL_INVARIANT;
		}
		return processLiveLocked(event);
	}

	private static boolean matchesProcessedReceipt(
			AuthUnlinkPersistencePort.UnlinkReceipt receipt, UnlinkEvent event) {
		if (receipt.eventId() == null || !receipt.eventId().equals(event.eventId())
				|| receipt.source() != Source.WEBHOOK
				|| receipt.status() != ReceiptStatus.PROCESSED
				|| receipt.receivedAt() == null
				|| !receipt.receivedAt().equals(event.receivedAt())
				|| receipt.processedAt() == null) {
			return false;
		}
		boolean activeOrdering = event.subjectLookup().equals(receipt.subjectLookup())
				&& receipt.fenceOrder() != null && receipt.fenceOrder() > 0
				&& receipt.fenceExpiresAt() != null;
		boolean cleanedReceipt = receipt.subjectLookup() == null
				&& receipt.fenceOrder() == null && receipt.fenceExpiresAt() == null;
		return activeOrdering || cleanedReceipt;
	}

	private Outcome processLiveLocked(UnlinkEvent event) {
		Instant now = this.persistence.databaseNow();
		long order = this.unlink.nextSecurityOrder();
		if (!this.unlink.insertUnlinkFence(new NewUnlinkFence(event.eventId(), Source.WEBHOOK,
				toPersistence(event.referrer()), event.subjectLookup(), order,
				event.receivedAt(), now, false))
				|| !this.unlink.markReceiptProcessing(event.eventId())) {
			throw new IllegalStateException("unlink receipt claim failed");
		}
		this.persistence.terminalizeTemporaryState(event.subjectLookup(), order, now);
		this.unlink.hardDeleteAccountForSubject(event.subjectLookup());
		if (!this.unlink.completeReceipt(event.eventId(), now)) {
			throw new IllegalStateException("unlink receipt completion failed");
		}
		return Outcome.COMMITTED;
	}

	private static AuthUnlinkPersistencePort.Referrer toPersistence(UnlinkReferrer referrer) {
		return AuthUnlinkPersistencePort.Referrer.valueOf(referrer.name());
	}

	private Duration remaining(long started, long deadlineMillis, long phaseCapMillis) {
		long elapsed = TimeUnit.NANOSECONDS.toMillis(this.monotonicNanos.getAsLong() - started);
		long remaining = Math.min(phaseCapMillis, deadlineMillis - elapsed);
		return remaining <= 0 ? Duration.ZERO : Duration.ofMillis(remaining);
	}

	private static ExecutorService newDatabaseExecutor() {
		return Executors.newThreadPerTaskExecutor(
				Thread.ofVirtual().name("pinpop-auth-unlink-db-", 0).factory());
	}

	@Override
	public void close() {
		this.databaseExecutor.shutdownNow();
	}
}
