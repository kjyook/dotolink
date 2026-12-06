package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import org.junit.jupiter.api.Test;

class JdkGeminiHttpTransportTest {

	@Test
	void closeReleasesTheOwnedHttpClientWithinABoundedGrace() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		JdkGeminiHttpTransport transport = new JdkGeminiHttpTransport(httpClient);

		transport.close();

		verify(httpClient).shutdownNow();
		verify(httpClient).awaitTermination(Duration.ofSeconds(5));
	}

	@Test
	void wholeExchangeTimeoutIncludesAStalledBody() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueueStalledBody(200, 1_000);
			HttpRequest request = requestTo(stub, Duration.ofMillis(50));
			try (JdkGeminiHttpTransport transport =
					new JdkGeminiHttpTransport(HttpClient.newHttpClient())) {
				assertThatThrownBy(() ->
						transport.send(request, GeminiProtocol.RESPONSE_BODY_CAP_BYTES))
					.isInstanceOf(HttpTimeoutException.class);
			}
		}
	}

	@Test
	void deliversABoundedSuccessBody() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, "{}");
			HttpRequest request = requestTo(stub, Duration.ofSeconds(2));
			try (JdkGeminiHttpTransport transport =
					new JdkGeminiHttpTransport(HttpClient.newHttpClient())) {
				assertThat(transport.send(request, GeminiProtocol.RESPONSE_BODY_CAP_BYTES)
						.statusCode())
					.isEqualTo(200);
			}
		}
	}

	private static HttpRequest requestTo(GeminiStubServer stub, Duration timeout) {
		return HttpRequest.newBuilder(
				stub.baseUri().resolve(GeminiProtocol.endpointPath("gemini-3.5-flash-lite")))
			.timeout(timeout)
			.POST(HttpRequest.BodyPublishers.ofString("{}"))
			.build();
	}
}
