package com.pinpop.modelinference.infrastructure.gemini;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Cancels a Gemini body stream as soon as it crosses its endpoint cap. */
final class GeminiBoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {

	private final int capBytes;
	private final CompletableFuture<byte[]> body = new CompletableFuture<>();
	private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
	private Flow.Subscription subscription;
	private int received;

	GeminiBoundedBodySubscriber(int capBytes) {
		this.capBytes = capBytes;
	}

	static GeminiBoundedBodySubscriber rejecting(Throwable reason) {
		GeminiBoundedBodySubscriber subscriber = new GeminiBoundedBodySubscriber(0);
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
			if ((long) this.received + length > this.capBytes) {
				this.subscription.cancel();
				this.body.completeExceptionally(new GeminiResponseTooLargeException());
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
