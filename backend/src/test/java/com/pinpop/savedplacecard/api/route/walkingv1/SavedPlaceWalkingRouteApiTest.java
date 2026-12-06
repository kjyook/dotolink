package com.pinpop.savedplacecard.api.route.walkingv1;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteResult;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteUseCase;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.SavedPlaceWalkingRoute;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;

/** All IDs, coordinates and metrics are repository-fixed synthetic non-user PP-238 values. */
class SavedPlaceWalkingRouteApiTest {

	private static final UUID OWNER =
			UUID.fromString("10000000-0000-0000-0000-000000000238");
	private static final UUID CARD =
			UUID.fromString("20000000-0000-0000-0000-000000000238");

	@Test
	void decoderAcceptsOnlyTheExactBoundedStrictRequest() {
		SavedPlaceWalkingRouteRequestDecoder.Result accepted =
				SavedPlaceWalkingRouteRequestDecoder.decode(request(validBody()), 512, context());
		assertThat(accepted).isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.Accepted.class);
		var value = ((SavedPlaceWalkingRouteRequestDecoder.Accepted) accepted).request();
		assertThat(value.cardId()).isEqualTo(CARD);
		assertThat(value.schemaVersion()).isEqualTo(
				SavedPlaceWalkingRouteRequestDecoder.SCHEMA_VERSION);
		assertThat(value.originLongitude()).isEqualTo(127.1d);
		assertThat(value.originLatitude()).isEqualTo(37.2d);

		for (String invalid : List.of(
				"{}",
				validBody().replace("request.v2", "request.v3"),
				validBody().replace("37.2", "-0"),
				validBody().replace("127.1", "181"),
				validBody().replace("\"origin\"", "\"extra\":1,\"origin\""),
				validBody().replaceFirst("\"cardId\"", "\"cardId\":\""
						+ CARD + "\",\"cardId\""))) {
			assertThat(SavedPlaceWalkingRouteRequestDecoder.decode(
					request(invalid), 512, context()))
					.isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.Rejected.class);
		}

		MockHttpServletRequest query = request(validBody());
		query.setQueryString("ready=true");
		assertThat(SavedPlaceWalkingRouteRequestDecoder.decode(query, 512, context()))
				.isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.Rejected.class);

		MockHttpServletRequest oversized = request(" ".repeat(513));
		assertThat(SavedPlaceWalkingRouteRequestDecoder.decode(oversized, 512, context()))
				.isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.Rejected.class);

		MockHttpServletRequest bom = request(validBody());
		byte[] plain = validBody().getBytes(StandardCharsets.UTF_8);
		byte[] bytes = new byte[plain.length + 3];
		bytes[0] = (byte) 0xef;
		bytes[1] = (byte) 0xbb;
		bytes[2] = (byte) 0xbf;
		System.arraycopy(plain, 0, bytes, 3, plain.length);
		bom.setContent(bytes);
		assertThat(SavedPlaceWalkingRouteRequestDecoder.decode(bom, 512, context()))
				.isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.Rejected.class);
	}

	@Test
	void decoderMatchesTheSharedRequestMediaTypeContract() {
		for (String contentType : List.of(
				"application/json",
				"Application/JSON; charset=UTF-8",
				"application/json; CHARSET=\"utf-8\"")) {
			MockHttpServletRequest accepted = request(validBody());
			accepted.setContentType(contentType);
			assertThat(SavedPlaceWalkingRouteRequestDecoder.decode(
					accepted, 512, context()))
					.as(contentType)
					.isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.Accepted.class);
		}

		for (String contentType : List.of(
				"application/json; profile=x",
				"application/json; charset=utf-8; profile=x",
				"application/json; charset=utf-8; charset=utf-8",
				"application/json; charset = utf-8",
				"application/json; charset=utf-16",
				"application/json, text/plain")) {
			MockHttpServletRequest rejected = request(validBody());
			rejected.setContentType(contentType);
			assertThat(SavedPlaceWalkingRouteRequestDecoder.decode(
					rejected, 512, context()))
					.as(contentType)
					.isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.Rejected.class);
		}
	}

	@Test
	void cancellationStopsAnInFlightBlockingBodyRead() throws Exception {
		BlockingBodyRequest slow = new BlockingBodyRequest();
		SavedPlaceWalkingRouteRequestContext context =
				new SavedPlaceWalkingRouteRequestContext(Duration.ofSeconds(5));
		FutureTask<SavedPlaceWalkingRouteRequestDecoder.Result> decode =
				new FutureTask<>(() -> SavedPlaceWalkingRouteRequestDecoder.decode(
						slow, 512, context));
		Thread.ofVirtual().start(decode);

		assertThat(slow.awaitStarted()).isTrue();
		context.cancel();

		assertThat(decode.get(1, TimeUnit.SECONDS))
				.isInstanceOf(SavedPlaceWalkingRouteRequestDecoder.TimedOut.class);
		assertThat(slow.awaitStopped()).isTrue();
	}

	@Test
	@SuppressWarnings("unchecked")
	void slowBodyStopsAtTheAbsoluteDeadlineBeforeReadinessOrUseCase() throws Exception {
		ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases = mock(ObjectProvider.class);
		SavedPlaceWalkingRouteController controller = controller(
				useCases,
				() -> {
					throw new AssertionError("timed-out body must not reach readiness");
				},
				() -> new SavedPlaceWalkingRouteRequestContext(Duration.ofMillis(200)));
		BlockingBodyRequest slow = new BlockingBodyRequest();
		long started = System.nanoTime();

		ResponseEntity<byte[]> response = call(controller.find(
				slow, mock(Authentication.class)));

		assertProblem(response, 503, "WALKING_ROUTE_TEMPORARILY_UNAVAILABLE", true);
		assertThat(Duration.ofNanos(System.nanoTime() - started))
				.isLessThan(Duration.ofSeconds(2));
		assertThat(slow.awaitStarted()).isTrue();
		assertThat(slow.awaitStopped()).isTrue();
		verify(useCases, never()).getIfAvailable();
	}

	@Test
	@SuppressWarnings("unchecked")
	void validRequestChecksReadinessBeforeAnyUseCaseWork() throws Exception {
		ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases = mock(ObjectProvider.class);
		FindSavedPlaceWalkingRouteUseCase useCase = mock(FindSavedPlaceWalkingRouteUseCase.class);
		when(useCases.getIfAvailable()).thenReturn(useCase);
		SavedPlaceWalkingRouteController controller = controller(useCases, () -> false);

		ResponseEntity<byte[]> response = call(controller.find(
				request(validBody()), mock(Authentication.class)));

		assertProblem(response, 503, "WALKING_ROUTE_NOT_ENABLED", false);
		verify(useCases, never()).getIfAvailable();
		verify(useCase, never()).find(org.mockito.ArgumentMatchers.any());
	}

	@Test
	@SuppressWarnings("unchecked")
	void legacyV1IsNotEnabledBeforeReadinessOrUseCaseEvenWhenEnabled() throws Exception {
		ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases = mock(ObjectProvider.class);
		for (boolean enabled : new boolean[] { false, true }) {
			SavedPlaceWalkingRouteController controller = controller(useCases, () -> enabled);
			ResponseEntity<byte[]> response = call(controller.find(
					request(validBody().replace("request.v2", "request.v1")),
					mock(Authentication.class)));
			assertProblem(response, 503, "WALKING_ROUTE_NOT_ENABLED", false);
		}
		verify(useCases, never()).getIfAvailable();
	}

	@Test
	@SuppressWarnings("unchecked")
	void strictDecodeFinishesBeforeReadinessIsConsulted() throws Exception {
		ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases = mock(ObjectProvider.class);
		SavedPlaceWalkingRouteController controller = controller(useCases, () -> {
			throw new AssertionError("invalid requests must not reach readiness");
		});

		ResponseEntity<byte[]> response = call(controller.find(
				request("{}"), mock(Authentication.class)));

		assertProblem(response, 400, "WALKING_ROUTE_REQUEST_INVALID", false);
		verify(useCases, never()).getIfAvailable();
	}

	@Test
	@SuppressWarnings("unchecked")
	void controllerProjectsTheExactSuccessAndClosedProblems() throws Exception {
		ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases = mock(ObjectProvider.class);
		FindSavedPlaceWalkingRouteUseCase useCase = command ->
				new FindSavedPlaceWalkingRouteResult.Found(new SavedPlaceWalkingRoute(
						123, 456,
						List.of(new SavedPlaceWalkingRoute.Coordinate(127.1, 37.2),
								new SavedPlaceWalkingRoute.Coordinate(127.2, 37.3)),
						"Kakao Map"));
		when(useCases.getIfAvailable()).thenReturn(useCase);
		ResponseEntity<byte[]> response = call(controller(useCases, () -> true).find(
				request(validBody()), mock(Authentication.class)));

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store, max-age=0");
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo(
				"{\"schemaVersion\":\"pinpop-saved-place-walking-route.v2\","
				+ "\"route\":{\"mode\":\"WALK\",\"distanceMeters\":123,"
				+ "\"durationSeconds\":456,\"geometry\":{\"type\":\"LineString\","
				+ "\"coordinates\":[[127.1,37.2],[127.2,37.3]]},"
				+ "\"provider\":\"KAKAO_MAP\","
				+ "\"attribution\":{\"displayText\":\"Kakao Map\"}}}");

		when(useCases.getIfAvailable()).thenReturn(command ->
				new FindSavedPlaceWalkingRouteResult.NoPath());
		ResponseEntity<byte[]> noPath = call(controller(useCases, () -> true).find(
				request(validBody()), mock(Authentication.class)));
		assertProblem(noPath, 422, "WALKING_ROUTE_NO_PATH", false);

		when(useCases.getIfAvailable()).thenReturn(command ->
				new FindSavedPlaceWalkingRouteResult.ProviderQuotaExceeded());
		ResponseEntity<byte[]> quota = call(controller(useCases, () -> true).find(
				request(validBody()), mock(Authentication.class)));
		assertProblem(quota, 429, "WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED", false);

		when(useCases.getIfAvailable()).thenReturn(command ->
				new FindSavedPlaceWalkingRouteResult.RateLimited());
		ResponseEntity<byte[]> principalLimit = call(controller(useCases, () -> true).find(
				request(validBody()), mock(Authentication.class)));
		assertProblem(principalLimit, 429, "WALKING_ROUTE_RATE_LIMITED", true);
        assertThat(((com.pinpop.savedplacecard.application.port.in.HttpOutcome) principalLimit).httpOutcome())
            .isEqualTo(com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result.EXCLUDED);
        assertThat(((com.pinpop.savedplacecard.application.port.in.HttpOutcome) quota).httpOutcome())
            .isEqualTo(com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result.BAD);
        when(useCases.getIfAvailable()).thenReturn(command -> new FindSavedPlaceWalkingRouteResult.RateLimited(false));
        var capacity = call(controller(useCases, () -> true).find(request(validBody()), mock(Authentication.class)));
        assertProblem(capacity, 429, "WALKING_ROUTE_RATE_LIMITED", true);
        assertThat(capacity.getBody()).isEqualTo(principalLimit.getBody());
        assertThat(capacity.getHeaders()).isEqualTo(principalLimit.getHeaders());
        assertThat(((com.pinpop.savedplacecard.application.port.in.HttpOutcome) capacity).httpOutcome())
            .isEqualTo(com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result.BAD);
        when(useCases.getIfAvailable()).thenReturn(command -> new FindSavedPlaceWalkingRouteResult.NoPath());
        var empty = call(controller(useCases, () -> true).find(request(validBody()), mock(Authentication.class)));
        assertProblem(empty, 422, "WALKING_ROUTE_NO_PATH", false);
        assertThat(((com.pinpop.savedplacecard.application.port.in.HttpOutcome) empty).httpOutcome())
            .isEqualTo(com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result.GOOD);
	}

	@Test
	void publicSuccessModelRejectsSharedTrimEdgeWhitespace() {
		for (String attribution : List.of(
				"\u00a0Kakao Mobility",
				"Kakao Mobility\u3000",
				"\ufeffKakao Mobility")) {
			assertThatThrownBy(() -> new SavedPlaceWalkingRoute(
					123, 456,
					List.of(new SavedPlaceWalkingRoute.Coordinate(127.1, 37.2),
							new SavedPlaceWalkingRoute.Coordinate(127.2, 37.3)),
					attribution))
					.as(attribution)
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessage("route attribution is invalid");
		}
	}

	private static SavedPlaceWalkingRouteController controller(
			ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases,
			SavedPlaceWalkingRouteAvailability availability) {
		return controller(useCases, availability, SavedPlaceWalkingRouteApiTest::context);
	}

	private static SavedPlaceWalkingRouteController controller(
			ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases,
			SavedPlaceWalkingRouteAvailability availability,
			SavedPlaceWalkingRouteRequestContextFactory contexts) {
		return new SavedPlaceWalkingRouteController(
				useCases, authentication -> OWNER, availability,
				contexts, 512, 1_048_576);
	}

	@SuppressWarnings("unchecked")
	private static ResponseEntity<byte[]> call(
			org.springframework.web.context.request.async.WebAsyncTask<ResponseEntity<byte[]>> task)
			throws Exception {
		return (ResponseEntity<byte[]>) task.getCallable().call();
	}

	private static SavedPlaceWalkingRouteRequestContext context() {
		return new SavedPlaceWalkingRouteRequestContext(Duration.ofSeconds(10));
	}

	private static MockHttpServletRequest request(String body) {
		MockHttpServletRequest request = new MockHttpServletRequest(
				"POST", "/api/v2/saved-place-walking-routes");
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static String validBody() {
		return "{\"schemaVersion\":\"pinpop-saved-place-walking-route-request.v2\","
				+ "\"cardId\":\"" + CARD + "\","
				+ "\"origin\":{\"longitude\":127.1,\"latitude\":37.2}}";
	}

	private static final class BlockingBodyRequest extends MockHttpServletRequest {

		private final CountDownLatch readStarted = new CountDownLatch(1);
		private final CountDownLatch readStopped = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private volatile boolean finished;

		private BlockingBodyRequest() {
			super("POST", "/api/v2/saved-place-walking-routes");
			setContentType("application/json");
		}

		@Override
		public ServletInputStream getInputStream() {
			return new ServletInputStream() {
				@Override
				public int read() throws IOException {
					readStarted.countDown();
					try {
						release.await();
						return -1;
					}
					catch (InterruptedException interrupted) {
						Thread.currentThread().interrupt();
						throw new IOException("cancelled synthetic slow body", interrupted);
					}
					finally {
						finished = true;
						readStopped.countDown();
					}
				}

				@Override
				public boolean isFinished() {
					return finished;
				}

				@Override
				public boolean isReady() {
					return true;
				}

				@Override
				public void setReadListener(ReadListener listener) {
					throw new UnsupportedOperationException("blocking synthetic test stream");
				}

				@Override
				public void close() {
					release.countDown();
				}
			};
		}

		private boolean awaitStarted() throws InterruptedException {
			return this.readStarted.await(1, TimeUnit.SECONDS);
		}

		private boolean awaitStopped() throws InterruptedException {
			return this.readStopped.await(1, TimeUnit.SECONDS);
		}
	}

	private static void assertProblem(
			ResponseEntity<byte[]> response, int status, String code, boolean retryable) {
		assertThat(response.getStatusCode().value()).isEqualTo(status);
		assertThat(response.getHeaders().getCacheControl()).isEqualTo(
				"private, no-store, max-age=0");
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
				.isEqualTo("{\"type\":\"https://pinpop.example/problems/saved-place-walking-route\","
						+ "\"title\":\"Saved place walking route request failed\","
						+ "\"status\":" + status + ",\"code\":\"" + code + "\","
						+ "\"retryable\":" + retryable + "}");
	}
}
