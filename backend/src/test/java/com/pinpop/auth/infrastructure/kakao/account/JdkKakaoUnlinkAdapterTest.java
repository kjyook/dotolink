package com.pinpop.auth.infrastructure.kakao.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdkKakaoUnlinkAdapterTest {

	private HttpServer server;

	private final AtomicReference<Response> response =
			new AtomicReference<>(new Response(200, "application/json", "{\"id\":42}"));

	private final AtomicReference<Captured> captured = new AtomicReference<>();

	private JdkKakaoUnlinkAdapter adapter;

	@BeforeEach
	void startServer() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/v1/user/unlink", this::handle);
		this.server.start();
		URI endpoint = URI.create("http://127.0.0.1:" + this.server.getAddress().getPort()
				+ "/v1/user/unlink");
		this.adapter = new JdkKakaoUnlinkAdapter(HttpClient.newHttpClient(), "admin-key",
				endpoint);
	}

	@AfterEach
	void stopServer() {
		this.server.stop(0);
	}

	@Test
	void exactMatchedIdRequestCompletesWithTheApprovedWire() {
		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.COMPLETED);

		Captured request = this.captured.get();
		assertThat(request.method()).isEqualTo("POST");
		assertThat(request.query()).isNull();
		assertThat(request.authorization()).containsExactly("KakaoAK admin-key");
		assertThat(request.contentType())
				.containsExactly("application/x-www-form-urlencoded;charset=utf-8");
		assertThat(request.accept()).containsExactly("application/json");
		assertThat(request.acceptEncoding()).containsExactly("identity");
		assertThat(request.body()).isEqualTo("target_id_type=user_id&target_id=42");
	}

	@Test
	void exactAlreadyUnlinkedEnvelopeCompletesAndDiscardsTheMessage() {
		this.response.set(new Response(400, "application/json;charset=UTF-8",
				"{\"code\":-101,\"msg\":\"already unlinked\"}"));

		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.COMPLETED);
	}

	@Test
	void rateLimitAndServerFailureStayRetryable() {
		this.response.set(new Response(429, "text/plain", "not-json"));
		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE);

		this.response.set(new Response(503, "application/octet-stream",
				"x".repeat(16 * 1024 + 1)));
		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE);
	}

	@Test
	void mismatchedOrDuplicateSecurityFieldIsUnexpectedAndNeverCompletes() {
		this.response.set(new Response(200, "application/json", "{\"id\":43}"));
		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED);

		this.response.set(new Response(200, "application/json", "{\"id\":42,\"id\":42}"));
		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED);
	}

	@Test
	void wrongMediaTypeAndOversizeResponseAreUnexpected() {
		this.response.set(new Response(200, "text/plain", "{\"id\":42}"));
		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED);

		this.response.set(new Response(200, "application/json", "x".repeat(16 * 1024 + 1)));
		assertThat(this.adapter.unlink(new CanonicalKakaoSubject("42")))
				.isEqualTo(KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED);
	}

	private void handle(HttpExchange exchange) throws IOException {
		byte[] requestBody = exchange.getRequestBody().readAllBytes();
		this.captured.set(new Captured(exchange.getRequestMethod(),
				exchange.getRequestURI().getQuery(), exchange.getRequestHeaders().get("Authorization"),
				exchange.getRequestHeaders().get("Content-Type"),
				exchange.getRequestHeaders().get("Accept"),
				exchange.getRequestHeaders().get("Accept-Encoding"),
				new String(requestBody, StandardCharsets.UTF_8)));
		Response selected = this.response.get();
		byte[] body = selected.body().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", selected.contentType());
		exchange.sendResponseHeaders(selected.status(), body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

	private record Response(int status, String contentType, String body) {
	}

	private record Captured(String method, String query, List<String> authorization,
			List<String> contentType, List<String> accept, List<String> acceptEncoding,
			String body) {
	}
}
