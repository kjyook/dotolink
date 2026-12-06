package com.pinpop.placeresolution.bootstrap;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.Set;
import java.util.function.LongSupplier;

import com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoResponseTooLargeException;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoTransportProtocolException;

/** Test-classpath guard that refuses a Kakao request before DNS unless its host is loopback. */
final class LoopbackOnlyKakaoHttpTransport implements KakaoHttpTransport {

	private static final Set<String> LOOPBACK_HOSTS =
			Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

	private final KakaoHttpTransport delegate;

	LoopbackOnlyKakaoHttpTransport(KakaoHttpTransport delegate) {
		this.delegate = delegate;
	}

	@Override
	public KakaoBoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, KakaoResponseTooLargeException,
			KakaoTransportProtocolException {
		if (request == null || !LOOPBACK_HOSTS.contains(request.uri().getHost())) {
			throw new AssertionError("test transport blocked a non-loopback Kakao request");
		}
		return this.delegate.send(request, capBytes);
	}

	@Override
	public KakaoBoundedResponse send(
			HttpRequest request, int capBytes, long deadlineNanos, LongSupplier nanoTime)
			throws IOException, InterruptedException, KakaoResponseTooLargeException,
			KakaoTransportProtocolException {
		if (request == null || !LOOPBACK_HOSTS.contains(request.uri().getHost())) {
			throw new AssertionError("test transport blocked a non-loopback Kakao request");
		}
		return this.delegate.send(request, capBytes, deadlineNanos, nanoTime);
	}

	@Override
	public void close() {
		this.delegate.close();
	}
}
