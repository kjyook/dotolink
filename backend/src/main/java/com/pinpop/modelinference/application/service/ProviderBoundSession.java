package com.pinpop.modelinference.application.service;

import java.util.Objects;

import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;

/**
 * The session a readiness check hands to its caller. It exposes nothing to the consuming
 * feature and only this package can read the snapshot back out, so an invocation always runs
 * on the configuration its own preflight approved.
 */
final class ProviderBoundSession implements ModelInferenceSession {

	private final ModelProviderSnapshot snapshot;

	ProviderBoundSession(ModelProviderSnapshot snapshot) {
		this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
	}

	ModelProviderSnapshot snapshot() {
		return this.snapshot;
	}

	@Override
	public String toString() {
		return "ProviderBoundSession[snapshot=<redacted>]";
	}
}
