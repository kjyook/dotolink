package com.pinpop.modelinference.application.port.out;

import java.util.Objects;
import java.util.regex.Pattern;

/** Typed outcome of one provider invocation attempt. */
public sealed interface ModelTransportResult {
    enum Completion { NOT_STARTED, ENDED, UNKNOWN }
    enum RecoveryTrigger { NONE, COMPLETE_HTTP_503, STRUCTURED_OUTPUT_LIMIT }


	/** Model JSON text that already satisfies the request's schema, plus reported token usage. */
	record Succeeded(String modelJson, ModelTokenUsage tokenUsage)
			implements ModelTransportResult {

		public Succeeded {
			if (modelJson == null || modelJson.isBlank()) {
				throw new IllegalArgumentException("modelJson must not be blank");
			}
			Objects.requireNonNull(tokenUsage, "tokenUsage");
		}

		@Override
		public String toString() {
			return "Succeeded[modelJson=<redacted>, tokenUsage=" + this.tokenUsage + "]";
		}
	}

	/**
	 * {@code providerReasonCode} is the adapter-synthesized sanitized diagnostic code, never
	 * provider free text. Only a pre-dispatch attempt — one that never sent the provider
	 * request — has no code; every other failure, including an abort after dispatch, must name
	 * its diagnostic so consumers keep their reason-code parity.
	 */
	record Failed(
			ModelTransportFailureReason reason,
			String providerReasonCode,
			boolean retryable,
			ModelTokenUsage tokenUsage,
            Completion completion,
            RecoveryTrigger recoveryTrigger) implements ModelTransportResult {

        public Failed(ModelTransportFailureReason reason, String providerReasonCode,
                boolean retryable, ModelTokenUsage tokenUsage) {
            this(reason, providerReasonCode, retryable, tokenUsage,
                    reason.isPreDispatch() ? Completion.NOT_STARTED : Completion.UNKNOWN, RecoveryTrigger.NONE);
        }


		// The port.out boundary may not import port.in, so it owns its own copy of the
		// diagnostic-code charset.
		private static final Pattern PROVIDER_REASON_CODE_PATTERN =
				Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

		public Failed {
			Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(completion, "completion");
            Objects.requireNonNull(recoveryTrigger, "recoveryTrigger");
            if (reason.isPreDispatch() != (completion == Completion.NOT_STARTED)
                    || recoveryTrigger != RecoveryTrigger.NONE && completion != Completion.ENDED)
                throw new IllegalArgumentException("invalid attempt provenance");
			Objects.requireNonNull(tokenUsage, "tokenUsage");
			if (providerReasonCode != null
					&& !PROVIDER_REASON_CODE_PATTERN.matcher(providerReasonCode).matches()) {
				throw new IllegalArgumentException("providerReasonCode must be a diagnostic code");
			}
			if (reason.isPreDispatch() && providerReasonCode != null) {
				throw new IllegalArgumentException(
						"a pre-dispatch transport attempt carries no provider reason code");
			}
			if (!reason.isPreDispatch() && providerReasonCode == null) {
				throw new IllegalArgumentException(
						"a transport failure must carry its sanitized provider reason code");
			}
			if (reason.isPreDispatch() && !ModelTokenUsage.absent().equals(tokenUsage)) {
				throw new IllegalArgumentException(
						"a pre-dispatch transport attempt reports no token usage");
			}
		}
	}
}
