package com.pinpop.extraction.application.port.in;

import java.util.Objects;

/** Public-source derived-retention decision; it never carries the URL, Caption or registry entry. */
public record DerivedPersistenceAuthorization(Decision decision, String policyVersion) {

	public static final String POLICY_VERSION = "PUBLIC_CURRENT_INSTAGRAM_DERIVED_CACHE_V2";

	public DerivedPersistenceAuthorization {
		Objects.requireNonNull(decision, "decision");
		if (!POLICY_VERSION.equals(policyVersion)) {
			throw new IllegalArgumentException("unexpected derived-persistence policyVersion");
		}
	}

	public static DerivedPersistenceAuthorization notAuthorized() {
		return new DerivedPersistenceAuthorization(Decision.NOT_AUTHORIZED, POLICY_VERSION);
	}

	public enum Decision {
		NOT_AUTHORIZED,
		PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED
	}
}
