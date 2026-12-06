package com.pinpop.modelinference.infrastructure.gemini;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Locale;
import java.util.Set;

/** Test-only network guard that rejects production before DNS or a socket is reached. */
public final class LoopbackOnlyGeminiHttpTransport implements GeminiHttpTransport {

	private static final Set<String> LOOPBACK_HOSTS =
			Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

	private final GeminiHttpTransport delegate;

	public LoopbackOnlyGeminiHttpTransport(GeminiHttpTransport delegate) {
		this.delegate = delegate;
	}

	@Override
	public GeminiBoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, GeminiResponseTooLargeException,
			GeminiProtocolException {
		if (request == null || !isLoopback(request.uri())) {
			throw new AssertionError("test transport blocked a non-loopback Gemini request");
		}
		return this.delegate.send(request, capBytes);
	}

	private static boolean isLoopback(URI uri) {
		if (uri == null || !"http".equals(uri.getScheme()) || uri.getRawUserInfo() != null
				|| uri.getPort() < 1) {
			return false;
		}
		String host = uri.getHost();
		if (host == null) {
			return false;
		}
		String bare = host.length() > 1 && host.charAt(0) == '['
				&& host.charAt(host.length() - 1) == ']'
						? host.substring(1, host.length() - 1)
						: host;
		return LOOPBACK_HOSTS.contains(bare.toLowerCase(Locale.ROOT));
	}

	@Override
	public void close() {
		this.delegate.close();
	}
}
