package com.pinpop.opsobservability.fixture;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import com.pinpop.modelinference.application.port.out.ProviderUsageObserver;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.gemini.JdkGeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opt-in W4 fixture. Boots the real role and observation bridge, then drives one production
 * Gemini adapter through a guarded numeric loopback origin. No product graph is enabled.
 * Coordination: ready.json -> an empty trigger file -> result.json -> an empty stop file.
 * Both roles use management port 9091, so launch them sequentially or in separate namespaces.
 */
public final class DevObservabilityFixture {
	private static final ObjectMapper JSON = JsonMapper.builder().build();
	private static final Duration MAX_LIFETIME = Duration.ofMinutes(10);
    static final java.net.ProxySelector DIRECT = new java.net.ProxySelector() {
        @Override public java.util.List<java.net.Proxy> select(URI uri) { return java.util.List.of(java.net.Proxy.NO_PROXY); }
        @Override public void connectFailed(URI uri, java.net.SocketAddress address, java.io.IOException failure) { }
    };

	private DevObservabilityFixture() { }

	public static void main(String[] args) throws Exception {
		if (args.length != 3 || !(args[0].equals("api") || args[0].equals("worker")))
			throw new IllegalArgumentException("expected role, owned temporary coordination directory, numeric loopback origin");
		rejectCredentials(System.getenv());
		URI origin = loopbackOrigin(args[2]);
		Path directory = ownedDirectory(args[1]);
		String role = args[0];
		Path password = directory.resolve("synthetic-password");
		Path keyStore = directory.resolve("synthetic.p12");
		Path certificate = directory.resolve("synthetic-cert.pem");
		write(password, UUID.randomUUID().toString());
		write(directory.resolve("synthetic-provider-key"), "offline-fixture");
		keytool(directory, "-genkeypair", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048",
				"-validity", "1", "-dname", "CN=127.0.0.1", "-ext", "SAN=IP:127.0.0.1",
				"-storetype", "PKCS12", "-keystore", keyStore.toString(),
				"-storepass:file", password.toString(), "-keypass:file", password.toString(), "-noprompt");
		Files.setPosixFilePermissions(keyStore, PosixFilePermissions.fromString("rw-------"));
		keytool(directory, "-exportcert", "-rfc", "-alias", "fixture", "-keystore", keyStore.toString(),
				"-storepass:file", password.toString(), "-file", certificate.toString());
		Map<String, Object> properties = new HashMap<>();
		properties.put("spring.profiles.active", role);
		properties.put("spring.config.location", "classpath:/");
		properties.put("server.address", "127.0.0.1");
		properties.put("server.port", "0");
		properties.put("server.ssl.enabled", role.equals("api"));
		properties.put("server.ssl.key-store", keyStore.toUri().toString());
		properties.put("server.ssl.key-store-password", Files.readString(password));
		properties.put("server.ssl.key-store-type", "PKCS12");
		properties.put("management.server.address", "127.0.0.1");
		properties.put("management.server.port", "9091");
		properties.put("management.server.ssl.enabled", false);
		properties.put("management.health.rabbit.enabled", false);
		properties.put("PINPOP_RABBITMQ_PASSWORD", "offline-fixture");
		properties.put("SERVER_SHUTDOWN", "graceful");
		properties.put("SPRING_LIFECYCLE_TIMEOUTPERSHUTDOWNPHASE", "110s");
		properties.put("server.shutdown", "graceful");
        properties.put("spring.lifecycle.timeout-per-shutdown-phase", role.equals("api") ? "110s" : "30s");
        var environment = new org.springframework.core.env.StandardEnvironment();
        environment.getPropertySources().remove("systemEnvironment");
        environment.getPropertySources().remove("systemProperties");
        environment.getPropertySources().addFirst(new MapPropertySource("offline-fixture", properties));
        var builder = new SpringApplicationBuilder(PinpopBackendApplication.class, RabbitFixture.class)
                .environment(environment).profiles(role);
		try (var context = builder.run();
				JdkGeminiHttpTransport transport = new JdkGeminiHttpTransport(HttpClient.newBuilder()
						.connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).proxy(DIRECT).build())) {
			GeminiHttpTransport guarded = (request, cap) -> {
				if (!origin.equals(URI.create(request.uri().getScheme() + "://" + request.uri().getRawAuthority())))
					throw new IllegalArgumentException("fixture transport origin changed");
				return transport.send(request, cap);
			};
			var adapter = new GeminiModelTransport(new GeminiExchange(guarded),
					new NetworkntModelOutputSchemaValidator(), context.getBean(ObjectMapper.class),
					context.getBean(ProviderUsageObserver.class));
			int port = ((WebServerApplicationContext) context).getWebServer().getPort();
			write(directory.resolve("ready.json"), JSON.writeValueAsString(Map.of(
					"schemaVersion", 1, "role", role, "businessBaseUri", (role.equals("api") ? "https" : "http") + "://127.0.0.1:" + port,
					"managementBaseUri", "http://127.0.0.1:9091", "certificate", certificate.toString())));
			boolean triggered = false;
			long deadline = System.nanoTime() + MAX_LIFETIME.toNanos();
			while (System.nanoTime() < deadline) {
				if (signal(directory.resolve("stop"))) return;
				if (signal(directory.resolve("trigger"))) {
					if (triggered) throw new IllegalStateException("fixture accepts one trigger");
					triggered = true;
					Files.delete(directory.resolve("trigger"));
					var request = new ModelTransportRequest(new ModelProviderSnapshot(
							Files.readString(directory.resolve("synthetic-provider-key")), origin, Duration.ofSeconds(3)),
							"gemini-3.5-flash-lite", "Return one synthetic object", "{\"type\":\"object\"}",
							role + " offline fixture", 16_384, Duration.ofSeconds(3), () -> false);
					ModelTransportResult result = adapter.send(request);
					write(directory.resolve("result.json"), JSON.writeValueAsString(Map.of(
							"schemaVersion", 1, "role", role, "outcome", result instanceof ModelTransportResult.Succeeded ? "succeeded" : "failed")));
				}
				Thread.sleep(100);
			}
			throw new IllegalStateException("fixture coordination expired");
		}
	}

	static URI loopbackOrigin(String value) {
		URI uri = URI.create(value);
		if (!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getPort() < 1 || uri.getPort() > 65535
				|| uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
				|| !(uri.getRawPath().isEmpty())) throw new IllegalArgumentException("fixture origin must be numeric loopback HTTP with an explicit port");
		return uri;
	}

	static void rejectCredentials(Map<String, String> environment) {
		for (var row : environment.entrySet()) {
			String name = row.getKey();
			if (!row.getValue().isBlank() && (name.startsWith("AWS_") || name.startsWith("APIFY_")
					|| name.startsWith("TAVILY_") || name.startsWith("MODEL_INFERENCE_") || name.startsWith("KAKAO_")
					|| name.startsWith("PINPOP_KAKAO_") || name.startsWith("PINPOP_PLACE_ENRICHMENT_TAVILY_")
					|| name.startsWith("PINPOP_WORKER_APIFY_") || name.startsWith("PINPOP_WORKER_MODEL_INFERENCE_")
					|| name.startsWith("PINPOP_WORKER_KAKAO_")
					|| name.startsWith("SPRING_") || name.startsWith("PINPOP_PROVIDER_PRICE_")))
				throw new IllegalArgumentException("fixture refuses inherited external configuration");
		}
	}

	private static Path ownedDirectory(String value) throws Exception {
		Path path = Path.of(value).toAbsolutePath().normalize();
		Path real = path.toRealPath();
		Path temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
		Path sharedTemp = Path.of("/tmp").toRealPath();
		if (!path.equals(real) || !(real.startsWith(temp) || real.startsWith(sharedTemp))
				|| real.equals(temp) || real.equals(sharedTemp) || !Files.isDirectory(real, LinkOption.NOFOLLOW_LINKS)
				|| !Files.getOwner(real).getName().equals(System.getProperty("user.name")))
			throw new IllegalArgumentException("fixture requires an owned temporary directory");
		try (var entries = Files.list(real)) {
			if (entries.findAny().isPresent()) throw new IllegalArgumentException("fixture directory must be empty");
		}
		Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("rwx------"));
		return real;
	}

	private static boolean signal(Path path) throws Exception {
		if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false;
		if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) != 0)
			throw new IllegalArgumentException("fixture signal must be an empty regular file");
		return true;
	}

	private static void write(Path path, String content) throws Exception {
		Files.writeString(path, content, java.nio.file.StandardOpenOption.CREATE_NEW);
		Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
	}

	private static void keytool(Path directory, String... arguments) throws Exception {
		var command = new java.util.ArrayList<String>();
		command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
		command.addAll(java.util.List.of(arguments));
		Process process = new ProcessBuilder(command).redirectErrorStream(true)
				.redirectOutput(directory.resolve("keytool.log").toFile()).start();
		if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IllegalStateException("fixture key generation expired"); }
		if (process.exitValue() != 0) throw new IllegalStateException("fixture key generation failed");
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class RabbitFixture {
        @Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(ProviderUsageObserver.class)
        ProviderUsageObserver fixtureModelObserver(org.springframework.beans.factory.ObjectProvider<com.pinpop.opsobservability.application.port.in.ProviderTelemetry> telemetry) {
            return com.pinpop.modelinference.bootstrap.ModelInferenceBootstrapConfiguration.modelinferenceProviderUsageObserver(telemetry);
        }
		@Bean org.springframework.amqp.rabbit.connection.ConnectionFactory fixtureRabbitConnectionFactory() {
			var factory = mock(org.springframework.amqp.rabbit.connection.ConnectionFactory.class);
			when(factory.createConnection()).thenReturn(mock(org.springframework.amqp.rabbit.connection.Connection.class));
			return factory;
		}
	}
}
