package com.pinpop.modelinference.application.port.in;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Exact sanitized allowlist of one model invocation. There is no prompt, input text, validated
 * JSON, raw provider envelope, credential or provider run ID. Attempt facts contain only closed provenance and counts.
 */
public record ModelInvocationObservation(
		String profileId,
		String profileVersion,
		String modelId,
		String promptHash,
		String schemaHash,
		int callCount,
		ModelInvocationLatencyBucket latencyBucket,
		ModelInvocationOutcome outcome,
		String providerReasonCode,
		Long promptTokenCount,
		Long candidatesTokenCount,
		Long totalTokenCount,
		Long thoughtsTokenCount,
        java.util.List<Attempt> attempts) {

    public enum Completion { ENDED, UNKNOWN }
    public record Attempt(int ordinal, ModelInvocationOutcome outcome, Completion completion,
            String providerReasonCode, Long promptTokenCount, Long candidatesTokenCount,
            Long totalTokenCount, Long thoughtsTokenCount, Long cachedContentTokenCount) {
        public Attempt {
            if (ordinal < 1 || ordinal > 2) throw new IllegalArgumentException("attempt ordinal");
            Objects.requireNonNull(outcome); Objects.requireNonNull(completion);
            if (providerReasonCode != null && !PROVIDER_REASON_CODE_PATTERN.matcher(providerReasonCode).matches())
                throw new IllegalArgumentException("attempt diagnostic code");
            if ((outcome == ModelInvocationOutcome.SUCCEEDED) != (providerReasonCode == null)
                    || outcome == ModelInvocationOutcome.SUCCEEDED && completion != Completion.ENDED
                    || outcome == ModelInvocationOutcome.CANCELLED || outcome == ModelInvocationOutcome.DISABLED
                    || outcome == ModelInvocationOutcome.MISCONFIGURED)
                throw new IllegalArgumentException("attempt must describe an actual dispatch");
            requireNonNegative(promptTokenCount,"prompt"); requireNonNegative(candidatesTokenCount,"candidates");
            requireNonNegative(totalTokenCount,"total"); requireNonNegative(thoughtsTokenCount,"thoughts");
            requireNonNegative(cachedContentTokenCount,"cached");
        }
    }
    public ModelInvocationObservation(String profileId, String profileVersion, String modelId,
            String promptHash, String schemaHash, int callCount, ModelInvocationLatencyBucket latencyBucket,
            ModelInvocationOutcome outcome, String providerReasonCode, Long promptTokenCount,
            Long candidatesTokenCount, Long totalTokenCount, Long thoughtsTokenCount) {
        this(profileId,profileVersion,modelId,promptHash,schemaHash,callCount,latencyBucket,outcome,
                providerReasonCode,promptTokenCount,candidatesTokenCount,totalTokenCount,thoughtsTokenCount,java.util.List.of());
    }

	/** Same charset as the existing extraction diagnostic codes; never free text. */
	public static final Pattern PROVIDER_REASON_CODE_PATTERN =
			Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

	private static final Pattern SHA_256 = Pattern.compile("sha256:[0-9a-f]{64}");

	public ModelInvocationObservation {
		requireNonBlank(profileId, "profileId");
		requireNonBlank(profileVersion, "profileVersion");
		requireNonBlank(modelId, "modelId");
		requireSha256(promptHash, "promptHash");
		requireSha256(schemaHash, "schemaHash");
		Objects.requireNonNull(latencyBucket, "latencyBucket");
		Objects.requireNonNull(outcome, "outcome");
		attempts = java.util.List.copyOf(attempts);
        if (!attempts.isEmpty() && attempts.size() != callCount)
            throw new IllegalArgumentException("attempt count mismatch");
        for (int i = 0; i < attempts.size(); i++) if (attempts.get(i).ordinal() != i + 1)
            throw new IllegalArgumentException("attempt order mismatch");
        if (callCount < 0 || callCount > 2 || callCount == 2
                && (!"gemini-place-collection-context-v3".equals(profileVersion) || attempts.size() != 2)) {
			throw new IllegalArgumentException("callCount must describe at most two source attempts");
		}
		if (providerReasonCode != null
				&& !PROVIDER_REASON_CODE_PATTERN.matcher(providerReasonCode).matches()) {
			throw new IllegalArgumentException("providerReasonCode must be a diagnostic code");
		}
		if (outcome == ModelInvocationOutcome.SUCCEEDED
				&& (callCount == 0 || providerReasonCode != null)) {
			throw new IllegalArgumentException(
					"a succeeded invocation records provider calls and no reason code");
		}
		if (callCount == 0 && providerReasonCode != null) {
			throw new IllegalArgumentException(
					"a failure without any provider call cannot carry a provider reason code");
		}
		if ((outcome == ModelInvocationOutcome.DISABLED
				|| outcome == ModelInvocationOutcome.MISCONFIGURED
				|| outcome == ModelInvocationOutcome.CANCELLED) && callCount != 0) {
			throw new IllegalArgumentException(outcome + " must record zero provider calls");
		}
		if (callCount == 0 && requiresProviderCall(outcome)) {
			throw new IllegalArgumentException(
					outcome + " cannot occur without a provider call");
		}
		if (callCount > 0
				&& outcome != ModelInvocationOutcome.SUCCEEDED
				&& providerReasonCode == null) {
			throw new IllegalArgumentException(
					"a provider-phase failure after a provider call must carry its provider reason code");
		}
		if (callCount == 0
				&& (promptTokenCount != null || candidatesTokenCount != null
						|| totalTokenCount != null || thoughtsTokenCount != null)) {
			throw new IllegalArgumentException(
					"a result without any provider call cannot carry token counts");
		}
		requireNonNegative(promptTokenCount, "promptTokenCount");
		requireNonNegative(candidatesTokenCount, "candidatesTokenCount");
		requireNonNegative(totalTokenCount, "totalTokenCount");
		requireNonNegative(thoughtsTokenCount, "thoughtsTokenCount");
	}

	/** Outcomes a provider must have been reached to produce; the rest can happen locally. */
	private static boolean requiresProviderCall(ModelInvocationOutcome outcome) {
		return switch (outcome) {
			case SUCCEEDED, RATE_LIMITED, SAFETY_BLOCKED, INVALID_OUTPUT, RESPONSE_TOO_LARGE -> true;
			// A local queue rejection is TRANSPORT_FAILED before any provider call.
			case DISABLED, MISCONFIGURED, TIMED_OUT, CANCELLED, TRANSPORT_FAILED -> false;
		};
	}

	private static void requireNonBlank(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + " must not be blank");
		}
	}

	private static void requireSha256(String value, String field) {
		if (value == null || !SHA_256.matcher(value).matches()) {
			throw new IllegalArgumentException(field + " must be sha256:<64 lowercase hex>");
		}
	}

	private static void requireNonNegative(Long value, String field) {
		if (value != null && value < 0) {
			throw new IllegalArgumentException(field + " must be non-negative");
		}
	}
}
