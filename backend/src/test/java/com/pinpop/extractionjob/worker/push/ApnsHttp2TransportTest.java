package com.pinpop.extractionjob.worker.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.URI;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.sun.net.httpserver.HttpServer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class ApnsHttp2TransportTest {

	private static final Instant NOW = Instant.parse("2026-09-15T00:00:00Z");
	private static final String RESUME = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

	@Test
	void completeExchangeDeadlineCancelsABodyThatStallsAfterHeaders() throws Exception {
		var release = new CountDownLatch(1);
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/stall", exchange -> {
			try {
				exchange.sendResponseHeaders(200, 1000);
				exchange.getResponseBody().write('{');
				exchange.getResponseBody().flush();
				release.await(20, TimeUnit.SECONDS);
			} catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			finally { exchange.close(); }
		});
		server.start();
		try {
			var transport = transport(Clock.systemUTC());
			var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/stall"))
					.GET().build();
			long started = System.nanoTime();
			assertThatThrownBy(() -> transport.exchange(request)).isInstanceOf(IllegalStateException.class)
					.hasMessage("APNs request failed");
			assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isBetween(9000L, 15000L);
		} finally { release.countDown(); server.stop(0); }
	}

	@Test
	void requestUsesJsonHttp2ApnsContractWithoutPuttingRoutingSecretsInThePath() throws Exception {
		var transport = transport(new MutableClock(NOW));

		HttpRequest request = transport.httpRequest(new ApnsTransport.Request(
				"00112233445566778899aabbccddeeff", "SANDBOX", "com.pinpop.app",
				UUID.randomUUID(), "job-revision-2", "EXTRACTION_READY", RESUME,
				NOW.plusSeconds(60)));

		assertThat(request.uri().toString()).isEqualTo(
				"https://api.sandbox.push.apple.com/3/device/00112233445566778899aabbccddeeff");
		assertThat(request.version()).contains(HttpClient.Version.HTTP_2);
		assertThat(request.headers().firstValue("content-type")).contains("application/json");
		assertThat(request.headers().firstValue("apns-topic")).contains("com.pinpop.app");
		assertThat(request.headers().firstValue("apns-push-type")).contains("alert");
		assertThat(request.headers().firstValue("authorization")).hasValueSatisfying(
				value -> assertThat(value).startsWith("bearer "));
		assertThat(request.uri().toString()).doesNotContain(RESUME, "job-revision-2");
	}

    @Test void brandedPayloadMatchesTheStrictConsumerContractForAllEvents() throws Exception {
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        for(String type:java.util.List.of("EXTRACTION_PROCESSING","EXTRACTION_READY","EXTRACTION_FAILED")){
            var payload=json.readTree(ApnsHttp2Transport.payload(type,RESUME));
            assertThat(payload.size()).isEqualTo(4);assertThat(payload.path("schemaVersion").asString()).isEqualTo("native-extraction-notification.v1");
            assertThat(payload.path("type").asString()).isEqualTo(type);assertThat(payload.path("resumeId").asString()).isEqualTo(RESUME);
            assertThat(payload.path("aps").size()).isEqualTo(2);assertThat(payload.path("aps").path("sound").asString()).isEqualTo("default");
            var alert=payload.path("aps").path("alert");assertThat(alert.size()).isEqualTo(2);assertThat(alert.path("title").asString()).isEqualTo("도토링크");
            assertThat(alert.path("body").asString()).isEqualTo(type.equals("EXTRACTION_PROCESSING")?"추출 진행 중이에요. 완료되면 알려드릴게요.":type.equals("EXTRACTION_READY")?"추출이 완료되었어요. 장소를 선택해 주세요!":"정확한 장소를 찾지 못했어요. 직접 찾기로 장소를 찾아 저장해주세요.");
        }
    }

	@Test
	void cachedProviderTokenIsDiscardedWhenTheClockMovesBehindItsIssuedAt() throws Exception {
		MutableClock clock = new MutableClock(NOW);
		var transport = transport(clock);

		String first = transport.providerToken();
		assertThat(transport.providerToken()).isEqualTo(first);
		clock.set(NOW.minusSeconds(60));
		String rolledBack = transport.providerToken();

		assertThat(rolledBack).isNotEqualTo(first);
		String claims = new String(Base64.getUrlDecoder().decode(rolledBack.split("\\.")[1]));
		assertThat(claims).contains("\"iat\":" + NOW.minusSeconds(60).getEpochSecond());
	}

	@Test
	void acceptsCanonicalBase64OfApplePemP8Bytes() throws Exception {
		KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
		keys.initialize(new ECGenParameterSpec("secp256r1"));
		byte[] der = keys.generateKeyPair().getPrivate().getEncoded();
		// Create the PEM entirely at runtime; no credential-shaped fixture is stored.
		String delimiter = "-".repeat(5);
		String pem = "%sBEGIN PRIVATE KEY%s\n%s\n%sEND PRIVATE KEY%s\n".formatted(
				delimiter, delimiter,
				Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der),
				delimiter, delimiter);
		String binding = Base64.getEncoder().encodeToString(
				pem.getBytes(StandardCharsets.US_ASCII));

		assertThatCode(() -> new ApnsHttp2Transport(
				"ABCDEFGHIJ", "1234567890", binding, Clock.systemUTC()))
				.doesNotThrowAnyException();
	}

	private static ApnsHttp2Transport transport(Clock clock) throws Exception {
		KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
		keys.initialize(new ECGenParameterSpec("secp256r1"));
		PrivateKey privateKey = keys.generateKeyPair().getPrivate();
		return new ApnsHttp2Transport("ABCDEFGHIJ", "1234567890", privateKey, clock,
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build());
	}

	private static final class MutableClock extends Clock {
		private Instant instant;

		private MutableClock(Instant instant) {
			this.instant = instant;
		}

		private void set(Instant instant) {
			this.instant = instant;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return this.instant;
		}
	}
}
