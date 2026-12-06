package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import com.pinpop.extraction.infrastructure.diagnostics.ApifyAcquisitionDiagnostics;
import com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.util.function.LongSupplier;

import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.application.port.out.AccessDecision;
import com.pinpop.extraction.application.port.out.AccessDescriptor;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.application.port.out.SourceDocument;
import com.pinpop.extraction.application.port.out.SourcePreviewObservation;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import tools.jackson.databind.ObjectMapper;

/**
 * Single-run Apify adapter for the approved Instagram caption compatibility profile.
 *
 * <p>This class owns only the request lifecycle: validate the caller's inputs, run acquisition,
 * map any transport failure to a public outcome, and guarantee cleanup. The wire protocol, HTTP
 * perimeter, run parsing, dataset binding, cleanup and telemetry each live in their own type.
 *
 * <p>The central guarantee is that once a run identifier exists, cleanup runs exactly once — on
 * success, on failure, and after client cancellation. A cancellation observed while cleaning up is
 * deliberately absorbed so the deletions can finish, then restored before returning.
 */
public final class ApifyClient {

	public static final URI PRODUCTION_BASE_URI = ApifyProtocol.PRODUCTION_BASE_URI;

	private final ApifyAcquisitionDiagnostics diagnostics;
	private final ApifyHttp http;
	private final ObjectMapper objectMapper;
	private final DatasetBinder datasetBinder;
	private final ProviderObservationSink observationSink;
	private final ProviderUsageObserver usageObserver;
	private final com.pinpop.extraction.application.port.out.RemoteRunCapacity capacity;

	public ApifyClient(
			URI baseUri,
			ApifyHttpTransport transport,
			ObjectMapper objectMapper,
			Clock clock,
			LongSupplier nanoTime,
			ProviderObservationSink observationSink) {
        this(baseUri, transport, objectMapper, clock, nanoTime, observationSink,
                ProviderUsageObserver.noop(),
                com.pinpop.extraction.application.port.out.RemoteRunCapacity.uncoordinated());
    }

    public ApifyClient(URI baseUri, ApifyHttpTransport transport, ObjectMapper objectMapper,
            Clock clock, LongSupplier nanoTime, ProviderObservationSink observationSink,
            ProviderUsageObserver observer) {
        this(baseUri, transport, objectMapper, clock, nanoTime, observationSink, observer,
                com.pinpop.extraction.application.port.out.RemoteRunCapacity.uncoordinated());
    }

    public ApifyClient(URI baseUri, ApifyHttpTransport transport, ObjectMapper objectMapper,
            Clock clock, LongSupplier nanoTime, ProviderObservationSink observationSink,
            com.pinpop.extraction.application.port.out.RemoteRunCapacity capacity) {
        this(baseUri, transport, objectMapper, clock, nanoTime, observationSink,
                ProviderUsageObserver.noop(), capacity);
    }

    public ApifyClient(URI baseUri, ApifyHttpTransport transport, ObjectMapper objectMapper,
            Clock clock, LongSupplier nanoTime, ProviderObservationSink observationSink,
            ProviderUsageObserver observer,
            com.pinpop.extraction.application.port.out.RemoteRunCapacity capacity) {
        this(baseUri, transport, objectMapper, clock, nanoTime, observationSink, observer, capacity,
                ApifyAcquisitionDiagnostics.noop());
    }

    public ApifyClient(URI baseUri, ApifyHttpTransport transport, ObjectMapper objectMapper,
            Clock clock, LongSupplier nanoTime, ProviderObservationSink observationSink,
            ProviderUsageObserver observer,
            com.pinpop.extraction.application.port.out.RemoteRunCapacity capacity,
            ApifyAcquisitionDiagnostics diagnostics) {
        this.diagnostics = java.util.Objects.requireNonNull(diagnostics);
        this.capacity = java.util.Objects.requireNonNull(capacity);
        this.usageObserver = ProviderUsageObserver.safe(observer);
        this.http = new ApifyHttp(baseUri, transport, nanoTime, this.usageObserver);
		this.objectMapper = objectMapper;
		this.datasetBinder = new DatasetBinder(clock);
		this.observationSink = observationSink;
	}

	/**
	 * Acquires the caption document for one already-validated public Instagram URL.
	 *
	 * @param target must be the canonical validation result for its own normalized URL; an
	 * internally inconsistent target is rejected before any outbound call
	 */
	public ApifyAcquisitionResult acquire(
			String requestId,
			NormalizedInstagramUrl target,
			ApifyConfiguration configuration) {
		return acquire(requestId, target, configuration, CaptionAcquisitionProfile.CAPTION_ONLY_V1);
	}

	public ApifyAcquisitionResult acquire(
			String requestId,
			NormalizedInstagramUrl target,
			ApifyConfiguration configuration,
			CaptionAcquisitionProfile profile) {
		requireOpaqueRequestId(requestId);
		NormalizedInstagramUrl canonicalTarget = requireConsistentCanonicalTarget(target);
		if (configuration == null) {
			throw new IllegalArgumentException("configuration must be present");
		}
		if (profile == null) {
			throw new IllegalArgumentException("caption acquisition profile must be present");
		}

		RequestTelemetry telemetry = new RequestTelemetry(this.http.nowNanos(), this.http::nowNanos);
		AcquisitionStage acquisition = new AcquisitionStage(
				this.http,
				this.objectMapper,
				this.datasetBinder,
				canonicalTarget,
				configuration,
				profile,
				telemetry, this.capacity, requestId, this.diagnostics);

		AcquisitionOutcome outcome;
		SourceDocument document = null;
		SourcePreviewObservation sourcePreview = null;
		CleanupOutcome cleanup = ProviderOutcomes.cleanupNotApplicable();
		boolean restoreInterrupt = false;
        boolean cleanupEvaluated = false;

		try {
			AcquisitionStage.Result result = acquisition.execute();
			outcome = result.outcome();
            cleanupEvaluated = true;
			document = result.document();
			sourcePreview = result.sourcePreview();
			if (acquisition.currentRun() == null) {
				cleanup = result.cleanupWhenNoRun();
			}
		}
        catch (JdkApifyHttpTransport.BeforeSubmissionInterruptedException exception) {
            restoreInterrupt = true;
            cleanupEvaluated = true;
            outcome = ProviderOutcomes.timedOut();
            cleanup = ProviderOutcomes.cleanupNotApplicable();
        }
		catch (InterruptedException exception) {
			restoreInterrupt = true;
            cleanupEvaluated = true;
			outcome = failureOutcome(exception, acquisition);
			cleanup = cleanupWhenNoRun(acquisition, cleanup);
		}
		catch (IOException | ResponseTooLargeException | ApifyProtocolException exception) {
            cleanupEvaluated = true;
			outcome = failureOutcome(exception, acquisition);
			cleanup = cleanupWhenNoRun(acquisition, cleanup);
		}
		finally {
            try {
			RunSnapshot run = acquisition.currentRun();
			if (run != null) {
				// Clear any pending cancellation so the bounded cleanup calls are not aborted, then
				// restore it once every deletion has been attempted.
				restoreInterrupt |= Thread.interrupted();
                cleanupEvaluated = false;
				CleanupStage.Result cleanupResult = new CleanupStage(
						this.http, this.objectMapper, configuration, telemetry).execute(run);
				cleanup = cleanupResult.outcome();
                cleanupEvaluated = true;
				restoreInterrupt |= cleanupResult.interrupted();
			}
            acquisition.finishCapacity(cleanup.status() == com.pinpop.extraction.application.port.out.CleanupStatus.SUCCEEDED);
			if (restoreInterrupt) {
				Thread.currentThread().interrupt();
			}
            } finally {
                telemetry.emitDetails(this.observationSink, acquisition.currentRun() != null,
                        cleanupEvaluated ? cleanup : null);
            }
		}

		return finish(requestId, canonicalTarget, configuration, profile, outcome, cleanup,
				document, sourcePreview, telemetry);
	}

	private ApifyAcquisitionResult finish(
			String requestId,
			NormalizedInstagramUrl target,
			ApifyConfiguration configuration,
			CaptionAcquisitionProfile profile,
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup,
			SourceDocument document,
			SourcePreviewObservation sourcePreview,
			RequestTelemetry telemetry) {
		telemetry.settleUsage(this.usageObserver);
		AccessDescriptor access = new AccessDescriptor(
				document == null
						? AccessDecision.NOT_EVALUATED
						: AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
				PreviewContract.ACCESS_POLICY_VERSION);
		ApifyCallSummary calls = telemetry.callSummary();
		telemetry.emit(
				this.observationSink,
				requestId,
				target,
				configuration,
				acquisition,
				cleanup,
				this.http.nowNanos());
		ApifyAcquisitionResult result = new ApifyAcquisitionResult(
				acquisition, cleanup, access, document, sourcePreview, calls);
		if (document != null) {
			ApifyProtocol.requireCompatibleProvenance(document.provenance(), profile);
		}
		return result;
	}

	/**
	 * Maps a transport or protocol failure to a public acquisition outcome.
	 *
	 * <p>Without a run identifier the create request may still have been delivered, so the outcome
	 * is the non-retryable {@code APIFY_RUN_ID_UNKNOWN} rather than a retryable error: retrying
	 * would risk billing and orphaning a second run.
	 */
	private static AcquisitionOutcome failureOutcome(Exception exception, AcquisitionStage stage) {
		if (exception instanceof ResponseTooLargeException) {
			return ProviderOutcomes.failed("PROVIDER_RESPONSE_TOO_LARGE");
		}
		if (stage.currentRun() == null) {
			return ProviderOutcomes.failed("APIFY_RUN_ID_UNKNOWN");
		}
		if (exception instanceof ApifyProtocolException) {
			return ProviderOutcomes.failed("APIFY_RESULT_SHAPE_INVALID");
		}
		if (exception instanceof InterruptedException || exception instanceof HttpTimeoutException) {
			return ProviderOutcomes.timedOut();
		}
		if (exception instanceof UnclassifiedTransportException) {
			// Retryability is a claim about the upstream. An unattributable failure gives no
			// grounds for that claim, and a retry would bill another run regardless.
			return ProviderOutcomes.failed("INTERNAL_ERROR");
		}
		return ProviderOutcomes.upstreamUnavailable();
	}

	/** A run that may exist but cannot be addressed leaves cleanup unconfirmed, never skipped. */
	private static CleanupOutcome cleanupWhenNoRun(AcquisitionStage stage, CleanupOutcome current) {
		return stage.currentRun() == null
				? ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_UNCONFIRMED)
				: current;
	}

	private static void requireOpaqueRequestId(String requestId) {
		PreviewContract.requireWellFormedUnicode(requestId, "requestId");
		if (!PreviewContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException(
					"requestId must be opaque printable ASCII of 1..64 chars");
		}
	}

	/**
	 * Re-validates the target against its own normalized URL so a hand-built descriptor cannot
	 * smuggle a different host, route or shortcode into an outbound request.
	 */
	private static NormalizedInstagramUrl requireConsistentCanonicalTarget(
			NormalizedInstagramUrl target) {
		if (target == null
				|| !(InstagramUrlValidation.validate(target.normalizedUrl())
						instanceof InstagramUrlValidation.Valid valid)
				|| !valid.url().equals(target)) {
			throw new IllegalArgumentException(
					"target must be the internally consistent canonical URL validation result");
		}
		return target;
	}
}
