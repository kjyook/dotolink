package com.pinpop.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HealthEndpointIntegrationTest {

	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
	private static final Set<String> HEALTH_PATHS = Set.of(
			"/api/v1/health", "/actuator/health", "/actuator", "/v3/api-docs", "/swagger-ui.html");
	private static final ProxySelector DIRECT = new ProxySelector() {
		@Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
		@Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
	};
	private final HttpClient httpClient = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.proxy(DIRECT)
			.followRedirects(HttpClient.Redirect.NEVER)
			.connectTimeout(REQUEST_TIMEOUT)
			.build();

	@LocalServerPort
	private int port;

	@Test
	void healthEndpointReturnsHttpOkAndJsonBody() throws Exception {
		HttpResponse<String> response = get("/api/v1/health");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(contentType ->
				assertThat(contentType).contains("json"));
		assertThat(response.body()).contains("\"service\":\"pinpop-backend\"");
		assertThat(response.body()).contains("\"status\":\"ok\"");
	}

	@Test
	void actuatorHealthIsExposed() throws Exception {
		HttpResponse<String> response = get("/actuator/health");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(contentType ->
				assertThat(contentType).contains("json"));
		assertThat(response.body()).contains("\"status\":\"UP\"");
	}

	@Test
	void actuatorDiscoveryAndOpenApiAreNotExposedByDefault() throws Exception {
		assertNotFoundWithoutTrace("/actuator");
		assertNotFoundWithoutTrace("/v3/api-docs");
		assertNotFoundWithoutTrace("/swagger-ui.html");
	}

	@AfterEach
	void closeHttpClient() {
		httpClient.close();
	}

	@Test
	void localRequestsCannotUpgradeRedirectOrEscapeTheirDeclaredPaths() throws Exception {
		var requests = new AtomicInteger();
		var redirected = new AtomicInteger();
		var protocol = new AtomicReference<String>();
		var upgrade = new AtomicBoolean();
		var target = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		var origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		target.createContext("/outside", exchange -> {
			redirected.incrementAndGet();
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		origin.createContext("/api/v1/health", exchange -> {
			requests.incrementAndGet();
			protocol.set(exchange.getProtocol());
			upgrade.set(exchange.getRequestHeaders().containsKey("Upgrade")
					|| exchange.getRequestHeaders().containsKey("HTTP2-Settings"));
			exchange.getResponseHeaders().set("Location", "http://127.0.0.1:"
					+ target.getAddress().getPort() + "/outside");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		try {
			target.start();
			origin.start();
			var request = localRequest(origin.getAddress().getPort(), "/api/v1/health");
			var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
			assertThat(response.statusCode()).isEqualTo(302);
			assertThat(response.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
			assertThat(protocol).hasValue("HTTP/1.1");
			assertThat(upgrade).isFalse();
			assertThat(redirected).hasValue(0);
			assertThat(request.timeout()).contains(REQUEST_TIMEOUT);
			assertThat(httpClient.proxy().orElseThrow().select(request.uri())).containsExactly(Proxy.NO_PROXY);
			for (String path : List.of("https://example.invalid/", "//example.invalid/",
					"/api/v1/health?outside=1", "/actuator#outside")) {
				assertThatThrownBy(() -> localRequest(origin.getAddress().getPort(), path))
						.isInstanceOf(IllegalArgumentException.class);
			}
			assertThat(requests).hasValue(1);
		} finally {
			origin.stop(0);
			target.stop(0);
		}
	}

	private static HttpRequest localRequest(int localPort, String path) {
		if (localPort < 1 || localPort > 65_535 || !HEALTH_PATHS.contains(path)) {
			throw new IllegalArgumentException("closed loopback health target required");
		}
		return HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + localPort + path))
				.version(HttpClient.Version.HTTP_1_1)
				.timeout(REQUEST_TIMEOUT)
				.GET()
				.build();
	}

	private HttpResponse<String> get(String path) throws Exception {
		var response = httpClient.send(localRequest(port, path), HttpResponse.BodyHandlers.ofString());
		assertThat(response.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
		return response;
	}

	private void assertNotFoundWithoutTrace(String path) throws Exception {
		HttpResponse<String> response = get(path);

		assertThat(response.statusCode()).isEqualTo(404);
		assertThat(response.body()).doesNotContain("\"trace\"");
	}

}
