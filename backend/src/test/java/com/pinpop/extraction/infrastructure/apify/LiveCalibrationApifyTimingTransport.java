package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Test-classpath-only timing seam that classifies the production Apify vocabulary by reading
 * {@link ApifyProtocol} directly. It never retains a request, URI, header, body or response.
 */
public final class LiveCalibrationApifyTimingTransport implements ApifyHttpTransport {

	public enum Stage {
		ACQUISITION,
		CLEANUP
	}

	public interface Listener {

		Object before(Stage stage, boolean actorCreate);

		void after(Object token, boolean exchangeSucceeded);
	}

	private final ApifyHttpTransport delegate;
	private final Listener listener;

	public LiveCalibrationApifyTimingTransport(
			ApifyHttpTransport delegate,
			Listener listener) {
		this.delegate = Objects.requireNonNull(delegate, "delegate");
		this.listener = Objects.requireNonNull(listener, "listener");
	}

	@Override
	public BoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
		Classification classification = classify(request);
		Object token = this.listener.before(classification.stage, classification.actorCreate);
		boolean succeeded = false;
		try {
			BoundedResponse response = this.delegate.send(request, capBytes);
			succeeded = true;
			return response;
		}
		finally {
			this.listener.after(token, succeeded);
		}
	}

	private static Classification classify(HttpRequest request) {
		Objects.requireNonNull(request, "request");
		URI uri = request.uri();
		String path = uri.getRawPath();
		String productionBasePath = ApifyProtocol.PRODUCTION_BASE_URI.getRawPath();
		if (!productionBasePath.isEmpty() && path.startsWith(productionBasePath + "/")) {
			path = path.substring(productionBasePath.length());
		}
		String method = request.method();
		Map<String, String> query = parseQuery(uri);
		List<Classification> matches = new ArrayList<>();
		if ("POST".equals(method) && ApifyProtocol.RUN_CREATE_PATH.equals(path)
				&& isCreateQuery(query)) {
			matches.add(new Classification(Stage.ACQUISITION, true));
		}
		if ("GET".equals(method)
				&& isProviderPath(path, ApifyProtocol.RUN_PATH_PREFIX, "")
				&& query.equals(Map.of("waitForFinish",
						ApifyProtocol.ACQUISITION_WAIT_FOR_FINISH_SECONDS))) {
			matches.add(new Classification(Stage.ACQUISITION, false));
		}
		if ("GET".equals(method)
				&& isProviderPath(path, ApifyProtocol.DATASET_PATH_PREFIX,
						ApifyProtocol.DATASET_ITEMS_PATH_SUFFIX)
				&& query.equals(Map.of(
						"limit", ApifyProtocol.DATASET_LIMIT,
						"fields", ApifyProtocol.DATASET_FIELDS_QUERY_VALUE))) {
			matches.add(new Classification(Stage.ACQUISITION, false));
		}
		if ("POST".equals(method)
				&& isProviderPath(path, ApifyProtocol.RUN_PATH_PREFIX,
						ApifyProtocol.ABORT_PATH_SUFFIX)
				&& query.equals(Map.of("gracefully", "false"))) {
			matches.add(new Classification(Stage.CLEANUP, false));
		}
		if ("GET".equals(method)
				&& isProviderPath(path, ApifyProtocol.RUN_PATH_PREFIX, "")
				&& query.equals(Map.of("waitForFinish",
						ApifyProtocol.CLEANUP_WAIT_FOR_FINISH_SECONDS))) {
			matches.add(new Classification(Stage.CLEANUP, false));
		}
		if ("DELETE".equals(method)
				&& query.isEmpty()
				&& (isProviderPath(path, ApifyProtocol.DATASET_PATH_PREFIX, "")
						|| isProviderPath(path, ApifyProtocol.KEY_VALUE_STORE_PATH_PREFIX, "")
						|| isProviderPath(path, ApifyProtocol.REQUEST_QUEUE_PATH_PREFIX, "")
						|| isProviderPath(path, ApifyProtocol.RUN_PATH_PREFIX, ""))) {
			matches.add(new Classification(Stage.CLEANUP, false));
		}
		if (matches.size() != 1) {
			throw new IllegalStateException("unclassified Apify calibration exchange");
		}
		return matches.getFirst();
	}

	private static boolean isCreateQuery(Map<String, String> query) {
		return query.keySet().equals(java.util.Set.of(
				"build", "timeout", "waitForFinish", "maxTotalChargeUsd", "restartOnError"))
				&& query.get("build").matches("[0-9]+[.][0-9]+[.][0-9]+")
				&& ApifyProtocol.ACTOR_TIMEOUT_SECONDS.equals(query.get("timeout"))
				&& ApifyProtocol.ACQUISITION_WAIT_FOR_FINISH_SECONDS.equals(
						query.get("waitForFinish"))
				&& query.get("maxTotalChargeUsd").matches("0[.]0[1-5]")
				&& "false".equals(query.get("restartOnError"));
	}

	private static boolean isProviderPath(String path, String prefix, String suffix) {
		if (!path.startsWith(prefix) || !path.endsWith(suffix)) {
			return false;
		}
		int end = path.length() - suffix.length();
		if (end < prefix.length()) {
			return false;
		}
		return ApifyProtocol.isValidProviderId(path.substring(prefix.length(), end));
	}

	private static Map<String, String> parseQuery(URI uri) {
		String raw = uri.getRawQuery();
		if (raw == null) {
			return Map.of();
		}
		Map<String, String> result = new LinkedHashMap<>();
		try {
			for (String pair : raw.split("&", -1)) {
				int separator = pair.indexOf('=');
				if (separator < 1 || separator != pair.lastIndexOf('=')) {
					throw new IllegalStateException("unclassified Apify calibration exchange");
				}
				String name = URLDecoder.decode(
						pair.substring(0, separator), StandardCharsets.UTF_8);
				String value = URLDecoder.decode(
						pair.substring(separator + 1), StandardCharsets.UTF_8);
				if (result.putIfAbsent(name, value) != null) {
					throw new IllegalStateException("unclassified Apify calibration exchange");
				}
			}
		}
		catch (IllegalArgumentException exception) {
			throw new IllegalStateException("unclassified Apify calibration exchange", exception);
		}
		return Map.copyOf(result);
	}

	private record Classification(Stage stage, boolean actorCreate) {
	}
}
