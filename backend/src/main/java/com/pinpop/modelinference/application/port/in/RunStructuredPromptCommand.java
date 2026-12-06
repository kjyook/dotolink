package com.pinpop.modelinference.application.port.in;

import java.time.Duration;
import java.util.Objects;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

/**
 * One structured prompt invocation. {@code session} must be the snapshot returned by the
 * readiness preflight for the same request, and {@code remainingBudget} is the caller's
 * remaining deadline for the provider phase.
 */
public record RunStructuredPromptCommand(
		String requestId,
		ModelInferenceSession session,
		StructuredPromptProfile profile,
		StructuredPromptInput input,
		Duration remainingBudget,
		CancellationSignal cancellation,
		AdmissionLease admissionLease,
		ModelOutputObserver outputObserver,
		String diagnosticId,
        RecoveryPolicy recoveryPolicy,
        OutputArrayLimit outputArrayLimit,
        ModelDispatchObserver dispatchObserver,
        java.util.function.BooleanSupplier dispatchAllowed,
        SharedPermitBudget sharedPermitBudget) {

    public RunStructuredPromptCommand(String requestId, ModelInferenceSession session,
            StructuredPromptProfile profile, StructuredPromptInput input, Duration remainingBudget,
            CancellationSignal cancellation, AdmissionLease admissionLease, ModelOutputObserver outputObserver,
            String diagnosticId, RecoveryPolicy recoveryPolicy, OutputArrayLimit outputArrayLimit,
            ModelDispatchObserver dispatchObserver, java.util.function.BooleanSupplier dispatchAllowed) {
        this(requestId,session,profile,input,remainingBudget,cancellation,admissionLease,outputObserver,
            diagnosticId,recoveryPolicy,outputArrayLimit,dispatchObserver,dispatchAllowed,null);
    }

    public RunStructuredPromptCommand(String requestId, ModelInferenceSession session,
            StructuredPromptProfile profile, StructuredPromptInput input, Duration remainingBudget,
            CancellationSignal cancellation, AdmissionLease admissionLease, ModelOutputObserver outputObserver,
            String diagnosticId, RecoveryPolicy recoveryPolicy, OutputArrayLimit outputArrayLimit,
            ModelDispatchObserver dispatchObserver) {
        this(requestId, session, profile, input, remainingBudget, cancellation, admissionLease, outputObserver,
                diagnosticId, recoveryPolicy, outputArrayLimit, dispatchObserver, () -> true);
    }

    public RunStructuredPromptCommand(String requestId, ModelInferenceSession session,
            StructuredPromptProfile profile, StructuredPromptInput input, Duration remainingBudget,
            CancellationSignal cancellation, AdmissionLease admissionLease, ModelOutputObserver outputObserver,
            String diagnosticId, RecoveryPolicy recoveryPolicy, OutputArrayLimit outputArrayLimit) {
        this(requestId, session, profile, input, remainingBudget, cancellation, admissionLease, outputObserver,
                diagnosticId, recoveryPolicy, outputArrayLimit, ModelDispatchObserver.NONE);
    }

    public enum RecoveryPolicy { NONE, NAVER_SOURCE_RECOVERY }

    /** A caller-owned bound on one root-level array; no consumer semantics. */
    public record OutputArrayLimit(String propertyName, int maxItems) {
        public OutputArrayLimit {
            if (propertyName == null || !propertyName.matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                    || maxItems < 1 || maxItems > 1000)
                throw new IllegalArgumentException("invalid root array limit");
        }
    }


    public RunStructuredPromptCommand(String requestId, ModelInferenceSession session,
            StructuredPromptProfile profile, StructuredPromptInput input, Duration remainingBudget,
            CancellationSignal cancellation, AdmissionLease admissionLease,
            ModelOutputObserver outputObserver, String diagnosticId) {
        this(requestId, session, profile, input, remainingBudget, cancellation, admissionLease,
                outputObserver, diagnosticId, RecoveryPolicy.NONE, null);
    }

	public RunStructuredPromptCommand(String requestId, ModelInferenceSession session,
			StructuredPromptProfile profile, StructuredPromptInput input, Duration remainingBudget,
			CancellationSignal cancellation, AdmissionLease admissionLease,
			ModelOutputObserver outputObserver) {
		this(requestId, session, profile, input, remainingBudget, cancellation, admissionLease,
				outputObserver, null);
	}

	public RunStructuredPromptCommand(String requestId, ModelInferenceSession session,
			StructuredPromptProfile profile, StructuredPromptInput input, Duration remainingBudget,
			CancellationSignal cancellation, AdmissionLease admissionLease) {
		this(requestId, session, profile, input, remainingBudget, cancellation, admissionLease,
				ModelOutputObserver.NONE, null);
	}

	public static final Duration MAX_REMAINING_BUDGET = Duration.ofSeconds(60);

	public RunStructuredPromptCommand {
		if (requestId == null || requestId.isBlank()) {
			throw new IllegalArgumentException("requestId must not be blank");
		}
		Objects.requireNonNull(session, "session");
		Objects.requireNonNull(outputObserver, "outputObserver");
        Objects.requireNonNull(dispatchObserver, "dispatchObserver");
        Objects.requireNonNull(dispatchAllowed, "dispatchAllowed");
        if(sharedPermitBudget!=null&&(recoveryPolicy!=RecoveryPolicy.NONE
                ||admissionLease.route()!=com.pinpop.providerconcurrency.application.port.in.ProviderRoute.PLACE_ENRICHMENT
                ||remainingBudget.compareTo(Duration.ofSeconds(30))>0))
            throw new IllegalArgumentException("shared permit budget requires a single enrichment call of at most 30 seconds");
		if (diagnosticId != null && !diagnosticId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
			throw new IllegalArgumentException("diagnosticId must be a server UUID");
		}
		Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(recoveryPolicy, "recoveryPolicy");
        if ((recoveryPolicy == RecoveryPolicy.NONE) != (outputArrayLimit == null))
            throw new IllegalArgumentException("recovery policy and output limit must agree");
        if (recoveryPolicy != RecoveryPolicy.NONE && !"gemini-place-collection-context-v3".equals(profile.profileVersion()))
            throw new IllegalArgumentException("source recovery requires the source-v3 profile");
		Objects.requireNonNull(input, "input");
		Objects.requireNonNull(remainingBudget, "remainingBudget");
		Objects.requireNonNull(cancellation, "cancellation");
		Objects.requireNonNull(admissionLease, "admissionLease");
		if (!admissionLease.isActive()) {
			throw new IllegalArgumentException("admissionLease must be active");
		}
		if (remainingBudget.isNegative() || remainingBudget.isZero()
				|| remainingBudget.compareTo(MAX_REMAINING_BUDGET) > 0) {
			throw new IllegalArgumentException(
					"remainingBudget must be positive and at most " + MAX_REMAINING_BUDGET);
		}
	}
}
