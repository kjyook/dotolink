package com.pinpop.placeresolution.application.port.out.context;

import java.time.Duration;

import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;
import java.util.Objects;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

/**
 * One collection-context extraction attempt over an already bounded caption.
 *
 * <p>The remaining budget is mandatory so no adapter can outlive the request deadline, and the
 * caption arrives bounded because acquisition owns that cap; this port neither trims nor re-reads
 * the source.
 */
public record CollectionContextExtractionCommand(
		String requestId,
		String boundedCaption,
		CollectionContextExtraction.Context context,
		Duration remainingRequestBudget,
		CancellationSignal cancellation,
		AdmissionLease admissionLease,
		PlaceExtractionDiagnostics.Capture diagnostics,
        SourceContextInvocationObserver invocationObserver,
        java.util.function.Consumer<java.util.OptionalInt> modelDispatchObserver) {

    public CollectionContextExtractionCommand(String requestId, String boundedCaption,
            CollectionContextExtraction.Context context, Duration remainingRequestBudget,
            CancellationSignal cancellation, AdmissionLease admissionLease,
            PlaceExtractionDiagnostics.Capture diagnostics, SourceContextInvocationObserver invocationObserver) {
        this(requestId, boundedCaption, context, remainingRequestBudget, cancellation, admissionLease,
                diagnostics, invocationObserver, observation -> { });
    }

    public CollectionContextExtractionCommand(String requestId, String boundedCaption,
            CollectionContextExtraction.Context context, Duration remainingRequestBudget,
            CancellationSignal cancellation, AdmissionLease admissionLease,
            PlaceExtractionDiagnostics.Capture diagnostics) {
        this(requestId, boundedCaption, context, remainingRequestBudget, cancellation, admissionLease,
                diagnostics, SourceContextInvocationObserver.NONE);
    }

	public CollectionContextExtractionCommand(String requestId, String boundedCaption,
			CollectionContextExtraction.Context context, Duration remainingRequestBudget,
			CancellationSignal cancellation, AdmissionLease admissionLease) {
		this(requestId, boundedCaption, context, remainingRequestBudget, cancellation, admissionLease,
				PlaceExtractionDiagnostics.Capture.NONE);
	}

	public CollectionContextExtractionCommand {
		if (requestId == null || !ContextContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException("requestId must be 1..64 printable ASCII characters");
		}
		ContextContract.requireWellFormedUnicode(boundedCaption, "boundedCaption");
		if (boundedCaption.isEmpty()) {
			throw new IllegalArgumentException("boundedCaption must be non-empty");
		}
		Objects.requireNonNull(context, "context");
		Objects.requireNonNull(diagnostics, "diagnostics");
        Objects.requireNonNull(invocationObserver, "invocationObserver");
        Objects.requireNonNull(modelDispatchObserver, "modelDispatchObserver");
		Objects.requireNonNull(remainingRequestBudget, "remainingRequestBudget");
		Objects.requireNonNull(cancellation, "cancellation");
		Objects.requireNonNull(admissionLease, "admissionLease");
		if (!admissionLease.isActive()) {
			throw new IllegalArgumentException("admissionLease must be active");
		}
		if (remainingRequestBudget.isZero() || remainingRequestBudget.isNegative()) {
			throw new IllegalArgumentException("remainingRequestBudget must be positive");
		}
	}

	/** The caption is the private payload R17 keeps out of every log. */
	@Override
	public String toString() {
		return "CollectionContextExtractionCommand[requestId=" + this.requestId
				+ ", boundedCaption=<redacted>"
				+ ", remainingRequestBudget=" + this.remainingRequestBudget + "]";
	}
}
