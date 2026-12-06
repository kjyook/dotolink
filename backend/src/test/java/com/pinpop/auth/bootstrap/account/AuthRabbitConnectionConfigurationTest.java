package com.pinpop.auth.bootstrap.account;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Exercises real TLS, including receipt of the AMQP header only after certificate validation. */
public class AuthRabbitConnectionConfigurationTest {

	@TempDir
	Path directory;

	@Test
	void apiFactoryUsesTrustedCaAndVerifiesHostname() throws Exception {
		verifyTls(directory, environment -> AuthRabbitConnectionConfiguration.create(
				AuthRabbitSettings.from(environment), 1));
	}

	@FunctionalInterface
	public interface Factory {
		CachingConnectionFactory create(MockEnvironment environment) throws Exception;
	}

	public static void verifyTls(Path directory, Factory factory) throws Exception {
		Path store = directory.resolve("server.p12");
		Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
				"-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
				"-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", "fixture-password",
				"-keypass", "fixture-password", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost",
				"-validity", "1", "-noprompt").redirectErrorStream(true)
				.redirectOutput(directory.resolve("keytool.log").toFile()).start();
		if (!keytool.waitFor(20, TimeUnit.SECONDS)) {
			keytool.destroyForcibly();
			throw new AssertionError("test certificate generation timed out");
		}
		assertEquals(0, keytool.exitValue());
		KeyStore keys = KeyStore.getInstance("PKCS12");
		try (var input = Files.newInputStream(store)) {
			keys.load(input, "fixture-password".toCharArray());
		}
		KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		km.init(keys, "fixture-password".toCharArray());
		SSLContext server = SSLContext.getInstance("TLS");
		server.init(km.getKeyManagers(), null, null);
		SSLContext original = SSLContext.getDefault();
		try {
			for (boolean trusted : new boolean[] {true, false}) {
				KeyStore trust = KeyStore.getInstance("PKCS12");
				trust.load(null, null);
				if (trusted) trust.setCertificateEntry("server", keys.getCertificate("server"));
				TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
				tm.init(trust);
				SSLContext client = SSLContext.getInstance("TLS");
				client.init(null, tm.getTrustManagers(), null);
				SSLContext.setDefault(client);
				for (String hostname : trusted ? new String[] {"localhost", "127.0.0.1"} : new String[] {"localhost"}) {
					assertHandshake(server, factory, hostname, trusted && hostname.equals("localhost"));
				}
			}
		}
		finally {
			SSLContext.setDefault(original);
		}
	}

	private static void assertHandshake(SSLContext serverContext, Factory factory, String hostname,
			boolean expected) throws Exception {
		try (SSLServerSocket server = (SSLServerSocket) serverContext.getServerSocketFactory().createServerSocket(0)) {
			server.setSoTimeout(3000);
			CompletableFuture<Boolean> received = CompletableFuture.supplyAsync(() -> {
				try (SSLSocket socket = (SSLSocket) server.accept()) {
					socket.setSoTimeout(3000);
					socket.startHandshake();
					return Arrays.equals(socket.getInputStream().readNBytes(4), new byte[] {'A', 'M', 'Q', 'P'});
				}
				catch (IOException failure) {
					return false;
				}
			});
			MockEnvironment environment = new MockEnvironment()
					.withProperty("PINPOP_RABBITMQ_HOST", hostname)
					.withProperty("PINPOP_RABBITMQ_PORT", Integer.toString(server.getLocalPort()))
					.withProperty("PINPOP_RABBITMQ_VHOST", "/pinpop")
					.withProperty("PINPOP_RABBITMQ_USERNAME", "fixture")
					.withProperty("PINPOP_RABBITMQ_PASSWORD", "fixture-password")
					.withProperty("PINPOP_RABBITMQ_TLS_ENABLED", "true");
			CachingConnectionFactory connection = factory.create(environment);
			try {
				// The TLS-only peer closes after the protocol header, so AMQP itself cannot connect.
				assertThrows(Exception.class, () -> connection.getRabbitConnectionFactory().newConnection());
				assertEquals(expected, received.get(5, TimeUnit.SECONDS), hostname + " trusted handshake");
			}
			finally {
				connection.destroy();
			}
		}
	}
}
