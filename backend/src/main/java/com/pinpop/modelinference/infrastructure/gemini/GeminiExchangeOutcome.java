package com.pinpop.modelinference.infrastructure.gemini;

import java.util.Objects;

import com.pinpop.modelinference.application.port.out.ModelTransportResult;

/** Result of one bounded Gemini exchange, before any provider envelope is interpreted. */
public sealed interface GeminiExchangeOutcome {

	/** The provider answered with a success status and a bounded body. */
	record Delivered(GeminiBoundedResponse response) implements GeminiExchangeOutcome {

		public Delivered {
			Objects.requireNonNull(response, "response");
			if (!response.isSuccess()) {
				throw new IllegalArgumentException("a delivered exchange requires a success status");
			}
		}
	}

	/** The exchange failed at the transport level and is already classified for the caller. */
	record Rejected(ModelTransportResult.Failed failure) implements GeminiExchangeOutcome {

		public Rejected {
			Objects.requireNonNull(failure, "failure");
		}
	}
}
