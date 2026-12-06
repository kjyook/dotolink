package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

import com.pinpop.extraction.application.port.in.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionSession;
import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionCommand;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.service.CaptionAcquisitionPreflight;
import com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow;
import com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter;
import com.pinpop.extraction.infrastructure.apify.ApifyClient;
import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.infrastructure.apify.ApifyExecutionContext;
import com.pinpop.extraction.infrastructure.apify.JdkApifyHttpTransport;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionJson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

class PublicDerivedPreviewHandoffIntegrationTest {

	@Test
	void loopbackApifyAdapterAndWorkflowPreservePublicDerivedPreviewProvenance()
			throws Exception {
		try (LoopbackApifyStub stub = new LoopbackApifyStub();
				ExecutorService providerExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
			stub.enqueue(200, """
					{"data":{
					  "id":"run123",
					  "status":"SUCCEEDED",
					  "buildNumber":"3.1.24",
					  "options":{"maxTotalChargeUsd":0.05},
					  "stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
					  "defaultDatasetId":"dataset123",
					  "defaultKeyValueStoreId":"store123",
					  "defaultRequestQueueId":"queue123"
					}}
					""");
			stub.enqueue(200, """
					[{
					  "type":"Video",
					  "shortCode":"ABCde",
					  "caption":"현재 공개 Caption",
					  "url":"https://www.instagram.com/p/ABCde/",
					  "inputUrl":"https://www.instagram.com/p/ABCde/",
					  "productType":"feed",
					  "displayUrl":"https://cdninstagram.com/source.jpg?token=opaque",
					  "error":null
					}]
					""");
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyConfiguration configuration = new ApifyConfiguration(
					"fixture-secret", "3.1.24", new BigDecimal("0.05"));
			ApifyClient client = new ApifyClient(
					stub.baseUri(),
					new JdkApifyHttpTransport(HttpClient.newBuilder()
							.connectTimeout(Duration.ofSeconds(1))
							.followRedirects(HttpClient.Redirect.NEVER)
							.build()),
					PlaceExtractionJson.canonicalMapper(),
					Clock.fixed(Instant.parse("2026-09-08T12:34:56.789Z"), ZoneOffset.UTC),
					System::nanoTime,
					observation -> { });
			var coordinator =
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator();
			var admission =
					com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission();
			try {
				CaptionAcquisitionWorkflow workflow = new CaptionAcquisitionWorkflow(
						() -> new CaptionAcquisitionPreflight.Ready(
								new ApifyExecutionContext(configuration)),
						coordinator,
						new ApifyCaptionAcquisitionAdapter(client),
						providerExecutor);
				var target = ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(
						"https://www.instagram.com/p/ABCde/")).url();
				OpenCaptionAcquisitionResult opened = workflow.open(
						new OpenCaptionAcquisitionCommand(
								"req-public-derived-loopback",
								target,
								Duration.ofSeconds(120),
								() -> false,
								admission,
								CaptionAcquisitionProfile
										.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1));

				try (CaptionAcquisitionSession session =
						((OpenCaptionAcquisitionResult.Open) opened).session()) {
					var handoff = session.result();
					assertThat(handoff.document().provenance().profileVersion())
							.isEqualTo("apify-instagram-caption-public-derived-cache-v1");
					assertThat(handoff.document().provenance().collectedAt())
							.isEqualTo("2026-09-08T12:34:56.789Z");
					assertThat(handoff.sourcePreview().url())
							.isEqualTo("https://cdninstagram.com/source.jpg?token=opaque");
					assertThat(handoff.sourcePreview().collectedAt())
							.isEqualTo(handoff.document().provenance().collectedAt());
					assertThat(handoff.toString()).doesNotContain("token=opaque");
				}

				assertThat(stub.requests()).hasSize(6);
				assertThat(decodedQuery(stub.requests().get(1))).containsExactly(
						Map.entry("limit", "2"),
						Map.entry("fields", "type,shortCode,caption,url,inputUrl,productType,"
								+ "displayUrl,error,errorDescription,requestErrorMessages"));
			}
			finally {
				admission.close();
				coordinator.close();
			}
		}
	}

	private static List<Map.Entry<String, String>> decodedQuery(URI uri) {
		return java.util.Arrays.stream(uri.getRawQuery().split("&"))
				.map(pair -> pair.split("=", 2))
				.map(parts -> Map.entry(
						URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
						URLDecoder.decode(parts[1], StandardCharsets.UTF_8)))
				.toList();
	}

	private static final class LoopbackApifyStub implements AutoCloseable {

		private final HttpServer server;
		private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
		private final BlockingQueue<Response> responses = new LinkedBlockingQueue<>();
		private final List<URI> requests = new CopyOnWriteArrayList<>();

		private LoopbackApifyStub() throws IOException {
			this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			this.server.createContext("/", this::handle);
			this.server.setExecutor(this.executor);
			this.server.start();
		}

		private URI baseUri() {
			return URI.create("http://127.0.0.1:" + this.server.getAddress().getPort() + "/v2");
		}

		private void enqueue(int status, String body) {
			this.responses.add(new Response(status, body.getBytes(StandardCharsets.UTF_8)));
		}

		private void enqueueNoContent() {
			this.responses.add(new Response(204, new byte[0]));
		}

		private List<URI> requests() {
			return List.copyOf(this.requests);
		}

		private void handle(HttpExchange exchange) throws IOException {
			exchange.getRequestBody().readAllBytes();
			this.requests.add(exchange.getRequestURI());
			Response response = this.responses.poll();
			if (response == null) {
				response = new Response(500, "{}".getBytes(StandardCharsets.UTF_8));
			}
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			if (response.status() == 204) {
				exchange.sendResponseHeaders(204, -1);
			}
			else {
				exchange.sendResponseHeaders(response.status(), response.body().length);
				exchange.getResponseBody().write(response.body());
			}
			exchange.close();
		}

		@Override
		public void close() {
			this.server.stop(0);
			this.executor.shutdownNow();
		}

		private record Response(int status, byte[] body) {
		}
	}
}
