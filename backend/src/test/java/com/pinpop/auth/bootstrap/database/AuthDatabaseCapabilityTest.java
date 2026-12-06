package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * The capability decision is the gate for every database bean and every connection, so it is
 * checked over its whole input space rather than at a few interesting points.
 */
class AuthDatabaseCapabilityTest {

	@Test
	void everyFlagCombinationMatchesTheApprovedFormula() {
		List<String> divergences = new ArrayList<>();
		for (AuthRuntimeRole role : AuthRuntimeRole.values()) {
			for (int bits = 0; bits < 16; bits++) {
				boolean auth = (bits & 1) != 0;
				boolean serving = (bits & 2) != 0;
				boolean unlink = (bits & 4) != 0;
				boolean operations = (bits & 8) != 0;

				boolean actual =
						AuthDatabaseCapability.isEnabled(role, auth, serving, unlink, operations);
				// Written as an independent expectation rather than by reusing the production
				// expression, so a change to the formula cannot silently move this baseline too.
				boolean expected = switch (role) {
					case API -> auth && (serving || unlink);
					case WORKER -> auth && operations;
					case UNSCOPED -> false;
				};
				if (actual != expected) {
					divergences.add(role + " auth=" + auth + " serving=" + serving + " unlink="
							+ unlink + " operations=" + operations);
				}
			}
		}

		assertThat(divergences)
			.describedAs("the capability formula diverged from the approved activation rule")
			.isEmpty();
	}

	@Test
	void theMasterFlagAloneTurnsEveryProcessOff() {
		for (AuthRuntimeRole role : AuthRuntimeRole.values()) {
			assertThat(AuthDatabaseCapability.isEnabled(role, false, true, true, true))
				.describedAs("%s built a pool while the auth subsystem was off", role)
				.isFalse();
		}
	}

	@Test
	void unlinkIngressAloneEnablesTheApiWithoutServing() {
		assertThat(AuthDatabaseCapability.isEnabled(AuthRuntimeRole.API, true, false, true, false))
			.describedAs("unlink ingress runs on its own flag and still needs the auth schema")
			.isTrue();
	}

	@Test
	void theWorkerIgnoresTheApiFlags() {
		assertThat(AuthDatabaseCapability.isEnabled(AuthRuntimeRole.WORKER, true, true, true, false))
			.describedAs("serving and unlink ingress are API duties and must not open a Worker pool")
			.isFalse();
	}

	@Test
	void theApiIgnoresTheWorkerFlag() {
		assertThat(AuthDatabaseCapability.isEnabled(AuthRuntimeRole.API, true, false, false, true))
			.describedAs("operations is a Worker duty and must not open an API pool")
			.isFalse();
	}

	@Test
	void aMisScopedProcessNeverGetsAPool() {
		assertThat(AuthDatabaseCapability.isEnabled(AuthRuntimeRole.UNSCOPED, true, true, true, true))
			.describedAs("a process that is neither API nor Worker guessed a flag set instead of"
					+ " staying without a database")
			.isFalse();
	}

}
