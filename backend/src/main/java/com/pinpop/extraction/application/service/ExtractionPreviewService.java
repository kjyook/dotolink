package com.pinpop.extraction.application.service;

import static com.pinpop.extraction.application.service.ExtractionPreviewResponseFactory.notEvaluatedAccess;
import static com.pinpop.extraction.application.service.ExtractionPreviewResponseFactory.notStarted;
import static com.pinpop.extraction.application.service.ExtractionPreviewResponseFactory.response;
import static com.pinpop.extraction.application.service.ExtractionPreviewResponseFactory.skipped;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.application.port.in.ExtractionPreviewUseCase;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.PlaceExtractionResult;
import com.pinpop.extraction.application.port.out.ProviderPreflight;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionHandoff;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionSession;
import com.pinpop.extraction.application.port.in.AcquisitionOutcome;
import com.pinpop.extraction.application.port.in.AcquisitionStatus;
import com.pinpop.extraction.application.port.in.CleanupOutcome;
import com.pinpop.extraction.application.port.in.CleanupStatus;
import com.pinpop.extraction.application.port.in.ExtractionOutcome;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.in.InputDescriptor;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.PreviewContract;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;

/**
 * Coordinates the approved preview use case. Transport decoding, provider configuration and
 * provider-specific result types stay outside this class.
 */
public final class ExtractionPreviewService implements ExtractionPreviewUseCase {
	private static final java.time.Duration CANCELLATION_DRAIN_BOUND =
			java.time.Duration.ofSeconds(25);

	private final ProviderPreflight preflight;
	private final CaptionAcquisitionWorkflow captionAcquisitionWorkflow;
	private final PlaceExtraction placeExtraction;
	private final ExecutorService providerExecutor;
	private final ProviderConcurrencyCoordinator concurrency;

	public ExtractionPreviewService(
			ProviderPreflight preflight,
			CaptionAcquisitionWorkflow captionAcquisitionWorkflow,
			PlaceExtraction placeExtraction,
			ExecutorService providerExecutor,
			ProviderConcurrencyCoordinator concurrency) {
		if (preflight == null || captionAcquisitionWorkflow == null
				|| placeExtraction == null || providerExecutor == null || concurrency == null) {
			throw new IllegalArgumentException("all preview service dependencies must be present");
		}
		this.preflight = preflight;
		this.captionAcquisitionWorkflow = captionAcquisitionWorkflow;
		this.placeExtraction = placeExtraction;
		this.providerExecutor = providerExecutor;
		this.concurrency = concurrency;
	}

	@Override
	public ExtractionPreviewResponse preview(
			String requestId,
			NormalizedInstagramUrl target,
			ExtractionRequestContext requestContext) {
		if (requestContext == null) {
			throw new IllegalArgumentException("request context must be present");
		}
		requestContext.requireActive();
		InputDescriptor input = new InputDescriptor(
				PreviewContract.INPUT_PLATFORM,
				target.normalizedUrl(),
				target.inputRouteKind());
		ProviderPreflightResult preflightResult = this.preflight.evaluate();
		if (preflightResult instanceof ProviderPreflightResult.Rejected rejected) {
			return response(
					requestId,
					input,
					notEvaluatedAccess(),
					null,
					ExtractionPortMapper.acquisition(rejected.acquisition()),
					ExtractionPortMapper.cleanup(rejected.cleanup()),
					ExtractionPortMapper.extraction(rejected.extraction()),
					List.of());
		}

		ProviderPreflightResult.Ready ready =
				(ProviderPreflightResult.Ready) preflightResult;
		long deadlineNanos = saturatedAdd(
				System.nanoTime(), requestContext.remainingBudget().toNanos());
		AdmissionResult admitted = this.concurrency.acquireRequest(new RequestAdmissionCommand(
				ProviderRoute.PREVIEW, deadlineNanos, requestContext::isCancelled));
		if (admitted instanceof AdmissionResult.Rejected rejected) {
			if (rejected.outcome() == AdmissionOutcome.QUEUE_FULL) {
				return busy(requestId, input);
			}
			requestContext.requireActive();
			throw new CancellationException();
		}
		try (var admission = ((AdmissionResult.Granted) admitted).lease()) {
			ProviderTaskTerminal providerTerminal = new ProviderTaskTerminal();
			Future<ExtractionPreviewResponse> providerPhase = this.providerExecutor.submit(
					() -> {
						if (!providerTerminal.start()) {
							throw new CancellationException();
						}
						try {
							return executeProviderPhase(
									requestId,
									target,
									ready,
									requestContext,
									admission);
						}
						finally {
							providerTerminal.finish();
						}
					});
			if (!requestContext.register(providerPhase)) {
				providerTerminal.cancelBeforeStart();
				awaitProviderTerminal(providerTerminal);
				this.concurrency.recordCancellationResidual(admission);
				throw new CancellationException();
			}
			try {
				return requestContext.await(providerPhase);
			}
			finally {
				requestContext.unregister(providerPhase);
				if (providerPhase.isCancelled() || requestContext.isCancelled()) {
					providerTerminal.cancelBeforeStart();
					awaitProviderTerminal(providerTerminal);
					this.concurrency.recordCancellationResidual(admission);
				}
			}
		}
	}

	private ExtractionPreviewResponse executeProviderPhase(
			String requestId,
			NormalizedInstagramUrl target,
			ProviderPreflightResult.Ready ready,
			ExtractionRequestContext requestContext,
			com.pinpop.providerconcurrency.application.port.in.AdmissionLease admission) {
		requestContext.requireActive();
		OpenCaptionAcquisitionResult opened = this.captionAcquisitionWorkflow.openPrepared(
				new OpenCaptionAcquisitionCommand(
						requestId,
						target,
						requestContext.remainingBudget(),
						requestContext::isCancelled,
						admission),
				ready.captionContext(),
				requestContext::requireProviderStartBudget);
		if (opened instanceof OpenCaptionAcquisitionResult.Rejected rejected) {
			return response(
					requestId,
					rejected.input(),
					rejected.access(),
					rejected.document(),
					rejected.acquisition(),
					rejected.cleanup(),
					notStarted(),
					List.of());
		}

		try (CaptionAcquisitionSession session =
				((OpenCaptionAcquisitionResult.Open) opened).session()) {
			CaptionAcquisitionHandoff acquired = session.result();
			requestContext.requireActive();
			if (acquired.cleanup().status()
					== com.pinpop.extraction.application.port.in.CleanupStatus.FAILED) {
				ExtractionOutcome extractionSkipped = skipped(acquired.cleanup().reasonCode());
				return response(
						requestId,
						acquired.input(),
						acquired.access(),
						acquired.document(),
						acquired.acquisition(),
						acquired.cleanup(),
						extractionSkipped,
						List.of());
			}
			if (!readyForExtraction(acquired)) {
				ExtractionOutcome extraction = acquired.acquisition().status()
								== com.pinpop.extraction.application.port.in.AcquisitionStatus.SUCCEEDED
						&& acquired.document() != null
						&& acquired.document().caption().status()
								== com.pinpop.extraction.application.port.in.CaptionStatus.OMITTED
								? skipped("CAPTION_NOT_FOUND")
								: notStarted();
				return response(
						requestId,
						acquired.input(),
						acquired.access(),
						acquired.document(),
						acquired.acquisition(),
						acquired.cleanup(),
						extraction,
						List.of());
			}

			PlaceExtractionResult extracted = this.placeExtraction.extract(
					requestId,
					ExtractionPortMapper.target(target).inputRouteKind(),
					acquired.document().caption().text(),
					ready.placeContext(),
					requestContext.remainingBudget(),
					admission);
			requestContext.requireActive();
			return response(
					requestId,
					acquired.input(),
					acquired.access(),
					acquired.document(),
					acquired.acquisition(),
					acquired.cleanup(),
					ExtractionPortMapper.extraction(extracted.extraction()),
					ExtractionPortMapper.places(extracted.places()));
		}
	}

	private static boolean readyForExtraction(CaptionAcquisitionHandoff acquired) {
		return acquired.acquisition().status()
					== com.pinpop.extraction.application.port.in.AcquisitionStatus.SUCCEEDED
				&& acquired.cleanup().status()
					== com.pinpop.extraction.application.port.in.CleanupStatus.SUCCEEDED
				&& acquired.document() != null
				&& acquired.document().caption().status()
					!= com.pinpop.extraction.application.port.in.CaptionStatus.OMITTED;
	}

	private static ExtractionPreviewResponse busy(String requestId, InputDescriptor input) {
		return response(
				requestId,
				input,
				notEvaluatedAccess(),
				null,
				new AcquisitionOutcome(
						AcquisitionStatus.BUSY, "CONCURRENCY_LIMITED", true, List.of()),
				new CleanupOutcome(CleanupStatus.NOT_APPLICABLE, null, false, List.of()),
				notStarted(),
				List.of());
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException ignored) {
			return Long.MAX_VALUE;
		}
	}

	private static void awaitProviderTerminal(ProviderTaskTerminal terminal) {
		terminal.await(
				CANCELLATION_DRAIN_BOUND,
				"cancelled preview provider task did not drain within cleanup bound");
	}
}
