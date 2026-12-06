package com.pinpop.extractionjob.worker.push;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.util.UUID;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import tools.jackson.databind.json.JsonMapper;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/** Credential-bearing HTTP/2 APNs adapter. It never logs token, resume ID, or response bodies. */
public final class ApnsHttp2Transport implements ApnsTransport {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final URI SANDBOX = URI.create("https://api.sandbox.push.apple.com");
	private static final URI PRODUCTION = URI.create("https://api.push.apple.com");
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
	private static final Duration JWT_LIFETIME = Duration.ofMinutes(50);
	private static final int MAXIMUM_RESPONSE_BYTES = 8_192;
	private static final Pattern PKCS8_PEM = Pattern.compile(
			"\\A-{5}BEGIN PRIVATE KEY-{5}\\r?\\n"
					+ "([A-Za-z0-9+/=\\r\\n]+)"
					+ "\\r?\\n-{5}END PRIVATE KEY-{5}(?:\\r?\\n)?\\z");

	private final String teamId;
	private final String keyId;
	private final PrivateKey privateKey;
	private final HttpClient client;
	private final Clock clock;
	private volatile Token token;

	public ApnsHttp2Transport(String teamId, String keyId, String privateKeyBase64,
			Clock clock) {
		this(teamId, keyId, parseKey(privateKeyBase64), clock,
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_2)
						.connectTimeout(REQUEST_TIMEOUT).build());
	}

	ApnsHttp2Transport(String teamId, String keyId, PrivateKey privateKey,
			Clock clock, HttpClient client) {
		if (teamId == null || !teamId.matches("[A-Z0-9]{10}")) {
			throw new IllegalArgumentException("APNs team ID is malformed");
		}
		if (keyId == null || !keyId.matches("[A-Z0-9]{10}")) {
			throw new IllegalArgumentException("APNs key ID is malformed");
		}
		if (!(privateKey instanceof ECPrivateKey ecPrivateKey)
				|| ecPrivateKey.getParams() == null
				|| ecPrivateKey.getParams().getOrder().bitLength() != 256) {
			throw new IllegalArgumentException("APNs private key must be P-256 EC");
		}
		this.teamId = teamId;
		this.keyId = keyId;
		this.privateKey = privateKey;
		this.clock = Objects.requireNonNull(clock, "clock");
		this.client = Objects.requireNonNull(client, "client");
	}

	@Override
	public Response send(Request request) {
		return exchange(httpRequest(request));
	}

    @Override
    public CompletableFuture<Response> sendRetention(RetentionRequest request, Duration timeout) {
        return exchangeRetention(retentionHttpRequest(request, timeout));
    }

    CompletableFuture<Response> exchangeRetention(HttpRequest http) {
        var exchange = this.client.sendAsync(http, boundedBody());
        var result = exchange.thenApply(response ->
            new Response(response.statusCode(), reason(response.body()), retryAfter(response)));
        result.whenComplete((response, error) -> {
            if (result.isCancelled()) exchange.cancel(true);
        });
        return result;
    }

    HttpRequest retentionHttpRequest(RetentionRequest request, Duration timeout) {
        validateBinding(request.deviceToken(), request.environment(), request.bundleId(), request.apnsId());
        if (request.locator() == null || !request.locator().matches("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]")
            || timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofSeconds(2)) > 0) {
            throw new IllegalArgumentException("invalid retention APNs timeout");
        }
        URI authority = "SANDBOX".equals(request.environment()) ? SANDBOX : PRODUCTION;
        String payload = JSON.writeValueAsString(Map.of(
            "aps", Map.of("alert", Map.of("title", request.title(), "body", request.body())),
            "family", "retention.v1", "locator", request.locator()));
        return HttpRequest.newBuilder(authority.resolve("/3/device/" + request.deviceToken()))
            .version(HttpClient.Version.HTTP_2).timeout(timeout)
            .header("content-type", "application/json")
            .header("authorization", "bearer " + providerToken())
            .header("apns-id", request.apnsId().toString())
            .header("apns-topic", request.bundleId())
            .header("apns-push-type", "alert")
            .header("apns-priority", "10")
            .header("apns-expiration", "0")
            .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
            .build();
    }

	// Package-private seam for real loopback exchange tests, never a configurable APNs host.
	Response exchange(HttpRequest http) {
		long started = System.nanoTime();
		var exchange = this.client.sendAsync(http, boundedBody());
		try {
			long remaining = Math.max(1, REQUEST_TIMEOUT.toNanos() - (System.nanoTime() - started));
			HttpResponse<String> response = exchange.get(remaining, TimeUnit.NANOSECONDS);
			return new Response(response.statusCode(), reason(response.body()), retryAfter(response));
		}
		catch (InterruptedException failure) {
			exchange.cancel(true);
			Thread.currentThread().interrupt();
			throw new IllegalStateException("APNs request interrupted", failure);
		}
		catch (ExecutionException | TimeoutException failure) {
			exchange.cancel(true);
			throw new IllegalStateException("APNs request failed", failure);
		}
	}

	private static BodyHandler<String> boundedBody() {
		return response -> BodySubscribers.mapping(
				new LimitedBodySubscriber(MAXIMUM_RESPONSE_BYTES),
				bytes -> new String(bytes, StandardCharsets.UTF_8));
	}

	private static final class LimitedBodySubscriber
			implements HttpResponse.BodySubscriber<byte[]> {

		private final HttpResponse.BodySubscriber<byte[]> delegate = BodySubscribers.ofByteArray();
		private final long maximumBytes;
		private Flow.Subscription subscription;
		private long received;
		private boolean terminated;

		private LimitedBodySubscriber(long maximumBytes) {
			this.maximumBytes = maximumBytes;
		}

		@Override public CompletionStage<byte[]> getBody() { return this.delegate.getBody(); }

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			this.subscription = subscription;
			this.delegate.onSubscribe(subscription);
		}

		@Override
		public void onNext(List<ByteBuffer> items) {
			if (this.terminated) return;
			long chunk = items.stream().mapToLong(ByteBuffer::remaining).sum();
			if (chunk > this.maximumBytes - this.received) {
				this.terminated = true;
				this.subscription.cancel();
				this.delegate.onError(new IOException("APNs response exceeded byte limit"));
				return;
			}
			this.received += chunk;
			this.delegate.onNext(items);
		}

		@Override
		public void onError(Throwable failure) {
			if (this.terminated) return;
			this.terminated = true;
			this.delegate.onError(failure);
		}

		@Override
		public void onComplete() {
			if (this.terminated) return;
			this.terminated = true;
			this.delegate.onComplete();
		}
	}

	HttpRequest httpRequest(Request request) {
		validate(request);
		URI authority = "SANDBOX".equals(request.environment()) ? SANDBOX : PRODUCTION;
		String payload = payload(request.eventType(), request.resumeId(),request.existingOnly());
		return HttpRequest.newBuilder(authority.resolve(
				"/3/device/" + request.deviceToken()))
				.version(HttpClient.Version.HTTP_2)
				.timeout(REQUEST_TIMEOUT)
				.header("content-type", "application/json")
				.header("authorization", "bearer " + providerToken())
				.header("apns-id", request.apnsId().toString())
				.header("apns-topic", request.bundleId())
				.header("apns-push-type", "alert")
				.header("apns-priority", "10")
				.header("apns-collapse-id", request.collapseId())
				.header("apns-expiration", Long.toString(request.expiresAt().getEpochSecond()))
				.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
				.build();
	}

	String providerToken() {
		Instant now = this.clock.instant();
		Token current = this.token;
		if (current != null && !now.isBefore(current.issuedAt())
				&& now.isBefore(current.issuedAt().plus(JWT_LIFETIME))) {
			return current.value();
		}
		synchronized (this) {
			current = this.token;
			if (current != null && !now.isBefore(current.issuedAt())
					&& now.isBefore(current.issuedAt().plus(JWT_LIFETIME))) {
				return current.value();
			}
			String header = base64("{\"alg\":\"ES256\",\"kid\":\"" + this.keyId + "\"}");
			String claims = base64("{\"iss\":\"" + this.teamId + "\",\"iat\":"
					+ now.getEpochSecond() + "}");
			String input = header + "." + claims;
			String value = input + "." + Base64.getUrlEncoder().withoutPadding()
					.encodeToString(sign(input.getBytes(StandardCharsets.US_ASCII)));
			this.token = new Token(value, now);
			return value;
		}
	}

	private byte[] sign(byte[] input) {
		try {
			Signature signer = Signature.getInstance("SHA256withECDSA");
			signer.initSign(this.privateKey);
			signer.update(input);
			return derToJose(signer.sign());
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("APNs provider token signing failed", failure);
		}
	}

	static byte[] derToJose(byte[] der) {
		try {
			ByteBuffer value = ByteBuffer.wrap(der);
			if ((value.get() & 0xff) != 0x30) throw malformedSignature();
			int sequenceLength = derLength(value);
			if (sequenceLength != value.remaining()) throw malformedSignature();
			byte[] r = integer(value);
			byte[] s = integer(value);
			if (value.hasRemaining()) throw malformedSignature();
			byte[] raw = new byte[64];
			copyInteger(r, raw, 0);
			copyInteger(s, raw, 32);
			return raw;
		}
		catch (RuntimeException failure) {
			throw failure instanceof IllegalArgumentException
					? failure : malformedSignature();
		}
	}

	private static int derLength(ByteBuffer value) {
		int first = value.get() & 0xff;
		if (first < 0x80) return first;
		int bytes = first & 0x7f;
		if (bytes < 1 || bytes > 2 || value.remaining() < bytes) throw malformedSignature();
		int result = 0;
		for (int index = 0; index < bytes; index++) result = (result << 8) | (value.get() & 0xff);
		return result;
	}

	private static byte[] integer(ByteBuffer value) {
		if ((value.get() & 0xff) != 0x02) throw malformedSignature();
		int length = derLength(value);
		if (length < 1 || length > 33 || value.remaining() < length) throw malformedSignature();
		byte[] result = new byte[length];
		value.get(result);
		if ((result[0] & 0x80) != 0) throw malformedSignature();
		return result;
	}

	private static void copyInteger(byte[] value, byte[] target, int offset) {
		int start = value.length == 33 && value[0] == 0 ? 1 : 0;
		int length = value.length - start;
		if (length > 32) throw malformedSignature();
		System.arraycopy(value, start, target, offset + 32 - length, length);
	}

	private static PrivateKey parseKey(String encoded) {
		if (encoded == null || encoded.isEmpty() || encoded.chars().anyMatch(Character::isWhitespace)) {
			throw new IllegalArgumentException("APNs private key is missing or malformed");
		}
		byte[] container;
		try { container = Base64.getDecoder().decode(encoded); }
		catch (IllegalArgumentException failure) {
			throw new IllegalArgumentException("APNs private key is malformed", failure);
		}
		byte[] pkcs8 = null;
		try {
			pkcs8 = decodePkcs8(container);
			return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalArgumentException("APNs private key is not PKCS#8 EC", failure);
		}
		finally {
			Arrays.fill(container, (byte) 0);
			if (pkcs8 != null) Arrays.fill(pkcs8, (byte) 0);
		}
	}

	private static byte[] decodePkcs8(byte[] container) {
		if (container.length > 0 && container[0] == 0x30) {
			return Arrays.copyOf(container, container.length);
		}
		for (byte value : container) {
			if ((value & 0x80) != 0) {
				throw new IllegalArgumentException("APNs private key is malformed");
			}
		}
		Matcher pem = PKCS8_PEM.matcher(new String(container, StandardCharsets.US_ASCII));
		if (!pem.matches()) {
			throw new IllegalArgumentException("APNs private key is malformed");
		}
		try {
			return Base64.getDecoder().decode(pem.group(1).replace("\r", "").replace("\n", ""));
		}
		catch (IllegalArgumentException failure) {
			throw new IllegalArgumentException("APNs private key is malformed", failure);
		}
	}

    private static void validate(Request request) {
        Objects.requireNonNull(request, "request");
        validateBinding(request.deviceToken(), request.environment(), request.bundleId(), request.apnsId());
        if (request.collapseId() == null || !request.collapseId().matches("[A-Za-z0-9_-]{1,64}")
            || request.resumeId() == null || !request.resumeId().matches("[A-Za-z0-9_-]{43}")
            || request.expiresAt() == null) {
            throw new IllegalArgumentException("invalid APNs request");
        }
    }

    private static void validateBinding(String token, String environment, String bundle, UUID id) {
        if (token == null || !token.matches("[0-9a-f]{2,512}") || token.length() % 2 != 0
            || !("SANDBOX".equals(environment) || "PRODUCTION".equals(environment))
            || bundle == null || !bundle.matches("[\\x21-\\x7e]{1,255}") || id == null) {
            throw new IllegalArgumentException("invalid APNs binding");
        }
    }

	static String payload(String eventType,String resumeId){return payload(eventType,resumeId,false);}
    static String payload(String eventType, String resumeId,boolean existingOnly) {
		String body = switch (eventType) {
			case "EXTRACTION_PROCESSING" -> "추출 진행 중이에요. 완료되면 알려드릴게요.";
			case "EXTRACTION_READY" -> "추출이 완료되었어요. 장소를 선택해 주세요!";
            case "EXTRACTION_SAVED" -> existingOnly?"추출완료! 이미 저장된 장소예요.":"추출완료! 장소가 자동으로 저장되었어요!";
            case "EXTRACTION_FAILED" -> "정확한 장소를 찾지 못했어요. 직접 찾기로 장소를 찾아 저장해주세요.";
			default -> throw new IllegalArgumentException("invalid extraction push event");
		};
		return "{\"aps\":{\"alert\":{\"title\":\"도토링크\",\"body\":\"" + body
				+ "\"},\"sound\":\"default\"},\"schemaVersion\":\"native-extraction-notification."+("EXTRACTION_SAVED".equals(eventType)?"v2":"v1")+"\","
				+ "\"type\":\"" + eventType + "\",\"resumeId\":\"" + resumeId + "\"}";
	}

	private static String reason(String body) {
		if (body == null || body.length() > 1024) return null;
		java.util.regex.Matcher match = java.util.regex.Pattern
				.compile("\\{\\s*\\\"reason\\\"\\s*:\\s*\\\"([A-Za-z0-9]+)\\\"\\s*}")
				.matcher(body);
		return match.matches() ? match.group(1) : null;
	}

	private Instant retryAfter(HttpResponse<?> response) {
		if (response.statusCode() != 429) return null;
		var values = response.headers().allValues("retry-after");
		if (values.size() != 1) return null;
		String value = values.getFirst();
		if (value.matches("[1-9][0-9]{0,5}")) {
			try { return this.clock.instant().plusSeconds(Long.parseLong(value)); }
			catch (ArithmeticException ignored) { return null; }
		}
		try {
			Instant parsed = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
					.toInstant();
			return parsed.isAfter(this.clock.instant()) ? parsed : null;
		}
		catch (DateTimeParseException ignored) { return null; }
	}

	private static String base64(String value) {
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString(value.getBytes(StandardCharsets.UTF_8));
	}

	private static IllegalArgumentException malformedSignature() {
		return new IllegalArgumentException("APNs ECDSA signature is malformed");
	}

	private record Token(String value, Instant issuedAt) { }
}
