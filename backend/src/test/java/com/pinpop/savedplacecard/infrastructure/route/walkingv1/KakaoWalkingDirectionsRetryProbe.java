package com.pinpop.savedplacecard.infrastructure.route.walkingv1;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.route.walkingv1.WalkingDirectionsProvider;

/** Isolated JVM probe; all values are synthetic non-user PP-238 test data. */
public final class KakaoWalkingDirectionsRetryProbe {

	private KakaoWalkingDirectionsRetryProbe() {
	}

	public static void main(String[] arguments) {
		if (arguments.length != 1) System.exit(2);
		KakaoWalkingDirectionsAdapter adapter = new KakaoWalkingDirectionsAdapter(
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
						.followRedirects(HttpClient.Redirect.NEVER).build(),
				URI.create(arguments[0]), UUID.randomUUID().toString(), 1_024, 10);
		WalkingDirectionsProvider.Result result = adapter.find(
				new WalkingDirectionsProvider.Request(
						127.1, 37.2, 127.2, 37.3,
						System.nanoTime() + Duration.ofSeconds(5).toNanos(),
						() -> false));
		System.exit(result instanceof WalkingDirectionsProvider.Result.TemporarilyUnavailable
				? 0 : 1);
	}
}
