package com.pinpop.placeresolution.application.port.in;

import java.util.Objects;

/** Validates and normalizes a place-resolution URL before paid admission is reserved. */
@FunctionalInterface
public interface ValidatePlaceResolutionUrlUseCase {

	Result validate(String rawUrl);

	sealed interface Result permits Accepted, Rejected { }

	record Accepted(String normalizedUrl) implements Result {
		public Accepted {
			Objects.requireNonNull(normalizedUrl, "normalizedUrl");
		}

		@Override
		public String toString() {
			return "Accepted[normalizedUrl=<redacted>]";
		}
	}

	record Rejected(Failure failure) implements Result {
		public Rejected {
			Objects.requireNonNull(failure, "failure");
		}
	}

	enum Failure {
		URL_REQUIRED,
		INVALID_URL,
		URL_TOO_LONG,
		UNSUPPORTED_HOST,
		UNSUPPORTED_URL_FORMAT
	}
}
