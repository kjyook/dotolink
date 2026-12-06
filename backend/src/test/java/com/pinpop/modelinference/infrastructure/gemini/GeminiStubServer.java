package com.pinpop.modelinference.infrastructure.gemini;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

final class GeminiStubServer implements AutoCloseable {

	private final HttpServer server;
	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
	private final BlockingQueue<StubResponse> responses = new LinkedBlockingQueue<>();
	private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

	GeminiStubServer() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/", this::handle);
		this.server.setExecutor(this.executor);
		this.server.start();
	}

	URI baseUri() {
		return URI.create("http://127.0.0.1:" + this.server.getAddress().getPort());
	}

	void enqueue(int status, String body) {
		this.responses.add(new StubResponse(
				status, body.getBytes(StandardCharsets.UTF_8), null, false, 0));
	}

	void enqueueDeclaredLength(int status, String body, long declaredLength) {
		this.responses.add(new StubResponse(
				status, body.getBytes(StandardCharsets.UTF_8), declaredLength, false, 0));
	}

	void enqueueChunked(int status, byte[] body) {
		this.responses.add(new StubResponse(status, body, null, true, 0));
	}

	void enqueueStalledBody(int status, long stallMillis) {
		this.responses.add(new StubResponse(status, new byte[0], null, true, stallMillis));
	}

	List<RecordedRequest> requests() {
		return List.copyOf(this.requests);
	}

	private void handle(HttpExchange exchange) throws IOException {
		byte[] requestBody = exchange.getRequestBody().readAllBytes();
		this.requests.add(new RecordedRequest(
				exchange.getRequestMethod(),
				exchange.getRequestURI(),
				Map.copyOf(exchange.getRequestHeaders()),
				requestBody));
		StubResponse response = this.responses.poll();
		if (response == null) {
			response = new StubResponse(500, "{}".getBytes(StandardCharsets.UTF_8), null, false, 0);
		}
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		if (response.declaredLength() != null) {
			exchange.getResponseHeaders().set(
					"Content-Length", Long.toString(response.declaredLength()));
			exchange.sendResponseHeaders(response.status(), response.declaredLength());
		}
		else if (response.chunked()) {
			exchange.sendResponseHeaders(response.status(), 0);
		}
		else {
			exchange.sendResponseHeaders(response.status(), response.body().length);
		}
		if (response.stallMillis() > 0) {
			try {
				Thread.sleep(response.stallMillis());
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
			}
		}
		if (response.body().length > 0) {
			try {
				exchange.getResponseBody().write(response.body());
			}
			catch (IOException ignored) {
				// Expected when the client rejects declared/streamed overflow.
			}
		}
		exchange.close();
	}

	@Override
	public void close() {
		this.server.stop(0);
		this.executor.shutdownNow();
	}

	record RecordedRequest(
			String method,
			URI uri,
			Map<String, List<String>> headers,
			byte[] body) {
	}

	private record StubResponse(
			int status,
			byte[] body,
			Long declaredLength,
			boolean chunked,
			long stallMillis) {
	}
}
