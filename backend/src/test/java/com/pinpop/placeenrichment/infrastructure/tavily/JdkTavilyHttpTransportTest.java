package com.pinpop.placeenrichment.infrastructure.tavily;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

class JdkTavilyHttpTransportTest {

	@Test
	void researchCreatedAndPendingBodiesAreBoundedSuccessesOnlyOnResearchPaths() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		byte[] body = "{\"request_id\":\"research-1\",\"status\":\"pending\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
		server.createContext("/", exchange -> {
			int status = exchange.getRequestURI().getPath().endsWith("research-1") ? 202 : 201;
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		try (var transport = new JdkTavilyHttpTransport(JdkTavilyHttpTransport.productionClient())) {
			for (String path : java.util.List.of("/research", "/research/research-1")) {
				HttpRequest request = HttpRequest.newBuilder(URI.create(
						"http://127.0.0.1:" + server.getAddress().getPort() + path)).timeout(Duration.ofSeconds(2)).build();
				assertThat(transport.send(request, 1024).body()).containsExactly(body);
				assertThatThrownBy(() -> transport.send(request, 16)).isInstanceOf(TavilyResponseTooLargeException.class);
			}
			HttpRequest other = HttpRequest.newBuilder(URI.create(
					"http://127.0.0.1:" + server.getAddress().getPort() + "/search")).timeout(Duration.ofSeconds(2)).build();
			assertThat(transport.send(other, 16).body()).isEmpty();
		}
		finally { server.stop(0); }
	}

	@Test
	void discardsEveryRetryableStatusBodyVariantBeforeApplyingSuccessOnlyRules()
			throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			String[] path = exchange.getRequestURI().getPath().substring(1).split("/");
			int status = Integer.parseInt(path[1]);
			byte[] body = switch (path[2]) {
				case "malformed" -> "{".getBytes(java.nio.charset.StandardCharsets.UTF_8);
				case "oversize" -> new byte[8_192];
				case "wrong-media" -> "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
				default -> throw new AssertionError("unknown fixture");
			};
			exchange.getResponseHeaders().add("Content-Type",
					"wrong-media".equals(path[2]) ? "text/plain" : "application/json");
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		try (var transport = new JdkTavilyHttpTransport(
				JdkTavilyHttpTransport.productionClient())) {
			for (String operation : java.util.List.of("search", "extract")) {
				for (int status : java.util.List.of(429, 500)) {
					for (String variant : java.util.List.of(
							"malformed", "oversize", "wrong-media")) {
						HttpRequest request = HttpRequest.newBuilder(URI.create(
								"http://127.0.0.1:" + server.getAddress().getPort()
										+ "/" + operation + "/" + status + "/" + variant))
							.timeout(Duration.ofSeconds(2))
							.POST(HttpRequest.BodyPublishers.noBody()).build();

						TavilyBoundedResponse response = transport.send(request, 16);

						assertThat(response.statusCode()).isEqualTo(status);
						assertThat(response.body()).isEmpty();
					}
				}
			}
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void abortsAnExact200BodyAsSoonAsTheStreamCrossesItsCap() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/search", exchange -> {
			byte[] body = new byte[8_192];
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		try (var transport = new JdkTavilyHttpTransport(
				JdkTavilyHttpTransport.productionClient())) {
			HttpRequest request = HttpRequest.newBuilder(URI.create(
					"http://127.0.0.1:" + server.getAddress().getPort() + "/search"))
					.timeout(Duration.ofSeconds(2))
					.POST(HttpRequest.BodyPublishers.noBody()).build();

			assertThatThrownBy(() -> transport.send(request, 16))
				.isInstanceOf(TavilyResponseTooLargeException.class);
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void completesNon200AtHeadersWithoutWaitingForAStreamingBody() throws Exception {
		CountDownLatch releaseBody = new CountDownLatch(1);
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/search", exchange -> {
			exchange.getResponseHeaders().add("Retry-After", "120");
			exchange.sendResponseHeaders(429, 0);
			try {
				releaseBody.await(2, TimeUnit.SECONDS);
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		server.start();
		try (var transport = new JdkTavilyHttpTransport(
				JdkTavilyHttpTransport.productionClient())) {
			HttpRequest request = HttpRequest.newBuilder(URI.create(
					"http://127.0.0.1:" + server.getAddress().getPort() + "/search"))
					.timeout(Duration.ofMillis(500))
					.POST(HttpRequest.BodyPublishers.noBody()).build();

			TavilyBoundedResponse response = transport.send(request, 16);

			assertThat(response.statusCode()).isEqualTo(429);
			assertThat(response.headers().firstValue("Retry-After")).contains("120");
		}
		finally {
			releaseBody.countDown();
			server.stop(0);
		}
	}
}
