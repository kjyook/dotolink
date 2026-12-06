package com.pinpop.placeresolution.infrastructure.kakao;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Bounded, single-exchange seam used by the plain Kakao adapter. */
@FunctionalInterface
public interface KakaoHttpTransport extends AutoCloseable {

	KakaoBoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, KakaoResponseTooLargeException,
			KakaoTransportProtocolException;

	/**
	 * Deadline-aware production seam. Stateless legacy fakes retain the two-argument contract but
	 * cannot prove whole-exchange deadline ownership.
	 */
	default KakaoBoundedResponse send(
			HttpRequest request,
			int capBytes,
			long deadlineNanos,
			LongSupplier nanoTime)
			throws IOException, InterruptedException, KakaoResponseTooLargeException,
			KakaoTransportProtocolException {
		Objects.requireNonNull(nanoTime, "nanoTime");
		long remaining = deadlineNanos - nanoTime.getAsLong();
		if (remaining <= 0) {
			throw new HttpTimeoutException("Kakao exchange deadline elapsed before transport entry");
		}
		return send(request, capBytes);
	}

    /** Optional dispatch hook runs after the final deadline guard and immediately before an exchange. */
    default KakaoBoundedResponse send(HttpRequest request,int capBytes,long deadlineNanos,LongSupplier nanoTime,Runnable beforeSend)
            throws IOException,InterruptedException,KakaoResponseTooLargeException,KakaoTransportProtocolException {
        Objects.requireNonNull(beforeSend,"beforeSend");
        if(deadlineNanos-Objects.requireNonNull(nanoTime,"nanoTime").getAsLong()<=0)
            throw new HttpTimeoutException("Exchange deadline elapsed before dispatch");
        beforeSend.run();
        return send(request,capBytes);
    }

	@Override
	default void close() {
		// Stateless fakes do not own a client.
	}
}
