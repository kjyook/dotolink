package com.pinpop.extraction.application.port.in;

import java.time.Duration;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

/** Framework-independent request for opening one bounded caption acquisition session. */
public record OpenCaptionAcquisitionCommand(
		String requestId,
		NormalizedInstagramUrl target,
		Duration remainingRequestBudget,
		CancellationSignal cancellation,
		AdmissionLease admissionLease,
		CaptionAcquisitionProfile profile) {

	public static final Duration MAXIMUM_REQUEST_BUDGET = Duration.ofSeconds(120);

	public OpenCaptionAcquisitionCommand(
			String requestId,
			NormalizedInstagramUrl target,
			Duration remainingRequestBudget,
			CancellationSignal cancellation,
			AdmissionLease admissionLease) {
		this(requestId, target, remainingRequestBudget, cancellation, admissionLease,
				CaptionAcquisitionProfile.CAPTION_ONLY_V1);
	}

	public OpenCaptionAcquisitionCommand {
		PreviewContract.requireWellFormedUnicode(requestId, "requestId");
		if (PreviewContract.trimContractWhitespace(requestId).isEmpty()) {
			throw new IllegalArgumentException("requestId must be nonblank");
		}
		if (target == null) {
			throw new IllegalArgumentException("target must be present");
		}
		if (remainingRequestBudget == null
				|| remainingRequestBudget.isZero()
				|| remainingRequestBudget.isNegative()
				|| remainingRequestBudget.compareTo(MAXIMUM_REQUEST_BUDGET) > 0) {
			throw new IllegalArgumentException(
					"remainingRequestBudget must be positive and at most 120 seconds");
		}
		if (cancellation == null) {
			throw new IllegalArgumentException("cancellation must be present");
		}
		if (admissionLease == null || !admissionLease.isActive()) {
			throw new IllegalArgumentException("active admissionLease must be present");
		}
		if (profile == null) {
			throw new IllegalArgumentException("profile must be present");
		}
	}

	@Override
	public String toString() {
		return "OpenCaptionAcquisitionCommand[requestId=" + this.requestId
				+ ", target=<redacted>, remainingRequestBudget=" + this.remainingRequestBudget
				+ ", cancellation=<signal>, admissionLease=<lease>, profile=" + this.profile + "]";
	}
}
