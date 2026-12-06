package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.EnumSet;
import java.util.Set;

import com.pinpop.placeresolution.application.port.out.context.ContextContract;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionFailure;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionOutcome;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import org.junit.jupiter.api.Test;

/**
 * Fixes the whole failure projection, reason by reason. Every value of the enum is covered here,
 * so a new one cannot be added without deciding what it publishes.
 */
class ContextExtractionFailureTest {

	@Test
	void projectsEveryFailureReasonOntoTheApprovedStageOutcome() {
		assertProjection(
				ContextExtractionFailure.of(ContextExtractionFailure.Reason.TIMED_OUT),
				ContextExtractionStatus.TIMED_OUT, ContextReasonCodes.GEMINI_TIMED_OUT, true);
		assertProjection(
				ContextExtractionFailure.of(ContextExtractionFailure.Reason.RATE_LIMITED),
				ContextExtractionStatus.RATE_LIMITED, ContextReasonCodes.GEMINI_RATE_LIMITED, true);
		assertProjection(
				ContextExtractionFailure.of(ContextExtractionFailure.Reason.SAFETY_BLOCKED),
				ContextExtractionStatus.SAFETY_BLOCKED, ContextReasonCodes.GEMINI_SAFETY_BLOCKED, false);
		assertProjection(
				ContextExtractionFailure.of(ContextExtractionFailure.Reason.RESPONSE_TOO_LARGE),
				ContextExtractionStatus.INVALID_OUTPUT,
				ContextReasonCodes.PROVIDER_RESPONSE_TOO_LARGE, false);
		assertProjection(
				ContextExtractionFailure.of(ContextExtractionFailure.Reason.DISABLED),
				ContextExtractionStatus.FAILED, ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE, false);
		assertProjection(
				ContextExtractionFailure.of(ContextExtractionFailure.Reason.MISCONFIGURED),
				ContextExtractionStatus.FAILED, ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE, false);
	}

	/**
	 * A cancellation that never reached the provider has no code of its own. The contract folds
	 * it into the retryable timeout rather than inventing a status a consumer would have to learn.
	 */
	@Test
	void reportsAPreDispatchCancellationAsTheRetryableTimeout() {
		assertProjection(
				ContextExtractionFailure.of(ContextExtractionFailure.Reason.CANCELLED),
				ContextExtractionStatus.TIMED_OUT, ContextReasonCodes.GEMINI_TIMED_OUT, true);
	}

	@Test
	void carriesEveryRejectedOutputCodeThroughUnchanged() {
		Set<String> codes = Set.of(
				ContextReasonCodes.GEMINI_OUTPUT_LIMIT,
				ContextReasonCodes.GEMINI_INVALID_JSON,
				ContextReasonCodes.GEMINI_SCHEMA_MISMATCH,
				ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE);

		for (String code : codes) {
			assertProjection(
					new ContextExtractionFailure(
							ContextExtractionFailure.Reason.INVALID_OUTPUT, code),
					ContextExtractionStatus.INVALID_OUTPUT, code, false);
		}
	}

	/** Retryability rides on the transport code, so waiting is offered only where it can help. */
	@Test
	void preservesTransportRetryabilityThroughItsCode() {
		assertProjection(
				new ContextExtractionFailure(
						ContextExtractionFailure.Reason.TRANSPORT_FAILED,
						ContextReasonCodes.UPSTREAM_UNAVAILABLE),
				ContextExtractionStatus.FAILED, ContextReasonCodes.UPSTREAM_UNAVAILABLE, true);
		assertProjection(
				new ContextExtractionFailure(
						ContextExtractionFailure.Reason.TRANSPORT_FAILED,
						ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE),
				ContextExtractionStatus.FAILED, ContextReasonCodes.GEMINI_UNEXPECTED_RESPONSE, false);
	}

	@Test
	void refusesAFailureWhoseCarriedCodeCannotBePublished() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ContextExtractionFailure(
				ContextExtractionFailure.Reason.INVALID_OUTPUT,
				ContextReasonCodes.UPSTREAM_UNAVAILABLE));
		assertThatIllegalArgumentException().isThrownBy(() -> new ContextExtractionFailure(
				ContextExtractionFailure.Reason.TRANSPORT_FAILED, null));
		assertThatIllegalArgumentException().isThrownBy(() -> new ContextExtractionFailure(
				ContextExtractionFailure.Reason.TRANSPORT_FAILED,
				ContextReasonCodes.GEMINI_TIMED_OUT));
	}

	@Test
	void leavesNoFailureReasonWithoutAProjection() {
		for (ContextExtractionFailure.Reason reason
				: EnumSet.allOf(ContextExtractionFailure.Reason.class)) {
			ContextExtractionFailure failure = switch (reason) {
				case INVALID_OUTPUT -> new ContextExtractionFailure(
						reason, ContextReasonCodes.GEMINI_INVALID_JSON);
				case TRANSPORT_FAILED -> new ContextExtractionFailure(
						reason, ContextReasonCodes.UPSTREAM_UNAVAILABLE);
				default -> ContextExtractionFailure.of(reason);
			};

			assertThat(failure.toOutcome().status())
				.as("projection of %s", reason)
				.isNotEqualTo(ContextExtractionStatus.NOT_STARTED);
		}
	}

	/**
	 * The stage outcome rejects a reason code it cannot publish, so the vocabulary this feature
	 * offers has to satisfy that format everywhere — including the codes only the preflight
	 * projection uses.
	 */
	@Test
	void publishesOnlyCanonicalDiagnosticCodes() throws IllegalAccessException {
		for (Field field : ContextReasonCodes.class.getDeclaredFields()) {
			if (!Modifier.isPublic(field.getModifiers()) || field.getType() != String.class) {
				continue;
			}

			assertThat((String) field.get(null))
				.as("reason code %s", field.getName())
				.matches(ContextContract.DIAGNOSTIC_CODE_PATTERN);
		}
	}

	private static void assertProjection(
			ContextExtractionFailure failure,
			ContextExtractionStatus status,
			String reasonCode,
			boolean retryable) {
		ContextExtractionOutcome outcome = failure.toOutcome();

		assertThat(outcome.status()).as("status of %s", failure.reason()).isEqualTo(status);
		assertThat(outcome.reasonCode()).as("reason of %s", failure.reason()).isEqualTo(reasonCode);
		assertThat(outcome.retryable()).as("retryable of %s", failure.reason()).isEqualTo(retryable);
		assertThat(outcome.warningCodes()).isEmpty();
	}
}
