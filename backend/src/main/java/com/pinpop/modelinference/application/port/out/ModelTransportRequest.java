package com.pinpop.modelinference.application.port.out;

import java.time.Duration;


import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * One provider invocation request. The application supplies the already-validated prompt
 * material together with the snapshot its readiness preflight approved; both stay inside this
 * capability and never reach a consuming feature.
 */
public record ModelTransportRequest(
		ModelProviderSnapshot snapshot,
		String modelId,
		String systemInstruction,
		String responseSchemaJson,
		String inputText,
		int maxOutputBytes,
		Duration remainingBudget,
		BooleanSupplier cancellation,
		java.util.function.BiConsumer<String, String> outputObserver,
		String diagnosticId,
        RecoveryPolicy recoveryPolicy,
        OutputArrayLimit outputArrayLimit,
        java.util.function.Supplier<Duration> beforeDispatch,
        String acceptanceSchemaJson,
        Runnable dispatchStarted,
        com.pinpop.providerconcurrency.application.port.in.ProviderRoute route) {

    public ModelTransportRequest(ModelProviderSnapshot snapshot, String modelId,
            String systemInstruction, String responseSchemaJson, String inputText, int maxOutputBytes,
            Duration remainingBudget, BooleanSupplier cancellation,
            java.util.function.BiConsumer<String, String> outputObserver, String diagnosticId,
            RecoveryPolicy recoveryPolicy, OutputArrayLimit outputArrayLimit,
            java.util.function.Supplier<Duration> beforeDispatch, String acceptanceSchemaJson, Runnable dispatchStarted) {
        this(snapshot, modelId, systemInstruction, responseSchemaJson, inputText, maxOutputBytes,
                remainingBudget, cancellation, outputObserver, diagnosticId, recoveryPolicy, outputArrayLimit,
                beforeDispatch, acceptanceSchemaJson, dispatchStarted, null);
    }

    public ModelTransportRequest(ModelProviderSnapshot snapshot, String modelId,
            String systemInstruction, String responseSchemaJson, String inputText, int maxOutputBytes,
            Duration remainingBudget, BooleanSupplier cancellation,
            java.util.function.BiConsumer<String, String> outputObserver, String diagnosticId,
            RecoveryPolicy recoveryPolicy, OutputArrayLimit outputArrayLimit,
            java.util.function.Supplier<Duration> beforeDispatch, String acceptanceSchemaJson) {
        this(snapshot, modelId, systemInstruction, responseSchemaJson, inputText, maxOutputBytes,
                remainingBudget, cancellation, outputObserver, diagnosticId, recoveryPolicy, outputArrayLimit,
                beforeDispatch, acceptanceSchemaJson, () -> { });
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


    /** Backward-compatible strict acceptance for existing transport callers. */
    public ModelTransportRequest(ModelProviderSnapshot snapshot, String modelId,
            String systemInstruction, String responseSchemaJson, String inputText, int maxOutputBytes,
            Duration remainingBudget, BooleanSupplier cancellation,
            java.util.function.BiConsumer<String, String> outputObserver, String diagnosticId,
            RecoveryPolicy recoveryPolicy, OutputArrayLimit outputArrayLimit,
            java.util.function.Supplier<Duration> beforeDispatch) {
        this(snapshot, modelId, systemInstruction, responseSchemaJson, inputText, maxOutputBytes,
                remainingBudget, cancellation, outputObserver, diagnosticId, recoveryPolicy,
                outputArrayLimit, beforeDispatch, responseSchemaJson);
    }

    public ModelTransportRequest(ModelProviderSnapshot snapshot, String modelId,
            String systemInstruction, String responseSchemaJson, String inputText, int maxOutputBytes,
            Duration remainingBudget, BooleanSupplier cancellation,
            java.util.function.BiConsumer<String, String> outputObserver, String diagnosticId) {
        this(snapshot, modelId, systemInstruction, responseSchemaJson, inputText, maxOutputBytes,
                remainingBudget, cancellation, outputObserver, diagnosticId, RecoveryPolicy.NONE, null, () -> remainingBudget);
    }

	public ModelTransportRequest(ModelProviderSnapshot snapshot, String modelId,
			String systemInstruction, String responseSchemaJson, String inputText, int maxOutputBytes,
			Duration remainingBudget, BooleanSupplier cancellation,
			java.util.function.BiConsumer<String, String> outputObserver) {
		this(snapshot, modelId, systemInstruction, responseSchemaJson, inputText, maxOutputBytes,
				remainingBudget, cancellation, outputObserver, null);
	}

	public ModelTransportRequest(ModelProviderSnapshot snapshot, String modelId,
			String systemInstruction, String responseSchemaJson, String inputText, int maxOutputBytes,
			Duration remainingBudget, BooleanSupplier cancellation) {
		this(snapshot, modelId, systemInstruction, responseSchemaJson, inputText, maxOutputBytes,
				remainingBudget, cancellation, (json, verdict) -> { }, null);
	}

	public ModelTransportRequest {
		Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(recoveryPolicy, "recoveryPolicy");
        if ((recoveryPolicy == RecoveryPolicy.NONE) != (outputArrayLimit == null))
            throw new IllegalArgumentException("recovery policy and output limit must agree");
        Objects.requireNonNull(beforeDispatch, "beforeDispatch");
        Objects.requireNonNull(dispatchStarted, "dispatchStarted");
		Objects.requireNonNull(outputObserver, "outputObserver");
		if (diagnosticId != null && !diagnosticId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
			throw new IllegalArgumentException("diagnosticId must be a server UUID");
		}
		requireNonBlank(modelId, "modelId");
		requireNonBlank(systemInstruction, "systemInstruction");
		requireNonBlank(responseSchemaJson, "responseSchemaJson");
		requireNonBlank(acceptanceSchemaJson, "acceptanceSchemaJson");
		Objects.requireNonNull(inputText, "inputText");
		Objects.requireNonNull(remainingBudget, "remainingBudget");
		Objects.requireNonNull(cancellation, "cancellation");
		if (maxOutputBytes < 1) {
			throw new IllegalArgumentException("maxOutputBytes must be positive");
		}
		if (remainingBudget.isNegative() || remainingBudget.isZero()) {
			throw new IllegalArgumentException("remainingBudget must be positive");
		}
	}

	private static void requireNonBlank(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + " must not be blank");
		}
	}

	@Override
	public String toString() {
		return "ModelTransportRequest[snapshot=<redacted>"
				+ ", modelId=" + this.modelId
				+ ", systemInstruction=<redacted>, responseSchemaJson=<redacted>, acceptanceSchemaJson=<redacted>"
				+ ", inputText=<redacted>, maxOutputBytes=" + this.maxOutputBytes
				+ ", remainingBudget=" + this.remainingBudget + "]";
	}
}
