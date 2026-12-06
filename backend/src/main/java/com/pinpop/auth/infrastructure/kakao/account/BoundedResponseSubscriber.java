package com.pinpop.auth.infrastructure.kakao.account;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Cancels the provider response stream at the first byte beyond the approved cap. */
final class BoundedResponseSubscriber implements HttpResponse.BodySubscriber<byte[]> {

	private final int cap;

	private final CompletableFuture<byte[]> body = new CompletableFuture<>();

	private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

	private final boolean discardOversize;

	private Flow.Subscription subscription;

	private int received;

	BoundedResponseSubscriber(int cap) {
		this(cap, false);
	}

	private BoundedResponseSubscriber(int cap, boolean discardOversize) {
		this.cap = cap;
		this.discardOversize = discardOversize;
	}

	static BoundedResponseSubscriber discarding(int cap) {
		return new BoundedResponseSubscriber(cap, true);
	}

	static BoundedResponseSubscriber rejecting() {
		BoundedResponseSubscriber subscriber = new BoundedResponseSubscriber(0);
		subscriber.body.completeExceptionally(new IllegalArgumentException("invalid response"));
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
			if (this.received + length > this.cap) {
				this.subscription.cancel();
				if (this.discardOversize) {
					this.body.complete(new byte[0]);
				}
				else {
					this.body.completeExceptionally(
							new IllegalArgumentException("response exceeds cap"));
				}
				return;
			}
			byte[] chunk = new byte[length];
			item.get(chunk);
			this.buffer.writeBytes(chunk);
			this.received += length;
		}
	}

	@Override
	public void onError(Throwable failure) {
		this.body.completeExceptionally(failure);
	}

	@Override
	public void onComplete() {
		this.body.complete(this.discardOversize ? new byte[0] : this.buffer.toByteArray());
	}
}
