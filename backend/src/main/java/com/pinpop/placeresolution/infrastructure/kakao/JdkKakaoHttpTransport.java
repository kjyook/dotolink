package com.pinpop.placeresolution.infrastructure.kakao;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.concurrent.Flow;
import java.util.function.LongSupplier;

/** JDK transport that refuses redirects and bounds both declared and streamed response bytes. */
public final class JdkKakaoHttpTransport implements KakaoHttpTransport {

	private static final Duration FALLBACK_TIMEOUT = Duration.ofSeconds(3);

	private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(5);

	private final HttpClient httpClient;
	private final KakaoBodyDeadline bodyDeadline;
	private final boolean ownsBodyDeadline;

	public JdkKakaoHttpTransport(HttpClient httpClient) {
		this(httpClient, new KakaoBodyDeadline(), true);
	}

	public JdkKakaoHttpTransport(HttpClient httpClient, KakaoBodyDeadline bodyDeadline) {
		this(httpClient, bodyDeadline, false);
	}

	private JdkKakaoHttpTransport(
			HttpClient httpClient, KakaoBodyDeadline bodyDeadline, boolean ownsBodyDeadline) {
		if (httpClient == null) {
			throw new IllegalArgumentException("httpClient must be present");
		}
		if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
			throw new IllegalArgumentException(
					"Kakao transport must not follow redirects carrying Authorization");
		}
		this.httpClient = httpClient;
		this.bodyDeadline = java.util.Objects.requireNonNull(bodyDeadline, "bodyDeadline");
		this.ownsBodyDeadline = ownsBodyDeadline;
	}

	@Override
	public KakaoBoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, KakaoResponseTooLargeException,
			KakaoTransportProtocolException {
		if (request == null) {
			throw new IllegalArgumentException("request must be present");
		}
		long now = System.nanoTime();
		Duration timeout = request.timeout().orElse(FALLBACK_TIMEOUT);
		return send(request, capBytes, saturatedAdd(now, timeout.toNanos()), System::nanoTime);
	}

	@Override
	public KakaoBoundedResponse send(
			HttpRequest request,
			int capBytes,
			long deadlineNanos,
			LongSupplier nanoTime)
			throws IOException, InterruptedException, KakaoResponseTooLargeException,
			KakaoTransportProtocolException {
		return send(request,capBytes,deadlineNanos,nanoTime,()->{});
    }

    @Override
    public KakaoBoundedResponse send(HttpRequest request,int capBytes,long deadlineNanos,LongSupplier nanoTime,Runnable beforeSend)
            throws IOException,InterruptedException,KakaoResponseTooLargeException,KakaoTransportProtocolException {
        java.util.Objects.requireNonNull(beforeSend,"beforeSend");
		if (request == null || capBytes < 1) {
			throw new IllegalArgumentException("request and positive capBytes are required");
		}
		java.util.Objects.requireNonNull(nanoTime, "nanoTime");
		long remaining = deadlineNanos - nanoTime.getAsLong();
		if (remaining <= 0) {
			throw new HttpTimeoutException("Kakao exchange deadline elapsed before transport entry");
		}
		HttpRequest bounded = HttpRequest.newBuilder(request, (name, value) -> true)
				.timeout(Duration.ofNanos(remaining))
				.build();
		try {
            if(deadlineNanos-nanoTime.getAsLong()<=0)throw new HttpTimeoutException("Exchange deadline elapsed before dispatch");
            beforeSend.run();
			HttpResponse<byte[]> response = this.httpClient.send(
					bounded,
					responseInfo -> bodySubscriber(
							responseInfo, capBytes, deadlineNanos, nanoTime, this.bodyDeadline));
			return new KakaoBoundedResponse(response.statusCode(), response.body());
		}
		catch (IOException exception) {
			throwChecked(exception);
			throw new AssertionError("unreachable");
		}
	}

	static HttpResponse.BodySubscriber<byte[]> bodySubscriber(
			HttpResponse.ResponseInfo responseInfo,
			int capBytes,
			long deadlineNanos,
			LongSupplier nanoTime,
			KakaoBodyDeadline bodyDeadline) {
		OptionalLong declaredLength;
		try {
			declaredLength = responseInfo.headers().firstValueAsLong("Content-Length");
		}
		catch (NumberFormatException exception) {
			return BoundedBodySubscriber.rejecting(new KakaoTransportProtocolException());
		}
		if (declaredLength.isPresent() && declaredLength.getAsLong() < 0) {
			return BoundedBodySubscriber.rejecting(new KakaoTransportProtocolException());
		}
		if (declaredLength.isPresent() && declaredLength.getAsLong() > capBytes) {
			return BoundedBodySubscriber.rejecting(new KakaoResponseTooLargeException());
		}
		try {
			return new BoundedBodySubscriber(
					capBytes, deadlineNanos, nanoTime, bodyDeadline);
		}
		catch (RuntimeException failure) {
			return BoundedBodySubscriber.rejecting(new KakaoTransportProtocolException());
		}
	}

	private static void throwChecked(Throwable cause)
			throws IOException, InterruptedException, KakaoResponseTooLargeException,
			KakaoTransportProtocolException {
		if (cause instanceof KakaoResponseTooLargeException tooLarge) {
			throw tooLarge;
		}
		if (cause instanceof KakaoTransportProtocolException protocol) {
			throw protocol;
		}
		if (cause instanceof HttpTimeoutException timeout) {
			throw timeout;
		}
		if (cause instanceof InterruptedException interrupted) {
			throw interrupted;
		}
		if ((cause instanceof CompletionException || cause instanceof IOException)
				&& cause.getCause() != null && cause.getCause() != cause) {
			try {
				throwChecked(cause.getCause());
			}
			catch (IOException nested) {
				if (!(cause instanceof IOException outer)
						|| nested.getClass() != IOException.class) {
					throw nested;
				}
				throw outer;
			}
			return;
		}
		if (cause instanceof UncheckedIOException unchecked) {
			throw unchecked.getCause();
		}
		if (cause instanceof IOException failure) {
			throw failure;
		}
		throw new IOException("unclassified Kakao transport failure");
	}

	@Override
	public void close() {
		this.httpClient.shutdownNow();
		try {
			this.httpClient.awaitTermination(SHUTDOWN_GRACE);
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
		if (this.ownsBodyDeadline) {
			this.bodyDeadline.close();
		}
	}

	/** Cancels the body subscription as soon as the byte ceiling is crossed. */
	static final class BoundedBodySubscriber
			implements HttpResponse.BodySubscriber<byte[]> {

		private final int capBytes;
		private final CompletableFuture<byte[]> body = new CompletableFuture<>();
		private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		private final long deadlineNanos;
		private final LongSupplier nanoTime;
		private final KakaoBodyDeadline.Ticket timer;
		private Flow.Subscription subscription;
		private int received;
		private boolean terminal;

		private BoundedBodySubscriber(
				int capBytes,
				long deadlineNanos,
				LongSupplier nanoTime,
				KakaoBodyDeadline bodyDeadline) {
			this.capBytes = capBytes;
			this.deadlineNanos = deadlineNanos;
			this.nanoTime = nanoTime;
			this.timer = bodyDeadline.schedule(deadlineNanos, nanoTime, () -> fail(
					new HttpTimeoutException("Kakao response body exceeded its absolute deadline")));
		}

		private BoundedBodySubscriber(int capBytes) {
			this.capBytes = capBytes;
			this.deadlineNanos = Long.MAX_VALUE;
			this.nanoTime = () -> 0L;
			this.timer = null;
		}

		private static BoundedBodySubscriber rejecting(Throwable reason) {
			BoundedBodySubscriber subscriber = new BoundedBodySubscriber(0);
			subscriber.terminal = true;
			subscriber.body.completeExceptionally(reason);
			return subscriber;
		}

		@Override
		public CompletionStage<byte[]> getBody() {
			return this.body;
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			boolean cancel;
			boolean timedOut = false;
			synchronized (this) {
				if (!this.terminal && this.subscription == null && deadlineElapsed()) {
					this.terminal = true;
					timedOut = true;
				}
				cancel = this.terminal || this.subscription != null;
				if (!cancel) {
					this.subscription = subscription;
				}
			}
			if (timedOut) {
				completeClaimedFailure(deadlineFailure(), null);
			}
			if (cancel) {
				subscription.cancel();
				return;
			}
			subscription.request(Long.MAX_VALUE);
		}

		@Override
		public void onNext(List<ByteBuffer> items) {
			Throwable failure = null;
			Flow.Subscription current = null;
			synchronized (this) {
				if (this.terminal) {
					return;
				}
				if (deadlineElapsed()) {
					this.terminal = true;
					failure = deadlineFailure();
					current = this.subscription;
				}
				else {
					for (ByteBuffer item : items) {
						if (deadlineElapsed()) {
							this.terminal = true;
							failure = deadlineFailure();
							current = this.subscription;
							break;
						}
						int length = item.remaining();
						if ((long) this.received + length > this.capBytes) {
							this.terminal = true;
							failure = new KakaoResponseTooLargeException();
							current = this.subscription;
							break;
						}
						byte[] chunk = new byte[length];
						item.get(chunk);
						this.buffer.writeBytes(chunk);
						this.received += length;
					}
				}
			}
			if (failure != null) {
				completeClaimedFailure(failure, current);
			}
		}

		@Override
		public void onError(Throwable throwable) {
			fail(throwable);
		}

		@Override
		public void onComplete() {
			byte[] completed = null;
			Flow.Subscription current = null;
			boolean timedOut = false;
			synchronized (this) {
				if (this.terminal) {
					return;
				}
				this.terminal = true;
				if (deadlineElapsed()) {
					timedOut = true;
					current = this.subscription;
				}
				else {
					completed = this.buffer.toByteArray();
				}
			}
			if (timedOut) {
				completeClaimedFailure(deadlineFailure(), current);
			}
			else {
				cancelTimer();
				this.body.complete(completed);
			}
		}

		private void fail(Throwable failure) {
			Flow.Subscription current;
			synchronized (this) {
				if (this.terminal) {
					return;
				}
				this.terminal = true;
				if (deadlineElapsed()) {
					failure = deadlineFailure();
				}
				current = this.subscription;
			}
			completeClaimedFailure(failure, current);
		}

		private void completeClaimedFailure(Throwable failure, Flow.Subscription current) {
			cancelTimer();
			this.body.completeExceptionally(failure);
			if (current != null) {
				current.cancel();
			}
		}

		private boolean deadlineElapsed() {
			return this.deadlineNanos - this.nanoTime.getAsLong() <= 0;
		}

		private static HttpTimeoutException deadlineFailure() {
			return new HttpTimeoutException(
					"Kakao response body exceeded its absolute deadline");
		}

		private void cancelTimer() {
			if (this.timer != null) {
				this.timer.cancel();
			}
		}
	}

	private static long saturatedAdd(long left, long right) {
		try {
			return Math.addExact(left, right);
		}
		catch (ArithmeticException exception) {
			return Long.MAX_VALUE;
		}
	}
}
