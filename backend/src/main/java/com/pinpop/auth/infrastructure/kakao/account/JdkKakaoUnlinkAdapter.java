package com.pinpop.auth.infrastructure.kakao.account;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Exact bounded Admin-key Kakao unlink adapter with compression disabled. */
public final class JdkKakaoUnlinkAdapter implements KakaoUnlinkPort {

	public static final URI ENDPOINT = URI.create("https://kapi.kakao.com/v1/user/unlink");

	private static final int BODY_CAP = 16 * 1024;

	private final ObjectMapper mapper = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

	private final HttpClient client;

	private final String adminKey;

	private final URI endpoint;

	public JdkKakaoUnlinkAdapter(HttpClient client, String adminKey) {
		this(client, adminKey, ENDPOINT);
	}

	JdkKakaoUnlinkAdapter(HttpClient client, String adminKey, URI endpoint) {
		if (client == null || adminKey == null || adminKey.isEmpty()
				|| !adminKey.chars().allMatch(character -> character >= 0x21 && character <= 0x7e)) {
			throw new IllegalArgumentException("invalid Kakao Admin key configuration");
		}
		if (endpoint == null || !(ENDPOINT.equals(endpoint)
				|| "http".equals(endpoint.getScheme()) && endpoint.getHost() != null
						&& ("127.0.0.1".equals(endpoint.getHost())
								|| "localhost".equals(endpoint.getHost())
								|| "[::1]".equals(endpoint.getHost())
								|| "::1".equals(endpoint.getHost()))
						&& "/v1/user/unlink".equals(endpoint.getPath())
						&& endpoint.getQuery() == null && endpoint.getFragment() == null)) {
			throw new IllegalArgumentException("invalid Kakao unlink endpoint");
		}
		this.client = client;
		this.adminKey = adminKey;
		this.endpoint = endpoint;
	}

	@Override
	public Result unlink(CanonicalKakaoSubject subject, Duration timeout) {
		if (timeout == null || timeout.isZero() || timeout.isNegative()) {
			return Result.PROVIDER_UNAVAILABLE;
		}
		Duration effectiveTimeout = timeout.compareTo(MAX_TIMEOUT) > 0
				? MAX_TIMEOUT : timeout;
		String body = "target_id_type=user_id&target_id=" + subject.value();
		HttpRequest request = HttpRequest.newBuilder(this.endpoint)
				.timeout(effectiveTimeout)
				.header("Authorization", "KakaoAK " + this.adminKey)
				.header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
				.header("Accept", "application/json")
				.header("Accept-Encoding", "identity")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		CompletableFuture<HttpResponse<byte[]>> pending =
				this.client.sendAsync(request, this::bodyHandler);
		try {
			HttpResponse<byte[]> response = pending
					.get(effectiveTimeout.toNanos(), TimeUnit.NANOSECONDS);
			return classify(response.statusCode(), response.body(), subject);
		}
		catch (InterruptedException failure) {
			pending.cancel(true);
			Thread.currentThread().interrupt();
			return Result.PROVIDER_UNAVAILABLE;
		}
		catch (IOException | TimeoutException failure) {
			pending.cancel(true);
			return Result.PROVIDER_UNAVAILABLE;
		}
		catch (ExecutionException failure) {
			return isTransport(failure.getCause())
					? Result.PROVIDER_UNAVAILABLE : Result.PROVIDER_UNEXPECTED;
		}
		catch (RuntimeException failure) {
			return Result.PROVIDER_UNEXPECTED;
		}
	}

	private HttpResponse.BodySubscriber<byte[]> bodyHandler(HttpResponse.ResponseInfo response) {
		if (response.statusCode() == 429 || response.statusCode() >= 500) {
			return BoundedResponseSubscriber.discarding(BODY_CAP);
		}
		if (!encodingAllowed(response.headers().allValues("Content-Encoding"))
				|| !jsonMediaType(response.headers().allValues("Content-Type"))) {
			return BoundedResponseSubscriber.rejecting();
		}
		List<String> lengths = response.headers().allValues("Content-Length");
		if (lengths.size() > 1) {
			return BoundedResponseSubscriber.rejecting();
		}
		if (!lengths.isEmpty()) {
			try {
				OptionalLong length = response.headers().firstValueAsLong("Content-Length");
				if (length.isEmpty() || length.getAsLong() < 0
						|| length.getAsLong() > BODY_CAP) {
					return BoundedResponseSubscriber.rejecting();
				}
			}
			catch (NumberFormatException failure) {
				return BoundedResponseSubscriber.rejecting();
			}
		}
		return new BoundedResponseSubscriber(BODY_CAP);
	}

	private Result classify(int status, byte[] bytes, CanonicalKakaoSubject subject)
			throws IOException {
		if (status == 429 || status >= 500) {
			return Result.PROVIDER_UNAVAILABLE;
		}
		JsonNode root;
		try (var parser = this.mapper.createParser(bytes)) {
			root = this.mapper.readTree(parser);
			if (root == null || !root.isObject() || parser.nextToken() != null) {
				return Result.PROVIDER_UNEXPECTED;
			}
		}
		if (status == 200 && fields(root).equals(Set.of("id"))) {
			JsonNode id = root.get("id");
			return id != null && id.isIntegralNumber() && id.canConvertToLong()
					&& id.asLong() > 0 && Long.toString(id.asLong()).equals(subject.value())
					? Result.COMPLETED : Result.PROVIDER_UNEXPECTED;
		}
		if (status == 400 && (fields(root).equals(Set.of("code"))
				|| fields(root).equals(Set.of("code", "msg")))) {
			JsonNode code = root.get("code");
			JsonNode message = root.get("msg");
			boolean validMessage = message == null || message.isTextual()
					&& message.asText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 1024;
			return code != null && code.isIntegralNumber() && code.canConvertToInt()
					&& code.asInt() == -101 && validMessage
					? Result.COMPLETED : Result.PROVIDER_UNEXPECTED;
		}
		return Result.PROVIDER_UNEXPECTED;
	}

	private static boolean encodingAllowed(List<String> values) {
		return values.isEmpty() || values.size() == 1
				&& !values.get(0).contains(",")
				&& "identity".equalsIgnoreCase(values.get(0).trim());
	}

	private static boolean jsonMediaType(List<String> values) {
		if (values.size() != 1) {
			return false;
		}
		String[] parts = values.get(0).split(";", -1);
		if (!"application/json".equalsIgnoreCase(parts[0].trim()) || parts.length > 2) {
			return false;
		}
		if (parts.length == 1) {
			return true;
		}
		String parameter = parts[1].trim().toLowerCase(Locale.ROOT).replace(" ", "");
		return "charset=utf-8".equals(parameter) || "charset=\"utf-8\"".equals(parameter);
	}

	private static Set<String> fields(JsonNode root) {
		Set<String> fields = new HashSet<>();
		fields.addAll(root.propertyNames());
		return Set.copyOf(fields);
	}

	private static boolean isTransport(Throwable failure) {
		if (failure instanceof CompletionException completion && completion.getCause() != null) {
			return isTransport(completion.getCause());
		}
		return failure instanceof IOException;
	}
}
