package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Locale;
import java.util.Set;

/**
 * Test-only outbound guard. It rejects a non-loopback destination before the delegate can resolve
 * DNS or open a socket, so an accidentally production-wired client fails the test instead of
 * reaching Apify.
 */
public final class LoopbackOnlyApifyHttpTransport implements ApifyHttpTransport {

	private static final Set<String> LOOPBACK_HOSTS =
			Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

	private final ApifyHttpTransport delegate;

	public LoopbackOnlyApifyHttpTransport(ApifyHttpTransport delegate) {
		if (delegate == null) {
			throw new IllegalArgumentException("delegate must be present");
		}
		this.delegate = delegate;
	}

	@Override
	public BoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
		if (request == null || !isAllowedLoopback(request.uri())) {
			throw new AssertionError("test transport blocked a non-loopback provider request");
		}
		return this.delegate.send(request, capBytes);
	}

    @Override
    public BoundedResponse send(HttpRequest request, int capBytes, ApifyTransportObservation observation)
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        if (request == null || !isAllowedLoopback(request.uri())) {
            throw new AssertionError("test transport blocked a non-loopback provider request");
        }
        return this.delegate.send(request, capBytes, observation);
    }

	private static boolean isAllowedLoopback(URI uri) {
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
}
