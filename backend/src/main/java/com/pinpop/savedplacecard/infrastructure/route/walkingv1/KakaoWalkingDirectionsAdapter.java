package com.pinpop.savedplacecard.infrastructure.route.walkingv1;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLException;

import com.pinpop.savedplacecard.application.port.out.route.walkingv1.WalkingDirectionsProvider;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** One-call, no-redirect Kakao Maps walking-route adapter. */
public final class KakaoWalkingDirectionsAdapter implements WalkingDirectionsProvider {

	private static final Set<String> NO_PATH_STATUSES = Set.of(
			"SAME_POINT", "START_LINK_NOT_FOUND", "END_LINK_NOT_FOUND",
			"TOO_MANY_SEARCH_LINK", "TOO_FAR_AWAY", "ROUTE_RESULT_NOT_FOUND");
	private static final long JAVASCRIPT_SAFE_INTEGER_MAX = 9_007_199_254_740_991L;
	private static final long POLL_MILLIS = 20L;
	private static final String DISABLE_RETRY_CONNECT =
			"jdk.httpclient.disableRetryConnect";
	private static final String REDIRECT_RETRY_LIMIT =
			"jdk.httpclient.redirects.retrylimit";
	private static final URI PRODUCTION_ENDPOINT = URI.create(
			"https://dapi.kakao.com/v2/routing/walk");

	private com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver usageObserver = com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver.noop();
	private final HttpClient client;
	private final URI endpoint;
	private final String key;
	private final int bodyMaxBytes;
	private final int geometryCoordinateMax;
	private final ObjectMapper json = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
			.build();

	public KakaoWalkingDirectionsAdapter(
			HttpClient client,
			String key,
			int bodyMaxBytes,
			int geometryCoordinateMax) {
		this(client, PRODUCTION_ENDPOINT, key, bodyMaxBytes, geometryCoordinateMax, false);
		if (!Boolean.getBoolean(DISABLE_RETRY_CONNECT)
				|| Integer.getInteger(REDIRECT_RETRY_LIMIT, -1) != 1) {
			throw new IllegalArgumentException(
					"walking route client automatic retries must be disabled");
		}
	}

	public KakaoWalkingDirectionsAdapter(HttpClient client, String key, int bodyMaxBytes, int geometryCoordinateMax,
			com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver observer) {
		this(client,key,bodyMaxBytes,geometryCoordinateMax);
		this.usageObserver = com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver.safe(observer);
		this.usageObserver.activate("walking_route","none");
	}

	KakaoWalkingDirectionsAdapter(HttpClient client, URI endpoint, String key, int bodyMaxBytes, int geometryCoordinateMax,
			com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver observer) {
		this(client,endpoint,key,bodyMaxBytes,geometryCoordinateMax);
		this.usageObserver = com.pinpop.savedplacecard.application.port.out.route.walkingv1.ProviderUsageObserver.safe(observer);
		this.usageObserver.activate("walking_route","none");
	}

	/** Package-private loopback seam used only by repository tests. */
	KakaoWalkingDirectionsAdapter(
			HttpClient client,
			URI testEndpoint,
			String key,
			int bodyMaxBytes,
			int geometryCoordinateMax) {
		this(client, testEndpoint, key, bodyMaxBytes, geometryCoordinateMax, true);
	}

	private KakaoWalkingDirectionsAdapter(
			HttpClient client,
			URI endpoint,
			String key,
			int bodyMaxBytes,
			int geometryCoordinateMax,
			boolean testLoopback) {
		this.client = Objects.requireNonNull(client, "client");
		if (client.followRedirects() != HttpClient.Redirect.NEVER) {
			throw new IllegalArgumentException("walking route client must refuse redirects");
		}
		if (client.version() != HttpClient.Version.HTTP_1_1) {
			throw new IllegalArgumentException("walking route client must use HTTP/1.1");
		}
		this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
		if (testLoopback ? !loopback(endpoint) : !PRODUCTION_ENDPOINT.equals(endpoint)) {
			throw new IllegalArgumentException(
					testLoopback ? "walking route test endpoint must be loopback"
							: "walking route production endpoint is fixed");
		}
		if (key == null || key.isBlank() || key.contains("\r") || key.contains("\n")) {
			throw new IllegalArgumentException("walking route credential is invalid");
		}
		if (bodyMaxBytes <= 0 || geometryCoordinateMax < 2) {
			throw new IllegalArgumentException("walking route response bounds are invalid");
		}
		this.key = key;
		this.bodyMaxBytes = bodyMaxBytes;
		this.geometryCoordinateMax = geometryCoordinateMax;
	}

	@Override
	public Result find(Request command) {
		Objects.requireNonNull(command, "command");
		if (!coordinate(command.originLongitude(), -180, 180)
				|| !coordinate(command.originLatitude(), -90, 90)
				|| !coordinate(command.destinationLongitude(), -180, 180)
				|| !coordinate(command.destinationLatitude(), -90, 90)) {
			return new Result.InternalError();
		}
		long remaining = command.deadlineNanos() - System.nanoTime();
		if (remaining <= 0 || command.cancellation().isCancelled()
				|| Thread.currentThread().isInterrupted()) {
			return new Result.TemporarilyUnavailable();
		}
		HttpRequest request;
		try {
			request = HttpRequest.newBuilder(uri(command))
					.timeout(Duration.ofNanos(remaining))
					.header("Accept", "application/json")
					.header("Authorization", "KakaoAK " + this.key)
					.GET().build();
		}
		catch (RuntimeException failure) {
			return new Result.InternalError();
		}

		var observation = this.usageObserver.open("walking_route","none");
		CompletableFuture<HttpResponse<byte[]>> exchange;
		observation.dispatched();
		try { exchange = this.client.sendAsync(request, responseInfo -> boundedSubscriber(responseInfo, this.bodyMaxBytes)); }
		catch (RuntimeException failed) {
			observation.result("transport_error");
			observation.usage(java.util.Map.of("request", java.math.BigDecimal.ONE),true,null,null);
			throw failed;
		}
		String observedOutcome = "transport_error";
		try {
			HttpResponse<byte[]> response = await(exchange, command);
			if (response == null) {
				observedOutcome = command.cancellation().isCancelled() ? "cancelled" : "timeout";
				return new Result.TemporarilyUnavailable();
			}
			Result result = decodeResponse(response.statusCode(), response.body(), command);
			observedOutcome = response.statusCode()<200 || response.statusCode()>299 ? "http_error"
					: result instanceof Result.Route || result instanceof Result.NoPath ? "success"
					: command.cancellation().isCancelled() || Thread.currentThread().isInterrupted() ? "cancelled"
					: command.deadlineNanos()-System.nanoTime()<=0 ? "timeout" : "invalid_response";
			return result;
		}
		catch (InterruptedException failure) {
			observedOutcome = "cancelled";
			Thread.currentThread().interrupt();
			exchange.cancel(true);
			return new Result.TemporarilyUnavailable();
		}
		catch (ExecutionException | CompletionException failure) {
			observedOutcome = observedFailure(failure);
			return transportFailure(failure);
		}
		catch (RuntimeException failure) {
			observedOutcome = "invalid_response";
			return new Result.InternalError();
		} finally {
			observation.result(observedOutcome);
			observation.usage(java.util.Map.of("request", java.math.BigDecimal.ONE),true,null,null);
		}
	}

	private HttpResponse<byte[]> await(
			CompletableFuture<HttpResponse<byte[]>> exchange, Request command)
			throws InterruptedException, ExecutionException {
		while (true) {
			if (command.cancellation().isCancelled()) {
				exchange.cancel(true);
				return null;
			}
			long remaining = command.deadlineNanos() - System.nanoTime();
			if (remaining <= 0) {
				exchange.cancel(true);
				return null;
			}
			long waitMillis = Math.max(1L, Math.min(
					POLL_MILLIS, TimeUnit.NANOSECONDS.toMillis(remaining)));
			try {
				return exchange.get(waitMillis, TimeUnit.MILLISECONDS);
			}
			catch (TimeoutException notReady) {
				// Poll only for caller cancellation and the one absolute deadline.
			}
		}
	}

	Result decodeResponse(int status, byte[] body, Request command) {
		Objects.requireNonNull(body, "body");
		Objects.requireNonNull(command, "command");
		if (terminal(command)) return new Result.TemporarilyUnavailable();
		try {
			if (status == 429) return new Result.ProviderQuotaExceeded();
			if (status == 408 || status >= 500 && status <= 599) {
				return new Result.TemporarilyUnavailable();
			}
			if (status < 200 || status > 299) return new Result.InternalError();
			JsonNode root = parse(body, command);
			JsonNode resultStatus = root == null ? null : root.get("status");
			if (resultStatus == null || !resultStatus.isString()) {
				return new Result.InternalError();
			}
			if (NO_PATH_STATUSES.contains(resultStatus.stringValue())) return new Result.NoPath();
			if (!"OK".equals(resultStatus.stringValue())) return new Result.InternalError();
			return successfulRoute(root.get("route"), command);
		}
		catch (ParsingCancelled cancelled) {
			return new Result.TemporarilyUnavailable();
		}
	}

	private Result successfulRoute(JsonNode route, Request command) {
		if (terminal(command)) return new Result.TemporarilyUnavailable();
		JsonNode properties = route == null ? null : route.get("properties");
		Long distance = nonnegativeSafeInteger(properties, "totalDistance");
		Long duration = nonnegativeSafeInteger(properties, "totalTime");
		JsonNode legs = route == null ? null : route.get("legs");
		if (distance == null || duration == null || legs == null || !legs.isArray()
				|| legs.isEmpty()) {
			return new Result.InternalError();
		}
		List<Coordinate> coordinates = new ArrayList<>();
		for (JsonNode leg : legs) {
			if (terminal(command)) return new Result.TemporarilyUnavailable();
			JsonNode steps = leg == null ? null : leg.get("steps");
			if (steps == null || !steps.isArray() || steps.isEmpty()) {
				return new Result.InternalError();
			}
			for (JsonNode step : steps) {
				if (terminal(command)) return new Result.TemporarilyUnavailable();
				JsonNode path = step == null ? null : step.get("path");
				JsonNode points = path == null ? null : path.get("points");
				if (points == null || !points.isArray() || points.isEmpty()) {
					return new Result.InternalError();
				}
				for (JsonNode point : points) {
					if (terminal(command)) {
						return new Result.TemporarilyUnavailable();
					}
					if (coordinates.size() >= this.geometryCoordinateMax) {
						return new Result.InternalError();
					}
					if (point == null || !point.isArray() || point.size() != 2) {
						return new Result.InternalError();
					}
					Double longitude = coordinate(point.get(0), -180, 180);
					Double latitude = coordinate(point.get(1), -90, 90);
					if (longitude == null || latitude == null) {
						return new Result.InternalError();
					}
					coordinates.add(new Coordinate(longitude, latitude));
				}
			}
		}
		if (terminal(command)) return new Result.TemporarilyUnavailable();
		return coordinates.size() >= 2
				? new Result.Route(distance, duration, coordinates)
				: new Result.InternalError();
	}

	private JsonNode parse(byte[] body, Request command) {
		if (terminal(command)) throw new ParsingCancelled();
		try (JsonParser parser = this.json.createParser(
				new CancellationAwareInputStream(body, command))) {
			if (parser.nextToken() == null) return null;
			JsonNode root = this.json.readTree(parser);
			if (terminal(command)) throw new ParsingCancelled();
			boolean complete = parser.nextToken() == null;
			if (terminal(command)) throw new ParsingCancelled();
			return complete && root != null && root.isObject() ? root : null;
		}
		catch (JacksonException failure) {
			if (causedByCancellation(failure)) throw new ParsingCancelled();
			return null;
		}
	}

	private static boolean causedByCancellation(Throwable failure) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			if (current instanceof ParsingCancelledIOException) return true;
			if (current.getCause() == current) break;
		}
		return false;
	}

	private static boolean terminal(Request command) {
		return command.cancellation().isCancelled()
				|| command.deadlineNanos() - System.nanoTime() <= 0
				|| Thread.currentThread().isInterrupted();
	}

	private static Long nonnegativeSafeInteger(JsonNode object, String field) {
		JsonNode value = object == null ? null : object.get(field);
		if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) return null;
		long number = value.longValue();
		return number >= 0 && number <= JAVASCRIPT_SAFE_INTEGER_MAX
				? number : null;
	}

	private static Double coordinate(JsonNode value, double minimum, double maximum) {
		if (value == null || !value.isNumber()) return null;
		double number = value.doubleValue();
		return Double.isFinite(number)
				&& Double.doubleToRawLongBits(number) != Double.doubleToRawLongBits(-0.0d)
				&& number >= minimum && number <= maximum ? number : null;
	}

	private static String observedFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof BodyTooLarge tooLarge) return tooLarge.status < 200 || tooLarge.status > 299 ? "http_error" : "invalid_response";
            if (current instanceof HttpTimeoutException) return "timeout";
            if (current.getCause() == current) break;
        }
        return "transport_error";
    }

	private static Result transportFailure(Throwable failure) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			if (current instanceof BodyTooLarge tooLarge) {
				return oversizedBody(tooLarge.status);
			}
			if (current instanceof HttpTimeoutException || current instanceof ConnectException
					|| current instanceof UnknownHostException || current instanceof SSLException
					|| current instanceof java.io.IOException) {
				return new Result.TemporarilyUnavailable();
			}
			if (current.getCause() == current) break;
		}
		return new Result.InternalError();
	}

	private static Result oversizedBody(int status) {
		if (status == 429) return new Result.ProviderQuotaExceeded();
		if (status == 408 || status >= 500 && status <= 599) {
			return new Result.TemporarilyUnavailable();
		}
		return new Result.InternalError();
	}

	private URI uri(Request command) {
		String query = "?start_x=" + decimal(command.originLongitude())
				+ "&start_y=" + decimal(command.originLatitude())
				+ "&end_x=" + decimal(command.destinationLongitude())
				+ "&end_y=" + decimal(command.destinationLatitude())
				+ "&input_coord=WGS84&output_coord=WGS84&route_mode=SHORTEST";
		return URI.create(this.endpoint.toString() + query);
	}

	private static String decimal(double value) {
		if (!Double.isFinite(value)) throw new IllegalArgumentException("coordinate is not finite");
		return value == 0.0d ? "0"
				: BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
	}

	private static boolean coordinate(double value, double minimum, double maximum) {
		return Double.isFinite(value)
				&& Double.doubleToRawLongBits(value) != Double.doubleToRawLongBits(-0.0d)
				&& value >= minimum && value <= maximum;
	}

	private static boolean loopback(URI endpoint) {
		String host = endpoint.getHost();
		return endpoint.isAbsolute() && endpoint.getRawQuery() == null
				&& endpoint.getUserInfo() == null && endpoint.getFragment() == null
				&& ("127.0.0.1".equals(host) || "::1".equals(host)
						|| "localhost".equalsIgnoreCase(host));
	}

	private static HttpResponse.BodySubscriber<byte[]> boundedSubscriber(
			HttpResponse.ResponseInfo response, int capBytes) {
		try {
			OptionalLong length = response.headers().firstValueAsLong("Content-Length");
			if (length.isPresent() && length.getAsLong() > capBytes) {
				return BoundedBodySubscriber.rejected(response.statusCode());
			}
			return new BoundedBodySubscriber(capBytes, response.statusCode());
		}
		catch (RuntimeException failure) {
			return BoundedBodySubscriber.rejected(response.statusCode());
		}
	}

	private static final class BoundedBodySubscriber
			implements HttpResponse.BodySubscriber<byte[]> {

		private final int capBytes;
		private final int status;
		private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		private final CompletableFuture<byte[]> body = new CompletableFuture<>();
		private Flow.Subscription subscription;
		private int received;
		private boolean terminal;

		private BoundedBodySubscriber(int capBytes, int status) {
			this.capBytes = capBytes;
			this.status = status;
		}

		static BoundedBodySubscriber rejected(int status) {
			BoundedBodySubscriber subscriber = new BoundedBodySubscriber(0, status);
			subscriber.terminal = true;
			subscriber.body.completeExceptionally(new BodyTooLarge(status));
			return subscriber;
		}

		@Override
		public CompletionStage<byte[]> getBody() {
			return this.body;
		}

		@Override
		public synchronized void onSubscribe(Flow.Subscription value) {
			if (this.terminal || this.subscription != null) {
				value.cancel();
				return;
			}
			this.subscription = value;
			value.request(Long.MAX_VALUE);
		}

		@Override
		public synchronized void onNext(List<ByteBuffer> items) {
			if (this.terminal) return;
			for (ByteBuffer item : items) {
				int length = item.remaining();
				if ((long) this.received + length > this.capBytes) {
					this.terminal = true;
					this.subscription.cancel();
					this.body.completeExceptionally(new BodyTooLarge(this.status));
					return;
				}
				byte[] chunk = new byte[length];
				item.get(chunk);
				this.buffer.writeBytes(chunk);
				this.received += length;
			}
		}

		@Override
		public synchronized void onError(Throwable failure) {
			if (this.terminal) return;
			this.terminal = true;
			this.body.completeExceptionally(failure);
		}

		@Override
		public synchronized void onComplete() {
			if (this.terminal) return;
			this.terminal = true;
			this.body.complete(this.buffer.toByteArray());
		}
	}

	private static final class CancellationAwareInputStream extends FilterInputStream {

		private final Request command;

		private CancellationAwareInputStream(byte[] body, Request command) {
			super(new ByteArrayInputStream(body));
			this.command = command;
		}

		@Override
		public int read() throws IOException {
			ensureActive();
			int value = super.read();
			ensureActive();
			return value;
		}

		@Override
		public int read(byte[] target, int offset, int length) throws IOException {
			ensureActive();
			int count = super.read(target, offset, length);
			ensureActive();
			return count;
		}

		@Override
		public long skip(long count) throws IOException {
			ensureActive();
			long skipped = super.skip(count);
			ensureActive();
			return skipped;
		}

		private void ensureActive() throws ParsingCancelledIOException {
			if (terminal(this.command)) throw new ParsingCancelledIOException();
		}
	}

	private static final class BodyTooLarge extends RuntimeException {

		private final int status;

		private BodyTooLarge(int status) {
			this.status = status;
		}
	}

	private static final class ParsingCancelled extends RuntimeException {
	}

	private static final class ParsingCancelledIOException extends IOException {
	}
}
