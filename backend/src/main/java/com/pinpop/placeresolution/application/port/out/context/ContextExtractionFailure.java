package com.pinpop.placeresolution.application.port.out.context;

import java.util.List;
import java.util.Set;

/**
 * A context-extraction attempt that produced no model output, classified without naming a
 * provider. The adapter translates whatever its provider reported into one {@link Reason} and the
 * sanitized code that goes with it; {@link #toOutcome()} then turns that pair into the stage
 * outcome the approved projection fixes, so no adapter decides the published status.
 *
 * <p>Retryability is not carried alongside the code because it is a function of it. The two
 * transport codes differ exactly in whether waiting helps — an unavailable upstream may recover,
 * an unexpected response will not — and a separate flag could only disagree with them.
 */
public record ContextExtractionFailure(Reason reason, String providerReasonCode) {

	/** The codes a rejected-output failure may carry, mapped one to one onto the stage. */
	private static final Set<String> INVALID_OUTPUT_CODES = Set.of(
			ContextReasonCodes.GEMINI_OUTPUT_LIMIT,
			ContextReasonCodes.GEMINI_INVALID_JSON,
			ContextReasonCodes.GEMINI_SCHEMA_MISMATCH,
			ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE);

	/** The codes a transport failure may carry, mapped one to one onto the stage. */
	private static final Set<String> TRANSPORT_CODES = Set.of(
			ContextReasonCodes.UPSTREAM_UNAVAILABLE,
			ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE);

	/**
	 * Provider-neutral failure classification. {@code CANCELLED} means the attempt stopped before
	 * a provider request was dispatched, which is why it arrives without a code.
	 */
	public enum Reason {
		DISABLED,
		MISCONFIGURED,
		TIMED_OUT,
		RATE_LIMITED,
		SAFETY_BLOCKED,
		INVALID_OUTPUT,
		RESPONSE_TOO_LARGE,
		TRANSPORT_FAILED,
		CANCELLED
	}

	public ContextExtractionFailure {
		if (reason == null) {
			throw new IllegalArgumentException("failure reason must be present");
		}
		if (providerReasonCode != null) {
			ContextContract.requireDiagnosticCode(providerReasonCode, "providerReasonCode");
		}
		switch (reason) {
			case INVALID_OUTPUT -> requireCarriedCode(reason, providerReasonCode, INVALID_OUTPUT_CODES);
			case TRANSPORT_FAILED -> requireCarriedCode(reason, providerReasonCode, TRANSPORT_CODES);
			/*
			 * Every other reason has its published code fixed by the projection, so whatever the
			 * adapter observed is diagnostic only and is neither required nor read here.
			 */
			default -> {
			}
		}
	}

	/** Builds a failure whose published code the projection fixes on its own. */
	public static ContextExtractionFailure of(Reason reason) {
		return new ContextExtractionFailure(reason, null);
	}

	/** The stage outcome this failure projects to, per the approved context projection table. */
	public ContextExtractionOutcome toOutcome() {
		return switch (this.reason) {
			/*
			 * A cancellation that never reached the provider has no code of its own, and the
			 * contract folds it into the retryable timeout rather than inventing a status for it.
			 */
			case TIMED_OUT, CANCELLED -> outcome(
					ContextExtractionStatus.TIMED_OUT, ContextReasonCodes.GEMINI_TIMED_OUT, true);
			case RATE_LIMITED -> outcome(
					ContextExtractionStatus.RATE_LIMITED, ContextReasonCodes.GEMINI_RATE_LIMITED, true);
			case SAFETY_BLOCKED -> outcome(
					ContextExtractionStatus.SAFETY_BLOCKED, ContextReasonCodes.GEMINI_SAFETY_BLOCKED, false);
			case INVALID_OUTPUT -> outcome(
					ContextExtractionStatus.INVALID_OUTPUT, this.providerReasonCode, false);
			case RESPONSE_TOO_LARGE -> outcome(
					ContextExtractionStatus.INVALID_OUTPUT,
					ContextReasonCodes.PROVIDER_RESPONSE_TOO_LARGE,
					false);
			case TRANSPORT_FAILED -> outcome(
					ContextExtractionStatus.FAILED,
					this.providerReasonCode,
					ContextReasonCodes.UPSTREAM_UNAVAILABLE.equals(this.providerReasonCode));
			/*
			 * The readiness preflight already ruled both out for this request, so arriving here
			 * means the capability found the profile unusable after being cleared to run it. The
			 * DISABLED status is reserved for the preflight, where nothing was acquired yet.
			 */
			case DISABLED, MISCONFIGURED -> outcome(
					ContextExtractionStatus.FAILED, ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE, false);
		};
	}

	private static ContextExtractionOutcome outcome(
			ContextExtractionStatus status, String reasonCode, boolean retryable) {
		return new ContextExtractionOutcome(status, reasonCode, retryable, List.of());
	}

	private static void requireCarriedCode(Reason reason, String code, Set<String> allowed) {
		if (code == null || !allowed.contains(code)) {
			throw new IllegalArgumentException(
					reason + " must carry one of " + allowed + " to project its published reason");
		}
	}
}
