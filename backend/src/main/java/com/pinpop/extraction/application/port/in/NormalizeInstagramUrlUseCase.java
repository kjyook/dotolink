package com.pinpop.extraction.application.port.in;

/** Public application boundary for the existing direct Instagram URL grammar. */
@FunctionalInterface
public interface NormalizeInstagramUrlUseCase {

	Result normalize(String rawUrl);

	sealed interface Result permits Accepted, Rejected {
	}

	record Accepted(NormalizedInstagramUrl target) implements Result {
		public Accepted {
			if (target == null) {
				throw new IllegalArgumentException("normalized target must be present");
			}
		}

		@Override
		public String toString() {
			return "Accepted[target=<redacted>]";
		}
	}

	record Rejected(PreviewInputFailure problemCode) implements Result {
		public Rejected {
			if (problemCode == null) {
				throw new IllegalArgumentException("problemCode must be present");
			}
		}
	}
}
