package com.pinpop.extraction.application.port.out;

public record AccessDescriptor(AccessDecision decision, String policyVersion) {

	public AccessDescriptor {
		if (decision == null) {
			throw new IllegalArgumentException("access decision must be present");
		}
		if (!PreviewContract.ACCESS_POLICY_VERSION.equals(policyVersion)) {
			throw new IllegalArgumentException("access policyVersion must be " + PreviewContract.ACCESS_POLICY_VERSION);
		}
	}
}
