package com.pinpop.extraction.infrastructure.apify;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * Collects a response body while enforcing the approved byte cap as the bytes arrive.
 *
 * <p>The cap is checked per delivered buffer rather than after the fact, and exceeding it cancels
 * the subscription immediately, so an oversized body is never fully buffered. Because the whole
 * body is delivered through this subscriber, the enclosing exchange future does not complete until
 * the body is complete — which is what lets the caller put a deadline on the body, not just on the
 * response headers.
 */
final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {

	private final int capBytes;
	private final CompletableFuture<byte[]> body = new CompletableFuture<>();
	private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

	private Flow.Subscription subscription;
	private int received;

	BoundedBodySubscriber(int capBytes) {
		this.capBytes = capBytes;
	}

	/** A subscriber that adopts nothing and fails the exchange with the given reason. */
	static BoundedBodySubscriber rejecting(Throwable reason) {
		BoundedBodySubscriber subscriber = new BoundedBodySubscriber(0);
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
			return;
		}
		subscription.request(Long.MAX_VALUE);
	}

	@Override
	public void onNext(List<ByteBuffer> items) {
		for (ByteBuffer item : items) {
			int length = item.remaining();
			if (this.received + length > this.capBytes) {
				this.subscription.cancel();
				this.body.completeExceptionally(new ResponseTooLargeException());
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
