package com.pinpop.modelinference.application.port.out;

import java.util.Objects;

/** Outcome of resolving the provider configuration for one request. */
public sealed interface ModelProviderResolution {

	record Resolved(ModelProviderSnapshot snapshot) implements ModelProviderResolution {

		public Resolved {
			Objects.requireNonNull(snapshot, "snapshot");
		}
	}

	/**
	 * The provider must not be called. {@code DISABLED} is a deliberate flag state and
	 * {@code MISCONFIGURED} is an absent or unusable setting; the port.out boundary may not
	 * import port.in, so it names these states itself.
	 */
	record Unavailable(Reason reason) implements ModelProviderResolution {

		public Unavailable {
			Objects.requireNonNull(reason, "reason");
		}

		public enum Reason {
			DISABLED,
			MISCONFIGURED
		}
	}
}
