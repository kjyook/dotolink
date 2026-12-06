package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Outbound perimeter of the adapter: it fixes the reachable origin, builds every request, and
 * refuses to read more of a response than the approved cap allows.
 *
 * <p>All deadline arithmetic lives here too, so no caller can accidentally issue a request without
 * a bound.
 */
final class ApifyHttp {

	private static final Set<String> LOOPBACK_HOSTS =
			Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

	private static final Duration MINIMUM_TIMEOUT = Duration.ofMillis(1);

	private final URI baseUri;
	private final ApifyHttpTransport transport;
	private final LongSupplier nanoTime;
	private final ProviderUsageObserver observer;

	ApifyHttp(URI baseUri, ApifyHttpTransport transport, LongSupplier nanoTime) {
		this(baseUri, transport, nanoTime, ProviderUsageObserver.noop());
	}

	ApifyHttp(URI baseUri, ApifyHttpTransport transport, LongSupplier nanoTime, ProviderUsageObserver observer) {
		this.observer = ProviderUsageObserver.safe(observer);
		for (String op : Set.of("run_create", "run_control", "dataset_read", "cleanup", "actor_run")) this.observer.activate(op,"none");
		this.baseUri = requireAllowedBaseUri(baseUri);
		this.transport = transport;
		this.nanoTime = nanoTime;
	}

	long nowNanos() {
		return this.nanoTime.getAsLong();
	}

	long deadlineFrom(long startNanos, Duration budget) {
		return startNanos + budget.toNanos();
	}

	boolean deadlineExpired(long deadlineNanos) {
		return nowNanos() >= deadlineNanos;
	}

	/** Per-call timeout clamped to whatever remains of the stage deadline. */
	Duration boundedTimeout(long deadlineNanos, Duration perCallCap) {
		long remaining = Math.max(1, deadlineNanos - nowNanos());
		return Duration.ofNanos(Math.min(remaining, perCallCap.toNanos()));
	}

	HttpRequest.Builder request(
			String path, Map<String, String> query, String token, Duration timeout) {
		return HttpRequest.newBuilder(uri(path, query))
			.timeout(timeout.isZero() || timeout.isNegative() ? MINIMUM_TIMEOUT : timeout)
			.header("Accept", "application/json")
			.header("Authorization", "Bearer " + token);
	}

	/**
	 * Sends the request through the transport, which is responsible for enforcing both
	 * {@code capBytes} and the request timeout across the whole exchange.
	 */
	enum Operation { CREATE, OBSERVE, RESULT_READ, CLEANUP_CONTROL, CLEANUP_DELETE }

	BoundedResponse send(HttpRequest request, int capBytes, Operation operation)
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
        return send(request, capBytes, operation, ApifyTransportObservation.NONE);
    }

    BoundedResponse send(HttpRequest request, int capBytes, Operation operation,
            ApifyTransportObservation capture)
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        return send(request, capBytes, operation, deadlineFrom(nowNanos(),
                request.timeout().orElseThrow(() -> new IOException("Apify request timeout missing"))), capture);
    }

    BoundedResponse send(HttpRequest request, int capBytes, Operation operation, long deadlineNanos)
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        return send(request, capBytes, operation, deadlineNanos, ApifyTransportObservation.NONE);
    }

    BoundedResponse send(HttpRequest request, int capBytes, Operation operation, long deadlineNanos,
            ApifyTransportObservation capture)
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
		String op = switch(operation) { case CREATE -> "run_create"; case OBSERVE -> "run_control"; case RESULT_READ -> "dataset_read"; default -> "cleanup"; };
		ProviderUsageObserver.Call observation = observer.open(op,"none");
		long started = System.nanoTime();
		String outcome = "unknown";
		try {
			observation.dispatched();
            ApifyTransportObservation safeCapture = ApifyTransportObservation.safe(capture);
            safeCapture.invoked();
			BoundedResponse response = this.transport.send(request, capBytes, deadlineNanos, nanoTime, safeCapture);
            safeCapture.headers(response.statusCode());
			outcome = response.statusCode() >= 200 && response.statusCode() < 300 ? "succeeded"
					: response.statusCode() == 429 ? "rate_limited" : "failed";
			if (!response.isSuccess()) observation.result("http_error");
			return new BoundedResponse(response.statusCode(),response.body(),observation);
		} catch (java.net.http.HttpTimeoutException timeout) {
			observation.result("timeout");
			outcome = "timed_out";
			throw timeout;
		} catch (InterruptedException cancelled) { observation.result("cancelled"); throw cancelled;
		} catch (ResponseTooLargeException | ApifyProtocolException invalid) { observation.result("invalid_response"); throw invalid;
		} catch (IOException | RuntimeException failed) { observation.result("transport_error"); throw failed;
		} finally {
			try {
				io.micrometer.core.instrument.Metrics.timer("pinpop.provider.http",
						"provider", "apify", "operation", operation.name().toLowerCase(Locale.ROOT),
						"outcome", outcome).record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
			} catch (RuntimeException ignored) { /* Metrics never change transport outcomes. */ }
		}
	}

	private URI uri(String path, Map<String, String> query) {
		StringBuilder value = new StringBuilder(this.baseUri.toString()).append(path);
		if (!query.isEmpty()) {
			value.append('?');
			boolean first = true;
			for (Map.Entry<String, String> entry : query.entrySet()) {
				if (!first) {
					value.append('&');
				}
				first = false;
				value.append(urlEncode(entry.getKey()))
					.append('=')
					.append(urlEncode(entry.getValue()));
			}
		}
		return URI.create(value.toString());
	}

	private static String urlEncode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}

	/**
	 * Accepts the fixed production origin, or an explicit loopback {@code /v2} endpoint as an
	 * offline-test seam. Anything else would turn this adapter into a generic fetcher.
	 */
	static URI requireAllowedBaseUri(URI candidate) {
		if (candidate == null || candidate.getRawUserInfo() != null
				|| candidate.getRawQuery() != null || candidate.getRawFragment() != null) {
			throw new IllegalArgumentException("invalid Apify base URI");
		}
		URI result = withoutTrailingSlash(candidate);
		if (ApifyProtocol.PRODUCTION_BASE_URI.equals(result)) {
			return result;
		}
		if (!"http".equals(result.getScheme()) || !isLoopbackHost(result.getHost())
				|| result.getPort() < 1 || !"/v2".equals(result.getPath())) {
			throw new IllegalArgumentException(
					"Apify base URI must be production or an explicit loopback /v2 test endpoint");
		}
		return result;
	}

	private static URI withoutTrailingSlash(URI candidate) {
		String value = candidate.toString();
		return value.endsWith("/") ? URI.create(value.substring(0, value.length() - 1)) : candidate;
	}

	/**
	 * {@link URI#getHost()} returns IPv6 literals in their bracketed form, so the brackets have to
	 * be stripped before comparing against the loopback spellings.
	 */
	private static boolean isLoopbackHost(String host) {
		if (host == null) {
			return false;
		}
		String bare = host.length() > 1 && host.charAt(0) == '['
				&& host.charAt(host.length() - 1) == ']'
						? host.substring(1, host.length() - 1)
						: host;
		return LOOPBACK_HOSTS.contains(bare.toLowerCase(Locale.ROOT));
	}
}
