import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** Test-only Java agent that denies every non-loopback JDK HttpClient request. */
public final class PinPopNonLoopbackHttpGuard {

	private static final String ACTIVE_PROPERTY = "pinpop.auth.network-deny.active";

	private PinPopNonLoopbackHttpGuard() {
	}

	public static void premain(String arguments) {
		ProxySelector.setDefault(new LoopbackOnlyProxySelector());
		System.setProperty(ACTIVE_PROPERTY, "true");
	}

	public static void main(String[] arguments) throws Exception {
		if (!"true".equals(System.getProperty(ACTIVE_PROPERTY))) {
			throw new IllegalStateException("non-loopback guard agent is not active");
		}
		verifyLoopbackAllowed();
		verifyNonLoopbackDenied();
	}

	private static void verifyLoopbackAllowed() throws Exception {
		try (ServerSocket server = new ServerSocket()) {
			server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
			Thread responder = new Thread(() -> respondOnce(server),
					"pinpop-auth-network-deny-sentinel");
			responder.start();
			HttpResponse<Void> response = client().send(HttpRequest.newBuilder()
					.uri(URI.create("http://127.0.0.1:" + server.getLocalPort() + "/sentinel"))
					.timeout(Duration.ofSeconds(2)).GET().build(),
					HttpResponse.BodyHandlers.discarding());
			responder.join(Duration.ofSeconds(2));
			if (response.statusCode() != 204 || responder.isAlive()) {
				throw new IllegalStateException("loopback network sentinel failed");
			}
		}
	}

	private static void respondOnce(ServerSocket server) {
		try (Socket socket = server.accept()) {
			socket.getInputStream().readNBytes(1);
			socket.getOutputStream().write(
					"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".getBytes(
							java.nio.charset.StandardCharsets.US_ASCII));
			socket.getOutputStream().flush();
		}
		catch (IOException failure) {
			throw new IllegalStateException("loopback network sentinel failed", failure);
		}
	}

	private static void verifyNonLoopbackDenied() throws Exception {
		try {
			client().send(HttpRequest.newBuilder()
					.uri(URI.create("https://192.0.2.1/sentinel"))
					.timeout(Duration.ofSeconds(1)).GET().build(),
					HttpResponse.BodyHandlers.discarding());
			throw new IllegalStateException("non-loopback network sentinel escaped");
		}
		catch (NonLoopbackNetworkDenied expected) {
			// The selector rejects the literal TEST-NET target before a connection is attempted.
		}
		catch (IOException failure) {
			if (!causedByNetworkDeny(failure)) {
				throw failure;
			}
		}
	}

	private static boolean causedByNetworkDeny(Throwable failure) {
		Throwable current = failure;
		for (int depth = 0; current != null && depth < 16; depth++) {
			if (current instanceof NonLoopbackNetworkDenied) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	private static HttpClient client() {
		return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
				.followRedirects(HttpClient.Redirect.NEVER).build();
	}

	private static final class LoopbackOnlyProxySelector extends ProxySelector {

		@Override
		public List<Proxy> select(URI uri) {
			if (uri != null && loopback(uri.getHost())) {
				return List.of(Proxy.NO_PROXY);
			}
			throw new NonLoopbackNetworkDenied();
		}

		@Override
		public void connectFailed(URI uri, SocketAddress address, IOException failure) {
			// No fallback proxy or alternate route is permitted.
		}

		private static boolean loopback(String host) {
			if (host == null) {
				return false;
			}
			String canonical = host.toLowerCase(java.util.Locale.ROOT);
			if (canonical.equals("localhost") || canonical.equals("::1")
					|| canonical.equals("[::1]")
					|| canonical.equals("0:0:0:0:0:0:0:1")) {
				return true;
			}
			if (!canonical.startsWith("127.")) {
				return false;
			}
			String[] parts = canonical.split("\\.", -1);
			if (parts.length != 4) {
				return false;
			}
			for (String part : parts) {
				try {
					int octet = Integer.parseInt(part);
					if (octet < 0 || octet > 255 || !Integer.toString(octet).equals(part)) {
						return false;
					}
				}
				catch (NumberFormatException malformed) {
					return false;
				}
			}
			return true;
		}
	}

	private static final class NonLoopbackNetworkDenied extends SecurityException {

		private static final long serialVersionUID = 1L;

		private NonLoopbackNetworkDenied() {
			super("non-loopback JDK HttpClient access denied");
		}
	}
}
