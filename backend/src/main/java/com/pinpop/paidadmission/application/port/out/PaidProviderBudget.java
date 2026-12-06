package com.pinpop.paidadmission.application.port.out;

/** Durable all-provider hourly budget used by admission application services. */
@FunctionalInterface
public interface PaidProviderBudget {
	Reservation reserve(Vector vector);

	record Vector(int apify, int gemini, int kakao, int naverLocal, int naverGeocode, int tavilyBasicCredits) {
        public Vector(int apify, int gemini, int kakao) { this(apify, gemini, kakao, 0, 0, 0); }
        public boolean discovery() { return naverLocal != 0 || naverGeocode != 0 || tavilyBasicCredits != 0; }
		public Vector {
			if (apify < 0 || gemini < 0 || kakao < 0 || naverLocal < 0 || naverGeocode < 0 || tavilyBasicCredits < 0
                    || (long)apify + gemini + kakao + naverLocal + naverGeocode + tavilyBasicCredits == 0) {
				throw new IllegalArgumentException(
						"provider budget vector must be non-negative and non-empty");
			}
		}
	}

	record Reservation(boolean accepted, int retryAfterSeconds) { }

	/** The reservation callback completed, but the transaction commit result is unknown. */
	final class CommitUnknownException extends RuntimeException {
		public CommitUnknownException(Throwable cause) {
			super("paid provider budget commit outcome is unknown", cause);
		}
	}

	/** The transaction failed before a successful reservation could commit. */
	final class UnavailableException extends RuntimeException {
		public UnavailableException(Throwable cause) {
			super("paid provider budget is unavailable", cause);
		}
	}
}
