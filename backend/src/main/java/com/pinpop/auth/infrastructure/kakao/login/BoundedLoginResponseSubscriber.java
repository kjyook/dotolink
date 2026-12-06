package com.pinpop.auth.infrastructure.kakao.login;

import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Stops a provider response stream at the first byte beyond its endpoint cap. */
final class BoundedLoginResponseSubscriber implements HttpResponse.BodySubscriber<byte[]> {

	private final int cap;

	private final boolean unavailable;

	private final CompletableFuture<byte[]> body = new CompletableFuture<>();

	private final byte[] buffer;

	private Flow.Subscription subscription;

	private byte[] delivered;

	private int received;

	BoundedLoginResponseSubscriber(int cap) {
		this(cap, false);
	}

	BoundedLoginResponseSubscriber(int cap, boolean unavailable) {
		this.cap = cap;
		this.unavailable = unavailable;
		this.buffer = new byte[cap];
	}

	static BoundedLoginResponseSubscriber rejecting(boolean unavailable) {
		BoundedLoginResponseSubscriber subscriber =
				new BoundedLoginResponseSubscriber(0, unavailable);
		subscriber.fail();
		return subscriber;
	}

	@Override
	public CompletionStage<byte[]> getBody() {
		return this.body;
	}

	@Override
	public synchronized void onSubscribe(Flow.Subscription subscription) {
		this.subscription = subscription;
		if (this.body.isDone()) {
			subscription.cancel();
		}
		else {
			subscription.request(Long.MAX_VALUE);
		}
	}

	@Override
	public synchronized void onNext(List<ByteBuffer> items) {
		if (this.body.isDone()) {
			return;
		}
		for (ByteBuffer item : items) {
			int length = item.remaining();
			if (this.received + length > this.cap) {
				this.subscription.cancel();
				fail();
				return;
			}
			item.get(this.buffer, this.received, length);
			this.received += length;
		}
	}

	@Override
	public synchronized void onError(Throwable failure) {
		erase();
		eraseDelivered();
		this.body.completeExceptionally(failure);
	}

	@Override
	public synchronized void onComplete() {
		if (this.body.isDone()) {
			erase();
			eraseDelivered();
			return;
		}
		byte[] result = Arrays.copyOf(this.buffer, this.received);
		erase();
		this.delivered = result;
		this.body.complete(result);
	}

	synchronized void abortAndErase() {
		if (this.subscription != null) {
			this.subscription.cancel();
		}
		erase();
		eraseDelivered();
		this.body.completeExceptionally(new UnavailableResponseException());
	}

	synchronized boolean bufferIsZeroed() {
		for (byte value : this.buffer) {
			if (value != 0) {
				return false;
			}
		}
		return true;
	}

	private synchronized void fail() {
		erase();
		eraseDelivered();
		this.body.completeExceptionally(this.unavailable
				? new UnavailableResponseException()
				: new IllegalArgumentException("invalid response"));
	}

	private void erase() {
		Arrays.fill(this.buffer, (byte) 0);
		this.received = 0;
	}

	private void eraseDelivered() {
		if (this.delivered != null) {
			Arrays.fill(this.delivered, (byte) 0);
			this.delivered = null;
		}
	}

	static final class UnavailableResponseException extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}
}
