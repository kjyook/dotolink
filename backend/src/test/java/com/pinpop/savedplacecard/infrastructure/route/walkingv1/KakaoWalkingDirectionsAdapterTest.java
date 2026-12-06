package com.pinpop.savedplacecard.infrastructure.route.walkingv1;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.savedplacecard.application.port.out.route.walkingv1.WalkingDirectionsProvider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KakaoWalkingDirectionsAdapterTest {

	private HttpServer server;
	private final AtomicInteger calls = new AtomicInteger();
	private final AtomicInteger droppedCalls = new AtomicInteger();
	private final AtomicInteger redirectedCalls = new AtomicInteger();
	private final AtomicReference<Response> next = new AtomicReference<>();
	private final AtomicReference<String> query = new AtomicReference<>();
	private final AtomicBoolean authorized = new AtomicBoolean();
	private final AtomicBoolean acceptsJson = new AtomicBoolean();

	@BeforeEach
	void start() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/v2/routing/walk", this::respond);
		this.server.createContext("/drop", exchange -> {
			this.droppedCalls.incrementAndGet();
			exchange.close();
		});
		this.server.createContext("/redirected", exchange -> {
			this.redirectedCalls.incrementAndGet();
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});
		this.server.start();
	}

	@AfterEach
	void stop() {
		if (this.server != null) this.server.stop(0);
	}

    @Test
    void observesWalkingDispatchOutcomeAndKnownRequestsWithMissingPrice() {
        try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture();
                var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER).build()) {
            var adapter = new KakaoWalkingDirectionsAdapter(client,
                URI.create("http://127.0.0.1:" + this.server.getAddress().getPort() + "/v2/routing/walk"),
                "offline-key", 64, 20_000,
                metrics.observer(com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver.class, "kakao"));
            adapter.find(command(() -> true));
            assertThat(metrics.count("pinpop.provider.dispatches")).isZero();
            this.next.set(new Response(200, fixture()));
            assertThat(adapter.find(command(() -> false))).isInstanceOf(WalkingDirectionsProvider.Result.InternalError.class);
            this.next.set(new Response(429, "{}"));
            adapter.find(command(() -> false));
            assertThat(metrics.count("pinpop.provider.dispatches", "operation", "walking_route")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.attempt.results", "outcome", "invalid_response")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.attempt.results", "outcome", "http_error")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.usage.units", "unit", "request")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.cost.observations", "state", "missing_price")).isEqualTo(2);
        }
    }

	@Test
	void sendsTheOfficialOneCallWireAndParsesOnlyBoundedOrderedGeometry() {
		this.next.set(new Response(200, fixture()));
		KakaoWalkingDirectionsAdapter adapter = adapter(1_048_576, 20_000);

		WalkingDirectionsProvider.Result result = adapter.find(command(() -> false));

		assertThat(result).isInstanceOf(WalkingDirectionsProvider.Result.Route.class);
		var route = (WalkingDirectionsProvider.Result.Route) result;
		assertThat(route.distanceMeters()).isEqualTo(1234);
		assertThat(route.durationSeconds()).isEqualTo(987);
		assertThat(route.coordinates()).hasSize(3);
		assertThat(route.coordinates().getFirst().longitude()).isEqualTo(127.1);
		assertThat(this.calls).hasValue(1);
		assertThat(this.query).hasValue("start_x=127.1&start_y=37.2"
				+ "&end_x=127.2&end_y=37.3"
				+ "&input_coord=WGS84&output_coord=WGS84&route_mode=SHORTEST");
		assertThat(this.authorized.get()).isTrue();
		assertThat(this.acceptsJson.get()).isTrue();
	}

	@Test
	void publicConstructionFixesTheProductionEndpoint() {
		assertThat(java.util.Arrays.stream(KakaoWalkingDirectionsAdapter.class.getConstructors())
                .map(constructor -> java.util.List.of(constructor.getParameterTypes())).toList())
                .containsExactlyInAnyOrder(
                    java.util.List.of(HttpClient.class, String.class, int.class, int.class),
                    java.util.List.of(HttpClient.class, String.class, int.class, int.class,
                        com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver.class));
        assertThat(KakaoWalkingDirectionsAdapter.class.getConstructors())
                .allSatisfy(constructor -> assertThat(constructor.getParameterTypes()).doesNotContain(URI.class));
	}

	@Test
	void mapsDocumentedAndClosedFailuresWithoutRetryOrRedirect() {
		KakaoWalkingDirectionsAdapter adapter = adapter(1_048_576, 20_000);

		assertOne(adapter, 200, "{\"status\":\"ROUTE_RESULT_NOT_FOUND\"}",
				WalkingDirectionsProvider.Result.NoPath.class);
		assertOne(adapter, 200, "{\"status\":\"SAME_POINT\"}",
				WalkingDirectionsProvider.Result.NoPath.class);
		assertOne(adapter, 400, "{}",
				WalkingDirectionsProvider.Result.InternalError.class);
		assertOne(adapter, 429, "{}",
				WalkingDirectionsProvider.Result.ProviderQuotaExceeded.class);
		assertOne(adapter, 503, "{}",
				WalkingDirectionsProvider.Result.TemporarilyUnavailable.class);
		assertOne(adapter, 401, "{}",
				WalkingDirectionsProvider.Result.InternalError.class);
		assertOne(adapter, 200, "{\"status\":\"OK\"}",
				WalkingDirectionsProvider.Result.InternalError.class);
		assertOne(adapter, 200, "{\"status\":\"FUTURE_STATUS\"}",
				WalkingDirectionsProvider.Result.InternalError.class);

		int before = this.calls.get();
		this.next.set(new Response(302, ""));
		WalkingDirectionsProvider.Result redirected = adapter.find(command(() -> false));
		assertThat(redirected).isInstanceOf(WalkingDirectionsProvider.Result.InternalError.class);
		assertThat(this.calls).hasValue(before + 1);
		assertThat(this.redirectedCalls).hasValue(0);
	}

	@Test
	void rejectsConfiguredBodyAndGeometryBoundsAndHonorsPreDispatchCancellation() {
		this.next.set(new Response(200, fixture()));
		assertThat(adapter(64, 20_000).find(command(() -> false)))
				.isInstanceOf(WalkingDirectionsProvider.Result.InternalError.class);
		assertThat(this.calls).hasValue(1);

		this.next.set(new Response(200, fixture()));
		assertThat(adapter(1_048_576, 2).find(command(() -> false)))
				.isInstanceOf(WalkingDirectionsProvider.Result.InternalError.class);
		assertThat(this.calls).hasValue(2);

		assertThat(adapter(1_048_576, 20_000).find(command(() -> true)))
				.isInstanceOf(WalkingDirectionsProvider.Result.TemporarilyUnavailable.class);
		assertThat(this.calls).hasValue(2);
	}

	@Test
	void rejectsMalformedMapsGeometryAndMetricsWithoutLeakingProviderPayload() {
		KakaoWalkingDirectionsAdapter adapter = adapter(1_048_576, 20_000);
		for (String invalid : new String[] {
			"{\"status\":\"OK\",\"route\":{\"properties\":{\"totalDistance\":-1,"
					+ "\"totalTime\":1},\"legs\":[{\"steps\":[{\"path\":{\"points\":[[127.1,37.2],[127.2,37.3]]}}]}]}}",
			"{\"status\":\"OK\",\"route\":{\"properties\":{\"totalDistance\":1,"
					+ "\"totalTime\":1.5},\"legs\":[{\"steps\":[{\"path\":{\"points\":[[127.1,37.2],[127.2,37.3]]}}]}]}}",
			"{\"status\":\"OK\",\"route\":{\"properties\":{\"totalDistance\":1,"
					+ "\"totalTime\":1},\"legs\":[{\"steps\":[{\"path\":{\"points\":[[37.2,127.1],[127.2,37.3]]}}]}]}}",
			"{\"status\":\"OK\",\"route\":{\"properties\":{\"totalDistance\":1,"
					+ "\"totalTime\":1},\"legs\":[{\"steps\":[{\"path\":{\"points\":[[127.1,37.2,9],[127.2,37.3]]}}]}]}}",
			"{\"status\":\"OK\",\"route\":{\"properties\":{\"totalDistance\":1,"
					+ "\"totalTime\":1},\"legs\":[{\"steps\":[{\"path\":{\"points\":[[127.1,37.2]]}}]}]}}",
			"{\"status\":\"OK\",\"status\":\"ROUTE_RESULT_NOT_FOUND\"}"
		}) {
			assertThat(adapter.decodeResponse(200,
					invalid.getBytes(StandardCharsets.UTF_8), command(() -> false)))
					.as(invalid).isInstanceOf(WalkingDirectionsProvider.Result.InternalError.class);
		}
	}

	@Test
	void preservesRateAndTemporaryCategoriesWhenAnErrorBodyExceedsTheBound() {
		KakaoWalkingDirectionsAdapter adapter = adapter(64, 20_000);
		String oversized = "x".repeat(128);

		assertOne(adapter, 429, oversized,
				WalkingDirectionsProvider.Result.ProviderQuotaExceeded.class);
		assertOne(adapter, 408, oversized,
				WalkingDirectionsProvider.Result.TemporarilyUnavailable.class);
		assertOne(adapter, 503, oversized,
				WalkingDirectionsProvider.Result.TemporarilyUnavailable.class);
		assertOne(adapter, 200, oversized,
				WalkingDirectionsProvider.Result.InternalError.class);
	}

	@Test
	void bodyCompleteAndMidGeometryCancellationRemainTemporary() {
		KakaoWalkingDirectionsAdapter adapter = adapter(1_048_576, 20_000);
		byte[] body = fixture().getBytes(StandardCharsets.UTF_8);

		assertThat(adapter.decodeResponse(200, body, command(() -> true)))
				.isInstanceOf(WalkingDirectionsProvider.Result.TemporarilyUnavailable.class);

		AtomicInteger checksRemaining = new AtomicInteger(20);
		WalkingDirectionsProvider.Request duringGeometry = command(
				() -> checksRemaining.decrementAndGet() <= 0);
		assertThat(adapter.decodeResponse(200,
				manyCoordinates(100).getBytes(StandardCharsets.UTF_8), duringGeometry))
				.isInstanceOf(WalkingDirectionsProvider.Result.TemporarilyUnavailable.class);
	}

	@Test
	void startupPropertyKeepsAConnectionDropToOneJdkAttempt() throws Exception {
		URI endpoint = URI.create("http://127.0.0.1:"
				+ this.server.getAddress().getPort() + "/drop");
		String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
		Process process = new ProcessBuilder(
				java,
				"-Djdk.httpclient.disableRetryConnect=true",
				"-Djdk.httpclient.redirects.retrylimit=1",
				"-cp", System.getProperty("java.class.path"),
				KakaoWalkingDirectionsRetryProbe.class.getName(),
				endpoint.toString())
				.redirectErrorStream(true)
				.start();

		boolean finished = process.waitFor(10, TimeUnit.SECONDS);
		if (!finished) {
			process.destroyForcibly();
			process.waitFor(5, TimeUnit.SECONDS);
		}
		String output = new String(process.getInputStream().readAllBytes(),
				StandardCharsets.UTF_8);
		assertThat(finished).as(output).isTrue();
		assertThat(process.exitValue()).as(output).isZero();
		assertThat(this.droppedCalls).hasValue(1);
	}

	private void assertOne(
			KakaoWalkingDirectionsAdapter adapter,
			int status,
			String body,
			Class<? extends WalkingDirectionsProvider.Result> expected) {
		int before = this.calls.get();
		this.next.set(new Response(status, body));
		assertThat(adapter.find(command(() -> false))).isInstanceOf(expected);
		assertThat(this.calls).hasValue(before + 1);
	}

	private KakaoWalkingDirectionsAdapter adapter(int bodyCap, int geometryCap) {
		String ephemeralTestCredential = UUID.randomUUID().toString();
		return new KakaoWalkingDirectionsAdapter(
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
						.followRedirects(HttpClient.Redirect.NEVER).build(),
				URI.create("http://127.0.0.1:" + this.server.getAddress().getPort()
						+ "/v2/routing/walk"),
				ephemeralTestCredential, bodyCap, geometryCap);
	}

	private static String manyCoordinates(int count) {
		StringBuilder points = new StringBuilder();
		for (int index = 0; index < count; index++) {
			if (index > 0) points.append(',');
			points.append("[127.").append(index % 10).append(",37.")
					.append(index % 10).append(']');
		}
		return "{\"status\":\"OK\",\"route\":{\"properties\":{"
				+ "\"totalDistance\":1234,\"totalTime\":987},\"legs\":[{"
				+ "\"steps\":[{\"path\":{\"points\":[" + points + "]}}]}]}}";
	}

	private static WalkingDirectionsProvider.Request command(
			WalkingDirectionsProvider.CancellationSignal cancellation) {
		return new WalkingDirectionsProvider.Request(
				127.1, 37.2, 127.2, 37.3,
				System.nanoTime() + Duration.ofSeconds(5).toNanos(), cancellation);
	}

	private void respond(HttpExchange exchange) throws IOException {
		this.calls.incrementAndGet();
		this.query.set(exchange.getRequestURI().getRawQuery());
		String authorization = exchange.getRequestHeaders().getFirst("Authorization");
		this.authorized.set(authorization != null && authorization.startsWith("KakaoAK ")
				&& authorization.length() > "KakaoAK ".length());
		this.acceptsJson.set("application/json".equals(
				exchange.getRequestHeaders().getFirst("Accept")));
		Response response = this.next.get();
		if (response.status() == 302) {
			exchange.getResponseHeaders().set("Location", "/redirected");
		}
		byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(response.status(), body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

	private static String fixture() {
		try (InputStream stream = KakaoWalkingDirectionsAdapterTest.class.getResourceAsStream(
				"/saved-place-walking-route/synthetic-kakao-maps-walking-success-v2.json")) {
			if (stream == null) throw new IllegalStateException("synthetic fixture is missing");
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException failure) {
			throw new IllegalStateException("synthetic fixture cannot be read", failure);
		}
	}

	private record Response(int status, String body) {
	}
}
