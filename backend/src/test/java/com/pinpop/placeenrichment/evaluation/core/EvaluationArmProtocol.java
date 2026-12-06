package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Fixed provider-independent acquisition requests consumed by the later gated runner. */
public final class EvaluationArmProtocol {

	public static final String VERSION = "acquisition-profile.v1";

	private EvaluationArmProtocol() {
	}

	public static Map<String, Object> search(Target target) {
		String address = target.roadAddress() != null ? target.roadAddress() : target.lotAddress();
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("query", target.name() + " " + address
				+ " 메뉴 가격 주차 영업시간 대표 메뉴 특징 방문 후기");
		body.put("search_depth", "basic");
		body.put("max_results", SEARCH_RESULT_CAP);
		body.put("include_raw_content", "markdown");
		body.put("include_usage", true);
		body.put("include_answer", false);
		body.put("include_images", false);
		return Map.copyOf(body);
	}

	public static Map<String, Object> commonExtract(URI kakaoPlaceUrl) {
		return extractBody(List.of(kakaoPlaceUrl), "advanced");
	}

	public static Map<String, Object> candidateExtract(List<SourceDocument> sources) {
		require(!sources.isEmpty() && sources.size() <= EXTRACT_SOURCE_CAP,
				"candidate Extract source cap exceeded");
		return extractBody(sources.stream().map(SourceDocument::url).toList(), "basic");
	}

	public static Map<String, Object> judgeEvidenceExtract(List<URI> citationUrls) {
		require(!citationUrls.isEmpty() && citationUrls.size() <= JUDGE_EVIDENCE_URL_CAP,
				"Judge evidence citation cap exceeded");
		return extractBody(citationUrls, "basic");
	}

	private static Map<String, Object> extractBody(List<URI> urls, String depth) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("urls", urls.stream().map(URI::toASCIIString).toList());
		body.put("extract_depth", depth);
		body.put("format", "markdown");
		body.put("include_images", false);
		body.put("include_favicon", false);
		body.put("include_usage", true);
		return Map.copyOf(body);
	}

	/** Work and closure may configure only explicit loopback HTTP endpoints. */
	public static URI requireOfflineEndpoint(URI endpoint) {
		require(endpoint != null && endpoint.isAbsolute() && endpoint.getRawUserInfo() == null
				&& endpoint.getRawQuery() == null && endpoint.getRawFragment() == null
				&& "http".equals(endpoint.getScheme()) && endpoint.getPort() > 0,
				"offline endpoint must be explicit loopback HTTP with a port");
		String host = endpoint.getHost();
		String bareHost = host != null && host.length() > 1 && host.charAt(0) == '['
				&& host.charAt(host.length() - 1) == ']'
						? host.substring(1, host.length() - 1) : host;
		require(bareHost != null && (bareHost.equalsIgnoreCase("localhost")
				|| bareHost.matches("127(?:\\.[0-9]{1,3}){3}")
				|| bareHost.equals("::1") || bareHost.equals("0:0:0:0:0:0:0:1")),
				"offline evaluation refuses non-loopback provider endpoints");
		return endpoint;
	}

	/** The delegate is reached only after the endpoint passes the offline boundary. */
	public static <T> T offlineCall(URI endpoint, Supplier<T> delegate) {
		requireOfflineEndpoint(endpoint);
		return java.util.Objects.requireNonNull(delegate, "delegate").get();
	}
}
