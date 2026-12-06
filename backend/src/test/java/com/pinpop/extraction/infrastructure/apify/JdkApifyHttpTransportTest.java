package com.pinpop.extraction.infrastructure.apify;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The transport owns the guarantee that a provider cannot outlast a deadline by answering its
 * headers promptly and then stalling the body, so these cases are pinned here rather than through
 * the client, whose per-call timeouts are seconds long.
 */
class JdkApifyHttpTransportTest {

	private static final Duration SHORT_TIMEOUT = Duration.ofMillis(250);
	private static final long STALL_MILLIS = 2_000;

	@Test
	void failsWhenTheBodyStallsAfterTheHeadersArrive() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueueStalledBody(200, STALL_MILLIS);
			ApifyHttpTransport transport = transport();

			long startedNanos = System.nanoTime();
			assertThatThrownBy(() -> transport.send(request(stub), ApifyProtocol.RUN_RESPONSE_CAP_BYTES))
				.isInstanceOf(HttpTimeoutException.class);
			Duration elapsed = Duration.ofNanos(System.nanoTime() - startedNanos);

			// The point of the test: the call returns on its own timeout, not on the stub's stall.
			assertThat(elapsed).isLessThan(Duration.ofMillis(STALL_MILLIS / 2));
		}
	}

	@Test
	void readsABodyThatArrivesWithinTheTimeout() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, "{\"data\":{\"id\":\"run123\"}}");

			BoundedResponse response =
					transport().send(request(stub), ApifyProtocol.RUN_RESPONSE_CAP_BYTES);

			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(new String(response.body(), StandardCharsets.UTF_8))
				.isEqualTo("{\"data\":{\"id\":\"run123\"}}");
		}
	}

	@Test
	void acceptsAStreamedBodyOfExactlyTheCap() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			int cap = 1024;
			stub.enqueueChunked(200, new byte[cap]);

			BoundedResponse response = transport().send(request(stub), cap);

			assertThat(response.body()).hasSize(cap);
		}
	}

	@Test
	void acceptsADeclaredLengthOfExactlyTheCap() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			int cap = 1024;
			stub.enqueue(200, "a".repeat(cap));

			BoundedResponse response = transport().send(request(stub), cap);

			assertThat(response.body()).hasSize(cap);
		}
	}

	@Test
	void rejectsAStreamedBodyOverTheCapWithoutBufferingItWhole() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			int cap = 1024;
			stub.enqueueChunked(200, new byte[cap + 1]);

			assertThatThrownBy(() -> transport().send(request(stub), cap))
				.isInstanceOf(ResponseTooLargeException.class);
		}
	}

	@Test
	void rejectsADeclaredLengthOverTheCapBeforeStreamingAnyBody() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			int cap = 1024;
			stub.enqueueDeclaredLength(200, "{}", cap + 1L);

			assertThatThrownBy(() -> transport().send(request(stub), cap))
				.isInstanceOf(ResponseTooLargeException.class);
		}
	}

	@Test
	void rejectsTheProductionDestinationBeforeCallingTheDelegate() {
		AtomicBoolean delegated = new AtomicBoolean();
		ApifyHttpTransport transport = new LoopbackOnlyApifyHttpTransport((request, capBytes) -> {
			delegated.set(true);
			throw new AssertionError("delegate must not be called");
		});
		HttpRequest productionRequest = HttpRequest
			.newBuilder(ApifyClient.PRODUCTION_BASE_URI.resolve("/actor-runs/run123"))
			.timeout(SHORT_TIMEOUT)
			.GET()
			.build();

		assertThatThrownBy(() ->
				transport.send(productionRequest, ApifyProtocol.RUN_RESPONSE_CAP_BYTES))
			.isInstanceOf(AssertionError.class)
			.hasMessage("test transport blocked a non-loopback provider request");
		assertThat(delegated).isFalse();
	}

	private static ApifyHttpTransport transport() {
		return new LoopbackOnlyApifyHttpTransport(
				new JdkApifyHttpTransport(
						HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()));
	}

	private static HttpRequest request(ApifyStubServer stub) {
		return HttpRequest.newBuilder(stub.baseUri().resolve("/v2/actor-runs/run123"))
			.timeout(SHORT_TIMEOUT)
			.GET()
			.build();
	}
}
