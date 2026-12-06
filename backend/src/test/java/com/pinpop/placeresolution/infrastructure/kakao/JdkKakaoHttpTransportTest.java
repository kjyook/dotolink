package com.pinpop.placeresolution.infrastructure.kakao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class JdkKakaoHttpTransportTest {

    @Test void deadlineDuringRequestPreparationDoesNotInvokeDispatchHookOrHttpClient()throws Exception{
        var http=mock(HttpClient.class);when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        var clock=new java.util.concurrent.atomic.AtomicInteger();var dispatches=new java.util.concurrent.atomic.AtomicInteger();
        try(var transport=new JdkKakaoHttpTransport(http)){
            var request=HttpRequest.newBuilder(java.net.URI.create("https://example.test/")).GET().build();
            assertThatThrownBy(()->transport.send(request,1024,100,()->clock.incrementAndGet()==1?0:101,dispatches::incrementAndGet)).isInstanceOf(HttpTimeoutException.class);
            assertThat(dispatches).hasValue(0);org.mockito.Mockito.verify(http,org.mockito.Mockito.never()).send(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        }
    }
	@Test
	void closeReleasesTheOwnedClientWithinABoundedGrace() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		when(httpClient.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
		JdkKakaoHttpTransport transport = new JdkKakaoHttpTransport(httpClient);

		transport.close();

		verify(httpClient).shutdownNow();
		verify(httpClient).awaitTermination(Duration.ofSeconds(5));
	}

	@Test
	void wholeExchangeTimeoutIncludesAStalledBody() throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer()) {
			stub.enqueueStalledBody(200, 1_000);
			HttpRequest request = requestTo(stub, Duration.ofMillis(50));
			try (JdkKakaoHttpTransport transport = transport()) {
				assertThatThrownBy(() -> transport.send(
						request, KakaoProtocol.RESPONSE_BODY_CAP_BYTES))
						.isInstanceOf(HttpTimeoutException.class);
			}
		}
	}

	@Test
	void oneAbsoluteDeadlineBoundsStalledHeadersAndTricklingBodiesWithoutReset() throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer();
				KakaoBodyDeadline bodyDeadline = new KakaoBodyDeadline()) {
			stub.enqueueStalledHeaders(200, 500);
			stub.enqueueTrickle(200, new byte[16], 20);
			try (JdkKakaoHttpTransport transport = transport(bodyDeadline)) {
				for (int attempt = 0; attempt < 2; attempt++) {
					long absolute = System.nanoTime() + Duration.ofMillis(80).toNanos();
					assertThatThrownBy(() -> transport.send(
							requestTo(stub, Duration.ofSeconds(2)),
							KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
							absolute,
							System::nanoTime))
							.isInstanceOf(HttpTimeoutException.class);
				}
				assertThat(bodyDeadline.activeTimers()).isZero();
				assertThat(bodyDeadline.queuedTimers()).isZero();
			}
		}
	}

	@Test
	void oneTimerThreadDoesNotSerializeFourActualSubscriberTimeouts() throws Exception {
		try (KakaoStubServer stub = new KakaoStubServer();
				KakaoBodyDeadline bodyDeadline = new KakaoBodyDeadline();
				JdkKakaoHttpTransport transport = transport(bodyDeadline);
				ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int index = 0; index < 4; index++) {
				stub.enqueueStalledBody(200, 5_000);
			}
			CountDownLatch ready = new CountDownLatch(4);
			CountDownLatch start = new CountDownLatch(1);
			AtomicLong absolute = new AtomicLong();
			List<Future<Long>> completions = new ArrayList<>();
			for (int index = 0; index < 4; index++) {
				completions.add(callers.submit(() -> {
					ready.countDown();
					start.await();
					try {
						transport.send(
								requestTo(stub, Duration.ofSeconds(3)),
								KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
								absolute.get(),
								System::nanoTime);
					}
					catch (HttpTimeoutException expected) {
						return System.nanoTime();
					}
					throw new AssertionError("stalled body unexpectedly completed");
				}));
			}

			assertThat(ready.await(1, TimeUnit.SECONDS)).isTrue();
			absolute.set(System.nanoTime() + Duration.ofSeconds(1).toNanos());
			start.countDown();
			long registrationLimit = System.nanoTime() + Duration.ofSeconds(1).toNanos();
			while (bodyDeadline.activeTimers() < 4 && System.nanoTime() < registrationLimit) {
				Thread.onSpinWait();
			}
			assertThat(bodyDeadline.activeTimers()).isEqualTo(4);

			List<Long> terminalTimes = new ArrayList<>();
			for (Future<Long> completion : completions) {
				terminalTimes.add(completion.get(2, TimeUnit.SECONDS));
			}
			terminalTimes.sort(Comparator.naturalOrder());
			assertThat(terminalTimes.getLast() - terminalTimes.getFirst())
					.isLessThan(Duration.ofMillis(250).toNanos());
			assertThat(bodyDeadline.activeTimers()).isZero();
			assertThat(bodyDeadline.queuedTimers()).isZero();
		}
	}

	@Test
	void refusesDeclaredAndStreamedBodiesPastTheExactCap() throws Exception {
		byte[] atCap = new byte[KakaoProtocol.RESPONSE_BODY_CAP_BYTES];
		byte[] over = new byte[KakaoProtocol.RESPONSE_BODY_CAP_BYTES + 1];
		try (KakaoStubServer stub = new KakaoStubServer()) {
			stub.enqueueDeclaredLength(200, new byte[0], over.length);
			stub.enqueueChunked(200, over);
			stub.enqueueChunked(200, atCap);
			try (JdkKakaoHttpTransport transport = transport()) {
				for (int attempt = 0; attempt < 2; attempt++) {
					assertThatThrownBy(() -> transport.send(
							requestTo(stub, Duration.ofSeconds(2)),
							KakaoProtocol.RESPONSE_BODY_CAP_BYTES))
							.isInstanceOf(KakaoResponseTooLargeException.class);
				}
				assertThat(transport.send(
						requestTo(stub, Duration.ofSeconds(2)),
						KakaoProtocol.RESPONSE_BODY_CAP_BYTES).body())
						.hasSize(KakaoProtocol.RESPONSE_BODY_CAP_BYTES);
			}
		}
	}

	@Test
	void adapterProjectsOversizeBodiesAsNonRetryableProtocolFailures() throws Exception {
		byte[] over = new byte[KakaoProtocol.RESPONSE_BODY_CAP_BYTES + 1];
		try (KakaoStubServer stub = new KakaoStubServer()) {
			stub.enqueueDeclaredLength(200, new byte[0], over.length);
			try (JdkKakaoHttpTransport transport = transport()) {
				KakaoPlaceLookupAdapter adapter = new KakaoPlaceLookupAdapter(
						transport, stub.baseUri(), "secret");
				assertThat(adapter.lookup(new com.pinpop.placeresolution.application.port.out.lookup
						.PlaceLookupCommand("query", Duration.ofSeconds(2), () -> false)))
						.isInstanceOfSatisfying(
								com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult
										.Failed.class,
								failed -> {
									assertThat(failed.failure().retryable()).isFalse();
									assertThat(failed.failure().reasonCode())
											.isEqualTo("KAKAO_PROTOCOL_ERROR");
								});
			}
		}
	}

	private static HttpRequest requestTo(KakaoStubServer stub, Duration timeout) {
		return HttpRequest.newBuilder(stub.baseUri().resolve(KakaoProtocol.KEYWORD_PATH))
				.timeout(timeout)
				.GET()
				.build();
	}

	private static JdkKakaoHttpTransport transport() {
		return new JdkKakaoHttpTransport(HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.NEVER)
				.build());
	}

	private static JdkKakaoHttpTransport transport(KakaoBodyDeadline bodyDeadline) {
		return new JdkKakaoHttpTransport(HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.NEVER)
				.build(), bodyDeadline);
	}
}
