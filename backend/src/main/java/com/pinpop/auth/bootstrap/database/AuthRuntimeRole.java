package com.pinpop.auth.bootstrap.database;

import org.springframework.core.env.Environment;

/**
 * Which of the two auth-bearing processes this JVM is. The API and the Worker turn their database
 * capability on from different flags, so the decision cannot be made without knowing which one is
 * running.
 *
 * <p>Anything that is not exactly one of the two is {@link #UNSCOPED}. A boot with neither profile
 * is a plain application context, and a boot with both is a misconfiguration that would otherwise
 * have to pick one flag set arbitrarily. Both resolve to no database capability, so a mis-scoped
 * process opens no connection instead of guessing.
 */
enum AuthRuntimeRole {

	API,
	WORKER,
	UNSCOPED;

	static AuthRuntimeRole from(Environment environment) {
		boolean api = environment.matchesProfiles("api");
		boolean worker = environment.matchesProfiles("worker");
		if (api == worker) {
			return UNSCOPED;
		}
		return api ? API : WORKER;
	}

}
