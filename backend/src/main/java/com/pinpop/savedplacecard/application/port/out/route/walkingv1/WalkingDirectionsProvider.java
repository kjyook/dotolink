package com.pinpop.savedplacecard.application.port.out.route.walkingv1;

import java.util.List;
import java.util.Objects;

@FunctionalInterface
public interface WalkingDirectionsProvider {

	Result find(Request request);

	record Request(
			double originLongitude,
			double originLatitude,
			double destinationLongitude,
			double destinationLatitude,
			long deadlineNanos,
			CancellationSignal cancellation) {

		public Request {
			Objects.requireNonNull(cancellation, "cancellation");
		}
	}

	@FunctionalInterface
	interface CancellationSignal {

		boolean isCancelled();
	}

	sealed interface Result {

		record Route(long distanceMeters, long durationSeconds, List<Coordinate> coordinates)
				implements Result {

			public Route {
				coordinates = List.copyOf(coordinates);
			}
		}

		record NoPath() implements Result {
		}

		record ProviderQuotaExceeded() implements Result {
		}

		record TemporarilyUnavailable() implements Result {
		}

		record InternalError() implements Result {
		}
	}

	record Coordinate(double longitude, double latitude) {
	}
}
