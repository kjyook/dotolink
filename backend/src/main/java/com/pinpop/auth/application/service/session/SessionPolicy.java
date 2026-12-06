package com.pinpop.auth.application.service.session;

import com.pinpop.auth.domain.model.PolicyValueGrammar;

/** Immutable current policy tuple used by session authorization and acceptance. */
public record SessionPolicy(String termsVersion, String privacyVersion) {

	public SessionPolicy {
		if (!PolicyValueGrammar.isVersion(termsVersion)
				|| !PolicyValueGrammar.isVersion(privacyVersion)) {
			throw new IllegalArgumentException("current policy versions are invalid");
		}
	}
}
