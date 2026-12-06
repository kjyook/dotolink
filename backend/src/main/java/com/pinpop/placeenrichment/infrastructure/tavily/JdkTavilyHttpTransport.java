package com.pinpop.placeenrichment.infrastructure.tavily;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** TLS-preserving, redirect-free JDK transport with status-first body selection. */
public final class JdkTavilyHttpTransport implements TavilyHttpTransport {

	private static final Duration FALLBACK_TIMEOUT = Duration.ofSeconds(10);

	private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(5);

	private final HttpClient client;

	public JdkTavilyHttpTransport(HttpClient client) {
		if (client == null || client.followRedirects() != HttpClient.Redirect.NEVER) {
			throw new IllegalArgumentException("Tavily transport requires a redirect-free client");
		}
		this.client = client;
	}

	/** Production-safe client that never consults JVM, system, or environment proxy settings. */
	public static HttpClient productionClient() {
		return HttpClient.newBuilder()
				.proxy(new NoProxySelector())
				.connectTimeout(Duration.ofSeconds(2))
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
	}

	@Override
	public TavilyBoundedResponse send(HttpRequest request, int successBodyCapBytes)
			throws IOException, InterruptedException, TavilyResponseTooLargeException,
			TavilyTransportProtocolException {
		if (request == null || successBodyCapBytes < 1) {
			throw new IllegalArgumentException("request and positive body cap are required");
		}
		CompletableFuture<HttpResponse<byte[]>> exchange = this.client.sendAsync(request,
				response -> response.statusCode() == 200
						|| request.uri().getPath().matches("/research(?:/[A-Za-z0-9_-]{1,128})?")
								&& (response.statusCode() == 201 || response.statusCode() == 202)
						? bodySubscriber(response, successBodyCapBytes)
						: discardingSubscriber());
		Duration timeout = request.timeout().orElse(FALLBACK_TIMEOUT);
		try {
			HttpResponse<byte[]> response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
			return new TavilyBoundedResponse(
					response.statusCode(), response.headers(), response.body());
		}
		catch (TimeoutException exception) {
			exchange.cancel(true);
			throw new HttpTimeoutException("Tavily exchange exceeded the request timeout");
		}
		catch (InterruptedException exception) {
			exchange.cancel(true);
			throw exception;
		}
		catch (ExecutionException exception) {
			exchange.cancel(true);
			throwChecked(exception.getCause());
			throw new AssertionError("unreachable");
		}
	}

	private static HttpResponse.BodySubscriber<byte[]> discardingSubscriber() {
		return new CancellingSubscriber();
	}

	private static HttpResponse.BodySubscriber<byte[]> bodySubscriber(
			HttpResponse.ResponseInfo response, int capBytes) {
		OptionalLong declared;
		try {
			declared = response.headers().firstValueAsLong("Content-Length");
		}
		catch (NumberFormatException exception) {
			return BoundedSubscriber.rejecting(new TavilyTransportProtocolException());
		}
		if (declared.isPresent() && declared.getAsLong() < 0) {
			return BoundedSubscriber.rejecting(new TavilyTransportProtocolException());
		}
		if (declared.isPresent() && declared.getAsLong() > capBytes) {
			return BoundedSubscriber.rejecting(new TavilyResponseTooLargeException());
		}
		return new BoundedSubscriber(capBytes);
	}

	private static void throwChecked(Throwable cause)
			throws IOException, TavilyResponseTooLargeException,
			TavilyTransportProtocolException {
		if (cause instanceof TavilyResponseTooLargeException tooLarge) {
			throw tooLarge;
		}
		if (cause instanceof TavilyTransportProtocolException protocol) {
			throw protocol;
		}
		if (cause instanceof CompletionException completion && completion.getCause() != null) {
			throwChecked(completion.getCause());
			return;
		}
		if (cause instanceof UncheckedIOException unchecked) {
			throw unchecked.getCause();
		}
		if (cause instanceof IOException failure) {
			throw failure;
		}
		throw new IOException("unclassified Tavily transport failure");
	}

	@Override
	public void close() {
		this.client.shutdownNow();
		try {
			this.client.awaitTermination(SHUTDOWN_GRACE);
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	private static final class NoProxySelector extends ProxySelector {

		@Override
		public List<Proxy> select(java.net.URI uri) {
			return List.of(Proxy.NO_PROXY);
		}

		@Override
		public void connectFailed(java.net.URI uri, SocketAddress address, IOException failure) {
			// A direct connection has no proxy failure callback.
		}
	}

	private static final class BoundedSubscriber
			implements HttpResponse.BodySubscriber<byte[]> {

		private final int capBytes;
		private final CompletableFuture<byte[]> body = new CompletableFuture<>();
		private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		private Flow.Subscription subscription;
		private int received;

		private BoundedSubscriber(int capBytes) {
			this.capBytes = capBytes;
		}

		private static BoundedSubscriber rejecting(Throwable reason) {
			BoundedSubscriber subscriber = new BoundedSubscriber(0);
			subscriber.body.completeExceptionally(reason);
			return subscriber;
		}

		@Override
		public CompletionStage<byte[]> getBody() {
			return this.body;
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			this.subscription = subscription;
			if (this.body.isDone()) {
				subscription.cancel();
			}
			else {
				subscription.request(Long.MAX_VALUE);
			}
		}

		@Override
		public void onNext(List<ByteBuffer> items) {
			for (ByteBuffer item : items) {
				int length = item.remaining();
				if ((long) this.received + length > this.capBytes) {
					this.subscription.cancel();
					this.body.completeExceptionally(new TavilyResponseTooLargeException());
					return;
				}
				byte[] chunk = new byte[length];
				item.get(chunk);
				this.buffer.writeBytes(chunk);
				this.received += length;
			}
		}

		@Override
		public void onError(Throwable throwable) {
			this.body.completeExceptionally(throwable);
		}

		@Override
		public void onComplete() {
			this.body.complete(this.buffer.toByteArray());
		}
	}

	/** Completes at the headers boundary and cancels response bytes outside accepted statuses. */
	private static final class CancellingSubscriber
			implements HttpResponse.BodySubscriber<byte[]> {

		private final CompletableFuture<byte[]> body =
				CompletableFuture.completedFuture(new byte[0]);

		@Override
		public CompletionStage<byte[]> getBody() {
			return this.body;
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			subscription.cancel();
		}

		@Override
		public void onNext(List<ByteBuffer> items) {
			// The subscription is cancelled before response bytes can become authority.
		}

		@Override
		public void onError(Throwable throwable) {
			// Status and headers are already the complete rejected-status result.
		}

		@Override
		public void onComplete() {
			// The body future is completed at construction.
		}
	}
}
