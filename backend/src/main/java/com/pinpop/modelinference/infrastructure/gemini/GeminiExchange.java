package com.pinpop.modelinference.infrastructure.gemini;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;

import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransportFailureReason;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Performs at most one bounded Gemini exchange for a request and classifies every
 * transport-level failure. It never retries, never falls back and never interprets the provider
 * envelope; the caller supplies the request body and reads the delivered one.
 *
 * <p>The response body is bounded by the smaller of the profile's declared output cap and the
 * protocol ceiling, so a profile that declares a small cap is enforced rather than advisory.
 * The bound applies to the whole provider envelope, not to the model text alone, so a profile
 * that must accept the largest allowed response declares the ceiling itself.
 */
public final class GeminiExchange {

	private final GeminiHttpTransport transport;

	private final Logger logger;

	public GeminiExchange(GeminiHttpTransport transport) {
		this(transport, LoggerFactory.getLogger(GeminiExchange.class));
	}

	GeminiExchange(GeminiHttpTransport transport, Logger logger) {
		this.transport = Objects.requireNonNull(transport, "transport");
		this.logger = Objects.requireNonNull(logger, "logger");
	}

	public GeminiExchangeOutcome send(ModelTransportRequest request, byte[] requestBody) {
		return send(request, requestBody, new GeminiCostObservation(
				com.pinpop.modelinference.application.port.out.ProviderUsageObserver.noop(), request.modelId()));
	}

	GeminiExchangeOutcome send(ModelTransportRequest request, byte[] requestBody, GeminiCostObservation observation) {
		Objects.requireNonNull(request, "request");
		Objects.requireNonNull(requestBody, "requestBody");
		ModelProviderSnapshot snapshot = request.snapshot();
		URI endpoint = endpoint(snapshot.baseUri(), request.modelId());
		if (endpoint == null) {
			/*
			 * A destination or model this adapter cannot address is a configuration fault, so
			 * it fails closed as a typed result rather than escaping as an exception. It is
			 * decided before cancellation because a deterministic fault must stay visible even
			 * when the caller happened to cancel the same request.
			 */
			observe(Stage.DISPATCH, Outcome.REJECTED, ModelTransportFailureReason.MISCONFIGURED, 0, 0);
			return rejected(ModelTransportFailureReason.MISCONFIGURED, null, false);
		}
		if (request.cancellation().getAsBoolean() || Thread.currentThread().isInterrupted()) {
			observe(Stage.DISPATCH, Outcome.REJECTED, ModelTransportFailureReason.CANCELLED, 0, 0);
			return rejected(ModelTransportFailureReason.CANCELLED, null, false);
		}
		try {
			HttpRequest httpRequest = HttpRequest.newBuilder(endpoint)
				.timeout(effectiveTimeout(request.remainingBudget(), request.recoveryPolicy() == ModelTransportRequest.RecoveryPolicy.NAVER_SOURCE_RECOVERY
                        ? Duration.ofSeconds(45) : snapshot.requestTimeout()))
				.header("Accept", "application/json")
				.header("Content-Type", "application/json")
				.header("x-goog-api-key", snapshot.credential())
				.POST(HttpRequest.BodyPublishers.ofByteArray(requestBody))
				.build();
			Duration dispatchBudget = request.beforeDispatch().get();
            httpRequest = HttpRequest.newBuilder(httpRequest, (name, value) -> true)
                    .timeout(effectiveTimeout(dispatchBudget, httpRequest.timeout().orElseThrow())).build();
            observe(Stage.DISPATCH, Outcome.STARTED, null, 0, requestBody.length);
			observation.dispatched();
			GeminiBoundedResponse response = observedSend(
					httpRequest,
					Math.min(request.maxOutputBytes(), GeminiProtocol.RESPONSE_BODY_CAP_BYTES), request.dispatchStarted(), request.route());
			observation.outcome(response.isSuccess() ? "success" : "http_error");
			GeminiExchangeOutcome outcome = response.isSuccess()
					? new GeminiExchangeOutcome.Delivered(response)
					: completedStatusRejection(response.statusCode());
			ModelTransportFailureReason reason = outcome instanceof GeminiExchangeOutcome.Rejected rejection
					? rejection.failure().reason() : null;
			if (request.diagnosticId() != null) {
				GeminiErrorDiagnostics.RequestShape shape = GeminiErrorDiagnostics.shape(request);
				GeminiErrorDiagnostics.ErrorClassification error = response.isSuccess() ? null
						: GeminiErrorDiagnostics.classify(response.body());
				observeDiagnostic(response.isSuccess() ? Outcome.SUCCEEDED : Outcome.REJECTED,
						reason, response.statusCode(), response.body().length,
						request.diagnosticId(), shape, error);
			}
			else {
				observe(Stage.HTTP, response.isSuccess() ? Outcome.SUCCEEDED : Outcome.REJECTED,
						reason, response.statusCode(), response.body().length);
			}
            if (response.statusCode() == 429 && request.route() != null)
                observeRateLimit(request.route(), response);
			return outcome;
		}
		catch (GeminiResponseTooLargeException exception) {
			observation.outcome("invalid_response");
			return observedFailure(
					ModelTransportFailureReason.RESPONSE_TOO_LARGE, "PROVIDER_RESPONSE_TOO_LARGE", false);
		}
		catch (HttpTimeoutException exception) {
			observation.outcome("timeout");
			return observedFailure(ModelTransportFailureReason.TIMED_OUT, "GEMINI_TIMED_OUT", true);
		}
		catch (InterruptedException exception) {
			observation.outcome("cancelled");
			/*
			 * The request was already dispatched, so this is an aborted call rather than the
			 * pre-dispatch cancellation above. It keeps the legacy timeout classification.
			 */
			Thread.currentThread().interrupt();
			return observedFailure(ModelTransportFailureReason.TIMED_OUT, "GEMINI_TIMED_OUT", true);
		}
		catch (GeminiProtocolException exception) {
			observation.outcome("invalid_response");
			return observedFailure(
					ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE", false);
		}
		catch (IOException exception) {
			return observedFailure(
					ModelTransportFailureReason.TRANSPORT_FAILED, "UPSTREAM_UNAVAILABLE", true);
		}
	}

	private GeminiBoundedResponse observedSend(HttpRequest request, int capBytes, Runnable dispatchStarted,
            com.pinpop.providerconcurrency.application.port.in.ProviderRoute route)
			throws IOException, InterruptedException, GeminiResponseTooLargeException, GeminiProtocolException {
		long started = System.nanoTime();
		String outcome = "unknown";
        var received=new java.util.concurrent.atomic.AtomicReference<GeminiHttpTransport.ResponseHeaders>();
        boolean completed=false;
		try {
			try { dispatchStarted.run(); } catch (RuntimeException ignored) { /* Timing cannot change a physical call. */ }
            GeminiBoundedResponse response = this.transport.sendObserved(request, capBytes, received::set);
            completed=true;
			outcome = response.isSuccess() ? "succeeded" : response.statusCode() == 429 ? "rate_limited" : "failed";
			return response;
		} catch (HttpTimeoutException timeout) {
			outcome = "timed_out";
			throw timeout;
		} finally {
            var headers=received.get();
            if(!completed&&headers!=null&&headers.statusCode()==429&&route!=null)
                observeRateLimit(route,new GeminiBoundedResponse(429,new byte[0],headers.retryAfterSeconds()));
			try {
				io.micrometer.core.instrument.Metrics.timer("pinpop.provider.http", "provider", "gemini",
						"operation", "generate", "outcome", outcome)
						.record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
			} catch (RuntimeException ignored) { /* Metrics never change transport outcomes. */ }
		}
	}

	private static URI endpoint(URI baseUri, String modelId) {
		URI allowedBaseUri = GeminiProtocol.allowedBaseUri(baseUri);
		if (allowedBaseUri == null || !GeminiProtocol.isModelId(modelId)) {
			return null;
		}
		return URI.create(allowedBaseUri + GeminiProtocol.endpointPath(modelId));
	}

    private static GeminiExchangeOutcome completedStatusRejection(int status) {
        var failure = ((GeminiExchangeOutcome.Rejected) statusRejection(status)).failure();
        return new GeminiExchangeOutcome.Rejected(new ModelTransportResult.Failed(failure.reason(),
                failure.providerReasonCode(), failure.retryable(), failure.tokenUsage(), ModelTransportResult.Completion.ENDED,
                status == 503 ? ModelTransportResult.RecoveryTrigger.COMPLETE_HTTP_503 : ModelTransportResult.RecoveryTrigger.NONE));
    }

	private static GeminiExchangeOutcome statusRejection(int statusCode) {
		if (statusCode == 429) {
			return rejected(ModelTransportFailureReason.RATE_LIMITED, "GEMINI_RATE_LIMITED", true);
		}
		if (statusCode == 408 || statusCode == 504) {
			return rejected(ModelTransportFailureReason.TIMED_OUT, "GEMINI_TIMED_OUT", true);
		}
		if (statusCode >= 500) {
			return rejected(
					ModelTransportFailureReason.TRANSPORT_FAILED, "UPSTREAM_UNAVAILABLE", true);
		}
		return rejected(
				ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE", false);
	}

	private static GeminiExchangeOutcome rejected(
			ModelTransportFailureReason reason, String providerReasonCode, boolean retryable) {
		return new GeminiExchangeOutcome.Rejected(new ModelTransportResult.Failed(
				reason, providerReasonCode, retryable, ModelTokenUsage.absent()));
	}

	private GeminiExchangeOutcome observedFailure(
			ModelTransportFailureReason reason, String providerReasonCode, boolean retryable) {
		observe(Stage.HTTP, Outcome.REJECTED, reason, 0, 0);
		return rejected(reason, providerReasonCode, retryable);
	}

	private void observe(Stage stage, Outcome outcome, ModelTransportFailureReason reason,
			int status, int bytes) {
		try {
			this.logger.info(
					"pipeline provider=GEMINI stage={} event=OBSERVED outcome={} reason={} http_status={} bytes={}",
					stage, outcome, reason, status >= 100 && status <= 599 ? status : 0,
					Math.max(0, Math.min(bytes, 2_097_152)));
		}
		catch (RuntimeException ignored) {
			// Logger failures never enter transport failure mapping or trigger another call.
		}
	}

    private enum UnknownHint { UNKNOWN }
    private void observeRateLimit(com.pinpop.providerconcurrency.application.port.in.ProviderRoute route,
            GeminiBoundedResponse response) {
        try {
            var limit = GeminiErrorDiagnostics.rateLimit(response.body(), response.retryAfterSeconds());
            this.logger.info("provider=GEMINI route={} stage=HTTP event=RATE_LIMITED http_status=429 provider_status={} quota={} retry_after_seconds={}",
                    route, limit.status(), limit.quota(), limit.retryAfterSeconds() == null ? UnknownHint.UNKNOWN : limit.retryAfterSeconds());
        } catch (RuntimeException ignored) {
            // Diagnostics cannot change the completed HTTP outcome.
        }
    }

	private void observeDiagnostic(Outcome outcome, ModelTransportFailureReason reason,
			int status, int bytes, String diagnosticId,
			GeminiErrorDiagnostics.RequestShape shape,
			GeminiErrorDiagnostics.ErrorClassification error) {
		try {
			String prefix = "pipeline provider=GEMINI stage=HTTP event=OBSERVED outcome={} reason={}"
					+ " http_status={} bytes={} diagnosticId={} inputTextUtf8Bytes={}"
					+ " systemInstructionUtf8Bytes={} schemaSourceUtf8Bytes={}"
					+ " schemaPropertyCount={} schemaRefCount={} schemaMaxDepth={}"
					+ " shapeCountsSaturated={}";
			int safeStatus = status >= 100 && status <= 599 ? status : 0;
			int safeBytes = Math.max(0, Math.min(bytes, 2_097_152));
			if (error == null) {
				this.logger.info(prefix,
						outcome, reason, safeStatus, safeBytes, diagnosticId,
						shape.inputTextUtf8Bytes(), shape.systemInstructionUtf8Bytes(),
						shape.schemaSourceUtf8Bytes(), shape.schemaPropertyCount(),
						shape.schemaRefCount(), shape.schemaMaxDepth(), shape.shapeCountsSaturated());
			}
			else {
				this.logger.info(prefix + " provider_error_status={} provider_error_field={} provider_error_parse={}",
						outcome, reason, safeStatus, safeBytes, diagnosticId,
						shape.inputTextUtf8Bytes(), shape.systemInstructionUtf8Bytes(),
						shape.schemaSourceUtf8Bytes(), shape.schemaPropertyCount(),
						shape.schemaRefCount(), shape.schemaMaxDepth(), shape.shapeCountsSaturated(),
						error.status(), error.field(), error.disposition());
			}
		}
		catch (RuntimeException ignored) {
			// Structured diagnostic logging must never change the provider result.
		}
	}

	private enum Stage { DISPATCH, HTTP }
	private enum Outcome { STARTED, SUCCEEDED, REJECTED }

	/** The call may never outlive the caller's remaining budget or the configured deadline. */
	private static Duration effectiveTimeout(Duration remainingBudget, Duration configuredTimeout) {
		return remainingBudget.compareTo(configuredTimeout) < 0 ? remainingBudget : configuredTimeout;
	}
}
