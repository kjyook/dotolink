package com.pinpop.extraction.application.service;

import static com.pinpop.extraction.application.service.ExtractionPreviewResponseFactory.notEvaluatedAccess;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.pinpop.extraction.application.port.in.CaptionAcquisitionHandoff;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionSession;
import com.pinpop.extraction.application.port.in.InputDescriptor;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.PreviewContract;
import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;

/**
 * Owns the shared acquisition admission path and transfers the process-global gate lease to an
 * exactly-once-close session. The existing v2 path supplies its already-pinned preflight context;
 * public acquisition-only callers use the same path after the extraction-owned Apify preflight.
 */
public final class CaptionAcquisitionWorkflow implements OpenCaptionAcquisitionUseCase {
	private static final long CANCELLATION_POLL_NANOS = Duration.ofMillis(10).toNanos();
	private static final long MINIMUM_PROVIDER_START_BUDGET_NANOS =
			Duration.ofSeconds(70).toNanos();
	private static final Duration CANCELLATION_DRAIN_BOUND = Duration.ofSeconds(25);

	private final CaptionAcquisitionPreflight preflight;
	private final ProviderConcurrencyCoordinator concurrency;
	private final CaptionAcquisition captionAcquisition;
	private final ExecutorService providerExecutor;
	private final LongSupplier nanoTime;
	private final long minimumProviderStartBudgetNanos;

	public CaptionAcquisitionWorkflow(
			CaptionAcquisitionPreflight preflight,
			ProviderConcurrencyCoordinator concurrency,
			CaptionAcquisition captionAcquisition,
			ExecutorService providerExecutor) {
		this(preflight, concurrency, captionAcquisition, providerExecutor, System::nanoTime);
	}

	CaptionAcquisitionWorkflow(
			CaptionAcquisitionPreflight preflight,
			ProviderConcurrencyCoordinator concurrency,
			CaptionAcquisition captionAcquisition,
			ExecutorService providerExecutor,
			LongSupplier nanoTime) {
		this(preflight, concurrency, captionAcquisition, providerExecutor, nanoTime,
				MINIMUM_PROVIDER_START_BUDGET_NANOS);
	}

	CaptionAcquisitionWorkflow(
			CaptionAcquisitionPreflight preflight,
			ProviderConcurrencyCoordinator concurrency,
			CaptionAcquisition captionAcquisition,
			ExecutorService providerExecutor,
			LongSupplier nanoTime,
			long minimumProviderStartBudgetNanos) {
		if (preflight == null || concurrency == null || captionAcquisition == null
				|| providerExecutor == null || nanoTime == null
				|| minimumProviderStartBudgetNanos < 0) {
			throw new IllegalArgumentException("caption acquisition workflow dependencies must be present");
		}
		this.preflight = preflight;
		this.concurrency = concurrency;
		this.captionAcquisition = captionAcquisition;
		this.providerExecutor = providerExecutor;
		this.nanoTime = nanoTime;
		this.minimumProviderStartBudgetNanos = minimumProviderStartBudgetNanos;
	}

	@Override
	public com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionPreflightResult
			preflight(com.pinpop.extraction.application.port.in.NormalizedInstagramUrl target) {
		if (target == null) {
			throw new IllegalArgumentException("caption readiness target must be present");
		}
		CaptionAcquisitionPreflight.Result readiness = this.preflight.evaluate();
		if (readiness instanceof CaptionAcquisitionPreflight.Ready) {
			return new com.pinpop.extraction.application.port.in
					.OpenCaptionAcquisitionPreflightResult.Ready();
		}
		CaptionAcquisitionPreflight.Rejected rejected =
				(CaptionAcquisitionPreflight.Rejected) readiness;
		return new com.pinpop.extraction.application.port.in
				.OpenCaptionAcquisitionPreflightResult.Rejected(
						ExtractionPortMapper.acquisition(rejected.acquisition()),
						ExtractionPortMapper.cleanup(rejected.cleanup()));
	}

	@Override
	public OpenCaptionAcquisitionResult open(OpenCaptionAcquisitionCommand command) {
		requireCommand(command);
		long waitStarted = this.nanoTime.getAsLong();
		long deadlineNanos = Math.min(
				command.admissionLease().deadlineNanos(),
				saturatedAdd(waitStarted,
						command.remainingRequestBudget().toNanos()));
		CaptionAcquisitionPreflight.Result readiness = this.preflight.evaluate();
		if (readiness instanceof CaptionAcquisitionPreflight.Rejected rejected) {
			return rejected(command, rejected.acquisition(), rejected.cleanup());
		}
		AtomicBoolean boundaryCancelled = new AtomicBoolean();
		OpenCaptionAcquisitionCommand boundedCommand = new OpenCaptionAcquisitionCommand(
				command.requestId(),
				command.target(),
				command.remainingRequestBudget(),
				() -> boundaryCancelled.get()
						|| command.cancellation().isCancelled()
						|| command.admissionLease().isCancellationRequested(),
				command.admissionLease(),
				command.profile());
		return awaitBounded(
				boundedCommand,
				((CaptionAcquisitionPreflight.Ready) readiness).context(),
				deadlineNanos,
				boundaryCancelled);
	}

	private OpenCaptionAcquisitionResult awaitBounded(
			OpenCaptionAcquisitionCommand command,
			CaptionAcquisition.Context context,
			long deadlineNanos,
			AtomicBoolean boundaryCancelled) {
		// A started run can consume the approved 50-second acquisition window and still owes
		// the approved 20-second cleanup window. Do not create a paid run unless both fit in the
		// request-local budget presented at this boundary.
		if (remainingNanos(deadlineNanos) < this.minimumProviderStartBudgetNanos) {
			boundaryCancelled.set(true);
			throw new CancellationException();
		}
		BoundedResultTransfer transfer = new BoundedResultTransfer();
		ProviderTaskTerminal terminal = new ProviderTaskTerminal();
		Future<OpenCaptionAcquisitionResult> providerTask = this.providerExecutor.submit(() -> {
			if (!terminal.start()) {
				throw new CancellationException();
			}
			try {
				OpenCaptionAcquisitionResult result = openPrepared(
						command, context, () -> { }, this.minimumProviderStartBudgetNanos);
				if (!transfer.publish(result)) {
					throw new CancellationException();
				}
				return result;
			}
			finally {
				terminal.finish();
			}
		});
		try {
			while (true) {
				if (command.cancellation().isCancelled()) {
					cancelAndDrain(providerTask, transfer, boundaryCancelled, terminal);
					throw new CancellationException();
				}
				long remainingNanos = remainingNanos(deadlineNanos);
				if (remainingNanos <= 0) {
					cancelAndDrain(providerTask, transfer, boundaryCancelled, terminal);
					throw new CancellationException();
				}
				try {
					OpenCaptionAcquisitionResult result = providerTask.get(
							Math.min(remainingNanos, CANCELLATION_POLL_NANOS),
							TimeUnit.NANOSECONDS);
					if (!transfer.claim(result)) {
						throw new CancellationException();
					}
					return result;
				}
				catch (TimeoutException ignored) {
					// Recheck the request-local cancellation signal and monotonic deadline.
				}
			}
		}
		catch (InterruptedException exception) {
			cancelAndDrain(providerTask, transfer, boundaryCancelled, terminal);
			Thread.currentThread().interrupt();
			throw new CancellationException();
		}
		catch (ExecutionException exception) {
			throw propagate(exception.getCause());
		}
	}

	OpenCaptionAcquisitionResult openPrepared(
			OpenCaptionAcquisitionCommand command,
			CaptionAcquisition.Context context) {
		return openPrepared(command, context, () -> { });
	}

	OpenCaptionAcquisitionResult openPrepared(
			OpenCaptionAcquisitionCommand command,
			CaptionAcquisition.Context context,
			Runnable beforeProviderStart) {
		return openPrepared(command, context, beforeProviderStart, 0L);
	}

	OpenCaptionAcquisitionResult openPrepared(
			OpenCaptionAcquisitionCommand command,
			CaptionAcquisition.Context context,
			Runnable beforeProviderStart,
			long minimumProviderStartBudgetNanos) {
		requireCommand(command);
		if (context == null || beforeProviderStart == null) {
			throw new IllegalArgumentException(
					"caption acquisition context and provider-start check must be present");
		}
		long waitStartedNanos = this.nanoTime.getAsLong();
		long deadlineNanos = Math.min(
				command.admissionLease().deadlineNanos(),
				saturatedAdd(waitStartedNanos,
						command.remainingRequestBudget().toNanos()));
		StageAdmissionResult admitted = this.concurrency.acquireStage(new StageAdmissionCommand(
				command.admissionLease(),
				ProviderStage.APIFY,
				deadlineNanos,
				command.cancellation()::isCancelled,
				waitStartedNanos));
		if (admitted instanceof StageAdmissionResult.Rejected) {
			throw new CancellationException();
		}

		var stageLease = ((StageAdmissionResult.Granted) admitted).lease();
		try (stageLease) {
			try {
				beforeProviderStart.run();
			}
			catch (CancellationException failure) {
				stageLease.complete("CANCELLED", "REQUEST_CANCELLED");
				throw failure;
			}
			catch (RuntimeException failure) {
				stageLease.complete("FAILED", "PROVIDER_TERMINAL");
				throw failure;
			}
			if (remainingNanos(deadlineNanos) < minimumProviderStartBudgetNanos) {
				stageLease.complete("TIMED_OUT", "REQUEST_DEADLINE_EXCEEDED");
				throw new CancellationException();
			}
			try {
				requireNotCancelled(command);
			}
			catch (CancellationException failure) {
				stageLease.complete("CANCELLED", "REQUEST_CANCELLED");
				throw failure;
			}
			stageLease.recordDispatch(1);
			CaptionAcquisitionResult acquired;
			try {
				var target = ExtractionPortMapper.target(command.target());
				acquired = command.profile()
						== com.pinpop.extraction.application.port.in.CaptionAcquisitionProfile.CAPTION_ONLY_V1
								? this.captionAcquisition.acquire(
										command.requestId(), target, context)
								: this.captionAcquisition.acquire(
										command.requestId(), target, context,
										ExtractionPortMapper.profile(command.profile()));
			}
			catch (Throwable failure) {
				this.concurrency.recordCleanupTerminal(
						command.admissionLease(), "FAILED", "CLEANUP_UNCONFIRMED");
				stageLease.complete("FAILED", "CLEANUP_UNCONFIRMED");
				throw failure;
			}
			this.concurrency.recordCleanupTerminal(
					command.admissionLease(),
					acquired.cleanup().status()
							== com.pinpop.extraction.application.port.out.CleanupStatus.FAILED
									? "FAILED" : "SUCCEEDED",
					cleanupReason(acquired));
			stageLease.complete(
					acquisitionStageOutcome(acquired),
					cleanupReason(acquired));
			requireNotCancelled(command);
			CaptionAcquisitionHandoff handoff = new CaptionAcquisitionHandoff(
					input(command),
					ExtractionPortMapper.access(acquired.access()),
					ExtractionPortMapper.document(acquired.document()),
					ExtractionPortMapper.acquisition(acquired.acquisition()),
					ExtractionPortMapper.cleanup(acquired.cleanup()),
					ExtractionPortMapper.sourcePreview(acquired.sourcePreview()));
			return new OpenCaptionAcquisitionResult.Open(new CompletedCaptionAcquisitionSession(handoff));
		}
	}

	private static String acquisitionStageOutcome(CaptionAcquisitionResult acquired) {
		if (acquired.cleanup().status()
				== com.pinpop.extraction.application.port.out.CleanupStatus.FAILED) {
			return "FAILED";
		}
		return switch (acquired.acquisition().status()) {
			case SUCCEEDED -> "SUCCEEDED";
			case TIMED_OUT -> "TIMED_OUT";
			case RATE_LIMITED -> "RATE_LIMITED";
			default -> "FAILED";
		};
	}

	private static String cleanupReason(CaptionAcquisitionResult acquired) {
		if (acquired.cleanup().status()
				!= com.pinpop.extraction.application.port.out.CleanupStatus.FAILED) {
			return "PROVIDER_TERMINAL";
		}
		return "PROVIDER_CLEANUP_UNCONFIRMED".equals(acquired.cleanup().reasonCode())
				? "CLEANUP_UNCONFIRMED" : "CLEANUP_FAILED";
	}

	private static OpenCaptionAcquisitionResult.Rejected rejected(
			OpenCaptionAcquisitionCommand command,
			com.pinpop.extraction.application.port.out.AcquisitionOutcome acquisition,
			com.pinpop.extraction.application.port.out.CleanupOutcome cleanup) {
		return new OpenCaptionAcquisitionResult.Rejected(
				input(command),
				notEvaluatedAccess(),
				null,
				ExtractionPortMapper.acquisition(acquisition),
				ExtractionPortMapper.cleanup(cleanup));
	}

	private static InputDescriptor input(OpenCaptionAcquisitionCommand command) {
		return new InputDescriptor(
				PreviewContract.INPUT_PLATFORM,
				command.target().normalizedUrl(),
				command.target().inputRouteKind());
	}

	private static void requireCommand(OpenCaptionAcquisitionCommand command) {
		if (command == null) {
			throw new IllegalArgumentException("command must be present");
		}
		requireNotCancelled(command);
	}

	private static void requireNotCancelled(OpenCaptionAcquisitionCommand command) {
		if (command.cancellation().isCancelled()
				|| command.admissionLease().isCancellationRequested()
				|| Thread.currentThread().isInterrupted()) {
			throw new CancellationException();
		}
	}

	private long remainingNanos(long deadlineNanos) {
		return deadlineNanos - this.nanoTime.getAsLong();
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException ignored) {
			return Long.MAX_VALUE;
		}
	}

	private static void cancelAndDrain(
			Future<?> providerTask,
			BoundedResultTransfer transfer,
			AtomicBoolean boundaryCancelled,
			ProviderTaskTerminal terminal) {
		boundaryCancelled.set(true);
		transfer.cancel();
		providerTask.cancel(true);
		terminal.cancelBeforeStart();
		terminal.await(
				CANCELLATION_DRAIN_BOUND,
				"cancelled caption acquisition did not drain within cleanup bound");
	}

	private static RuntimeException propagate(Throwable cause) {
		if (cause instanceof RuntimeException runtimeException) {
			return runtimeException;
		}
		if (cause instanceof Error error) {
			throw error;
		}
		return new IllegalStateException("caption acquisition failed without a runtime cause");
	}

	private static void closeIfOpen(OpenCaptionAcquisitionResult result) {
		if (result instanceof OpenCaptionAcquisitionResult.Open open) {
			open.session().close();
		}
	}

	private static final class BoundedResultTransfer {

		private boolean cancelled;
		private OpenCaptionAcquisitionResult published;

		private synchronized boolean publish(OpenCaptionAcquisitionResult result) {
			if (this.cancelled) {
				closeIfOpen(result);
				return false;
			}
			this.published = result;
			return true;
		}

		private synchronized boolean claim(OpenCaptionAcquisitionResult result) {
			if (this.cancelled || this.published != result) {
				closeIfOpen(result);
				return false;
			}
			this.published = null;
			return true;
		}

		private synchronized void cancel() {
			this.cancelled = true;
			closeIfOpen(this.published);
			this.published = null;
		}
	}

	private static final class CompletedCaptionAcquisitionSession
			implements CaptionAcquisitionSession {

		private final CaptionAcquisitionHandoff result;
		private final AtomicBoolean closed = new AtomicBoolean();

		private CompletedCaptionAcquisitionSession(CaptionAcquisitionHandoff result) {
			this.result = result;
		}

		@Override
		public CaptionAcquisitionHandoff result() {
			return this.result;
		}

		@Override
		public void close() {
			this.closed.compareAndSet(false, true);
		}

		@Override
		public String toString() {
			return "CaptionAcquisitionSession[result=<redacted>, closed="
					+ this.closed.get() + "]";
		}
	}
}
