package com.pinpop.placeenrichment.infrastructure.tavily;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation.Stage.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.KakaoMapEvidence;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import java.util.function.Consumer;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Page;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Layer;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.ImageInput;
import tools.jackson.databind.JsonNode;

/** Search10/select3 and bounded URL-scoped Basic→Advanced fallback. No raw telemetry. */
public final class TavilyMapFirstSourceAdapter implements MapFirstSourcePort {
	private static final int BODY_CAP = 32 * 1024 * 1024;
	private static final Pattern LIST = Pattern.compile("(?iu)(?:맛집|카페)\\s*(?:추천|목록|리스트)|\\d+\\s*곳|(?:^|/)(?:list|search|category|tags?)(?:/|$)");
	private final TavilyEndpoint endpoint;
	private final TavilyHttpTransport transport;
	private final MapFirstCallAccess access;
	public TavilyMapFirstSourceAdapter(TavilyEndpoint endpoint, TavilyHttpTransport transport, MapFirstCallAccess access) {
		this.endpoint = Objects.requireNonNull(endpoint); this.transport = Objects.requireNonNull(transport);
		this.access = Objects.requireNonNull(access);
	}
	@Override public BasicBatch map(String placeId, MapFirstEnrichmentPort.CallControl control) { return map(placeId, control, null); }
	@Override public BasicBatch mapWithImages(String placeId, MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		return map(placeId, control, Objects.requireNonNull(images));
	}
	private BasicBatch map(String placeId, MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		List<Page> captured = new ArrayList<>();
		BasicBatch batch = extract(List.of(KakaoMapEvidence.placeUrl(placeId)), KakaoMapEvidence.request(placeId),
				TAVILY_MAP, Duration.ofSeconds(60), images == null ? null : captured::add);
		recordExhaustedFailures(batch.failedResults());
		KakaoMapEvidence.Capture capture = KakaoMapEvidence.capture(placeId, batch);
		if (images != null && capture.usable()) captured.forEach(images);
		for (SourceDocument source : capture.sources()) this.access.source(source, "TAVILY_EXTRACT");
		return batch;
	}
	@Override public SearchAcquisition search(TargetProfile target, Set<Field> missing, MapFirstEnrichmentPort.CallControl control) {
		return search(target, missing, control, null);
	}
	@Override public SearchAcquisition searchWithImages(TargetProfile target, Set<Field> missing,
			MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		return search(target, missing, control, Objects.requireNonNull(images));
	}
	private SearchAcquisition search(TargetProfile target, Set<Field> missing,
			MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		Map<String, Object> request = searchRequest(target, missing);
		if (images != null) request.put("include_images", true);
		try {
			return exchange(this.endpoint.searchUri(), request, TAVILY_SEARCH, Duration.ofSeconds(8), root -> {
			JsonNode results = root.get("results");
			if (results == null || !results.isArray() || results.size() > 10) throw invalid();
			List<SearchSource> sources = new ArrayList<>();
			List<Page> captured = new ArrayList<>();
			for (int i = 0; i < results.size(); i++) {
				JsonNode row = results.get(i);
				try {
					String raw = text(row, "raw_content"), snippet = text(row, "content");
					SourceCoverage coverage = raw == null || raw.isBlank() ? SourceCoverage.PARTIAL : SourceCoverage.FULL;
					String body = coverage == SourceCoverage.FULL ? raw : snippet;
					if (body == null || body.isBlank()) continue;
					if (bytes(body) + bytes(Objects.toString(text(row, "title"), "")) > INPUT_BYTE_CAP) {
						var fail = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INPUT_LIMIT, false, true);
						this.access.failure(fail); throw fail;
					}
					URI url = requiredUrl(row);
					String date = text(row, "published_date");
					Page page = images == null ? null : imagePage(url, Layer.SEARCH, body, row);
					String title = Objects.toString(text(row, "title"), "");
					SourceDocument doc = new SourceDocument("web-" + i, url, page == null ? title : page.redactTitle(title),
							page == null ? body : page.text(), date != null && bytes(date) <= 64 ? date : null,
							i, decimal(row.get("score"), BigDecimal.ONE));
					PageKind kind = LIST.matcher(doc.title() + "\n" + Objects.toString(url.getPath(), "")).find()
							? PageKind.LIST : containsBaseName(doc.title(), target.baseName()) ? PageKind.DETAIL : PageKind.UNKNOWN;
					String branch = inferredBranchSuffix(doc.title(), target.baseName());
					List<String> branches = explicitBodyBranchSuffixes(doc.text(), target.baseName());
					if (branch == null && branches.size() == 1) branch = branches.getFirst();
					if (branches.stream().map(diagnosticInput -> MapFirstSourceSelection.normalizeBranch(diagnosticInput)).distinct().count() > 1) kind = PageKind.LIST;
					String address = com.pinpop.placeenrichment.domain.mapfirst.StoreAddressEvidence.observed(
							target, null, doc.title(), doc.text(), kind);
					String otherName = titleNamesAnotherStore(doc.title(), target.baseName()) ? doc.title() : null;
					sources.add(new SearchSource(doc, kind, tier(url), coverage,
							new ExplicitIdentity(otherName, branch, address), Map.of()));
					if (page != null) captured.add(page);
				}
				catch (IllegalArgumentException invalidMember) {
					MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.SEARCH, MapFirstDiagnosticEvent.Branch.TAVILY_ROW_INVALID,
							MapFirstDiagnosticEvent.Outcome.REJECTED, MapFirstDiagnosticEvent.Reason.CONTENT_INVALID);
				}
			}
			if (!results.isEmpty() && sources.isEmpty()) throw invalid();
			if (images != null) captured.forEach(images);
			return new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_SUCCEEDED, sources, null, results.size());
			});
		}
		catch (MapFirstProviderFailure failure) {
			if (failure.hardStop()) throw failure;
			return new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_FAILED, List.of(), switch (failure.reason() ){
				case TIMEOUT -> SearchFailureReason.TIMEOUT; case RATE_LIMITED -> SearchFailureReason.RATE_LIMIT;
				case INVALID_OUTPUT -> SearchFailureReason.MALFORMED_RESPONSE; default -> SearchFailureReason.PROVIDER_ERROR;
			}, 0);
		}
		catch (IllegalArgumentException | tools.jackson.core.JacksonException malformed) {
			this.access.failure(invalid());
			return new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_FAILED, List.of(), SearchFailureReason.MALFORMED_RESPONSE, 0);
		}
	}
	@Override public AcquisitionBatch acquire(TargetProfile target, List<SearchSource> selected, MapFirstEnrichmentPort.CallControl control) {
		return acquire(target, selected, control, null);
	}
	@Override public AcquisitionBatch acquireWithImages(TargetProfile target, List<SearchSource> selected,
			MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		return acquire(target, selected, control, Objects.requireNonNull(images));
	}
	private AcquisitionBatch acquire(TargetProfile target, List<SearchSource> selected,
			MapFirstEnrichmentPort.CallControl control, Consumer<Page> images) {
		List<URI> urls = selected.stream().map(source -> source.document().url()).toList();
		List<Page> captured = new ArrayList<>();
		Consumer<Page> captureImages = images == null ? null : captured::add;
		BasicBatch basic = extract(urls, extractRequest(urls, ExtractDepth.BASIC), TAVILY_EXTRACT, Duration.ofSeconds(10), captureImages);
		List<SourceAcquisition> acquired = new ArrayList<>(); int advanced = 0;
		List<ProviderFailure> exhausted = new ArrayList<>();
		for (SearchSource source : selected) {
			URI url = source.document().url();
			List<ProviderResult> results = basic.results().stream().filter(row -> same(url, row.requestedUrl())).toList();
			List<ProviderFailure> failures = basic.failedResults().stream().filter(row -> same(url, row.requestedUrl())).toList();
			if (results.size() == 1 && failures.isEmpty()) {
				acquired.add(completeSuccess(target, source, results.getFirst(), ExtractDepth.BASIC, List.of()));
				continue;
			}
			ProviderFailure failure = failures.size() == 1 && results.isEmpty() ? failures.getFirst()
					: new ProviderFailure(url, FailureKind.PROVIDER_ERROR, null);
			List<Attempt> attempts = new ArrayList<>(List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.FAILURE, failure.kind(), Duration.ZERO)));
			if (failure.retryEligible()) {
				Duration delay = failure.retryAfter() == null ? DEFAULT_RETRY_BACKOFF : failure.retryAfter();
				if (delay.compareTo(Duration.ofSeconds(60)) <= 0 && this.access.remaining(Duration.ofSeconds(60)).compareTo(delay.plusMillis(100)) > 0) {
					this.access.check();
					try { Thread.sleep(delay.toMillis()); }
					catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw cancelled(); }
					advanced++;
					BasicBatch retry = extract(List.of(url), extractRequest(List.of(url), ExtractDepth.ADVANCED), TAVILY_EXTRACT, Duration.ofSeconds(10), captureImages);
					if (retry.results().size() == 1 && retry.failedResults().isEmpty() && same(url, retry.results().getFirst().requestedUrl())) {
						acquired.add(completeSuccess(target, source, retry.results().getFirst(), ExtractDepth.ADVANCED, attempts)); continue;
					}
					failure = retry.failedResults().size() == 1 ? retry.failedResults().getFirst() : new ProviderFailure(url, FailureKind.PROVIDER_ERROR, null);
					attempts.add(new Attempt(ExtractDepth.ADVANCED, AttemptOutcome.FAILURE, failure.kind(), delay));
				}
			}
			acquired.add(transportFailure(source, failure.kind(), "extract_failed", attempts));
			exhausted.add(failure);
		}
		recordExhaustedFailures(exhausted);
		if (images != null) for (Page page : captured) {
			if (acquired.stream().anyMatch(row -> row.outcome() == SourceAcquisitionOutcome.EXTRACT_USABLE
					&& same(row.source().document().url(), page.source()))) images.accept(page);
		}
		for (SourceAcquisition row : acquired) if (row.evidence() != null) this.access.source(
				modelDocument(target, row, row.source().document().providerOrder()),
				row.outcome() == SourceAcquisitionOutcome.EXTRACT_USABLE ? "TAVILY_EXTRACT" : "TAVILY_SEARCH");
		return new AcquisitionBatch(acquired, 1, advanced);
	}
	private BasicBatch extract(List<URI> urls, Map<String, Object> request, MapFirstCallObservation.Stage stage, Duration timeout) {
		return extract(urls, request, stage, timeout, null);
	}
	private BasicBatch extract(List<URI> urls, Map<String, Object> request, MapFirstCallObservation.Stage stage,
			Duration timeout, Consumer<Page> images) {
		if (images != null) { request = new LinkedHashMap<>(request); request.put("include_images", true); }
		try {
			return exchange(this.endpoint.extractUri(), request, stage, timeout, root -> {
			if (!root.path("results").isArray() || !root.path("failed_results").isArray()) throw invalid();
			List<ProviderResult> results = new ArrayList<>(); List<ProviderFailure> failures = new ArrayList<>();
			List<Page> captured = new ArrayList<>();
			for (JsonNode row : root.get("results")) {
				URI returned = requiredUrl(row);
				URI requested = urls.stream().filter(url -> same(url, returned)).findFirst().orElse(returned);
				// Validate the original bounded text before opt-in media stripping can make it smaller.
				ProviderResult original = new ProviderResult(requested, returned, uri(row, "final_url"), uri(row, "canonical_url"),
						Objects.toString(text(row, "title"), ""), text(row, "raw_content"), SourceCoverage.FULL);
				Page page = images == null ? null : imagePage(returned, Layer.EXTRACT, original.text(), row);
				results.add(page == null ? original : new ProviderResult(original.requestedUrl(), original.returnedUrl(),
						original.finalUrl(), original.declaredCanonicalUrl(), page.redactTitle(original.title()), page.text(), original.coverage()));
				if (page != null && urls.stream().anyMatch(url -> same(url, returned))) captured.add(page);
			}
			for (JsonNode row : root.get("failed_results")) failures.add(new ProviderFailure(requiredUrl(row), classify(text(row, "error")), null));
			if (results.size() + failures.size() > urls.size()) throw invalid();
			if (images != null) for (Page page : captured) {
				if (results.stream().filter(row -> same(row.requestedUrl(), page.source())).count() == 1
						&& failures.stream().noneMatch(row -> same(row.requestedUrl(), page.source()))) images.accept(page);
			}
			return new BasicBatch(results, failures);
			});
		}
		catch (MapFirstProviderFailure failure) {
			if (failure.hardStop()) throw failure;
			FailureKind kind = switch (failure.reason() ){ case TIMEOUT -> FailureKind.TIMEOUT; case RATE_LIMITED -> FailureKind.RATE_LIMIT;
				case TAVILY_SERVER_ERROR -> FailureKind.SERVER_ERROR; case RESPONSE_TOO_LARGE -> FailureKind.RESPONSE_TOO_LARGE; default -> FailureKind.PROVIDER_ERROR; };
			Duration retry = failure.retryAfterSeconds() == null ? null : Duration.ofSeconds(failure.retryAfterSeconds());
			return new BasicBatch(List.of(), urls.stream().map(url -> new ProviderFailure(url, kind, retry)).toList());
		}
		catch (IllegalArgumentException | tools.jackson.core.JacksonException malformed) { this.access.failure(invalid()); return new BasicBatch(List.of(), urls.stream().map(url -> new ProviderFailure(url, FailureKind.PROVIDER_ERROR, null)).toList()); }
	}
	private static Page imagePage(URI source, Layer layer, String body, JsonNode row) {
		List<ImageInput> images = new ArrayList<>();
		JsonNode values = row.get("images");
		if (values != null && values.isArray()) for (JsonNode item : values) {
			// Extract returns strings; Search returns source-bound objects. Top-level images are unused.
			if (layer == Layer.EXTRACT && item.isString()) images.add(new ImageInput(item.stringValue(), null));
			else if (layer == Layer.SEARCH && item.isObject()) images.add(new ImageInput(text(item, "url"), text(item, "description")));
		}
		return MapFirstImageCandidates.capture(source, layer, body, images);
	}
	private <T> T exchange(URI uri, Map<String, Object> body, MapFirstCallObservation.Stage stage, Duration maximum,
			java.util.function.Function<JsonNode, T> parse) {
		MapFirstDiagnosticEvent.Stage diagnosticStage = switch (stage ){
			case TAVILY_MAP -> MapFirstDiagnosticEvent.Stage.CAPTURE;
			case TAVILY_SEARCH -> MapFirstDiagnosticEvent.Stage.SEARCH;
			default -> MapFirstDiagnosticEvent.Stage.EXTRACTION;
		};
		this.access.check();
		byte[] encoded = JsonSupport.JSON.writeValueAsBytes(body);
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
				.header("Content-Type", "application/json").header("Accept", "application/json")
				.POST(HttpRequest.BodyPublishers.ofByteArray(encoded));
		if (this.endpoint.production()) builder.header("Authorization", "Bearer " + this.endpoint.credential());
		long start = System.nanoTime();
		try (MapFirstCallAccess.Call call = this.access.reserve(stage)) {
			try {
				this.access.check();
				TavilyBoundedResponse response = this.transport.send(builder.timeout(this.access.remaining(maximum)).build(), BODY_CAP);
				String observedOutcome = "invalid_response";
				try {
				MapFirstDiagnosticContext.report(diagnosticStage, MapFirstDiagnosticEvent.Branch.TAVILY_HTTP,
						response.statusCode() == 200 ? MapFirstDiagnosticEvent.Outcome.RETURNED : MapFirstDiagnosticEvent.Outcome.REJECTED,
						response.statusCode() == 200 ? MapFirstDiagnosticEvent.Reason.HTTP_SUCCEEDED
								: response.statusCode() == 429 ? MapFirstDiagnosticEvent.Reason.RATE_LIMITED
								: response.statusCode() >= 500 ? MapFirstDiagnosticEvent.Reason.TAVILY_SERVER_ERROR
								: MapFirstDiagnosticEvent.Reason.TAVILY_CLIENT_ERROR,
						MapFirstDiagnosticEvent.Field.NONE, diagnosticStage == MapFirstDiagnosticEvent.Stage.CAPTURE
								? MapFirstDiagnosticEvent.SourceKind.KAKAO_MAP : MapFirstDiagnosticEvent.SourceKind.GENERAL_WEB,
						MapFirstDiagnosticEvent.Block.NONE, MapFirstDiagnosticEvent.Coverage.NONE, -1, -1, 1, 1,
						response.body().length, response.body().length > 0);
				if (response.statusCode() != 200) {
					observedOutcome = "http_error";
					boolean retry = response.statusCode() == 429 || response.statusCode() >= 500;
					var retryAfter = TavilyPlaceResearchAdapter.retryAfter(response.headers());
					if (retry && retryAfter.outOfPolicy()) {
						call.complete(observation(stage, response.statusCode() == 429 ? "RATE_LIMITED" : "SERVER_ERROR", start, null));
						throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.RETRY_AFTER_OUT_OF_POLICY, false, false);
					}
					MapFirstProviderFailure fail = new MapFirstProviderFailure(response.statusCode() == 429 ? MapFirstProviderFailure.Reason.RATE_LIMITED
							: response.statusCode() >= 500 ? MapFirstProviderFailure.Reason.TAVILY_SERVER_ERROR : MapFirstProviderFailure.Reason.TAVILY_CLIENT_ERROR,
							retry, false, retry && !retryAfter.outOfPolicy() ? retryAfter.seconds() : null);
					call.complete(observation(stage, response.statusCode() == 429 ? "RATE_LIMITED" : retry ? "SERVER_ERROR" : "CLIENT_ERROR", start, null)); throw fail;
				}
				JsonNode root;
				try { root = JsonSupport.JSON.readTree(response.body()); }
				catch (tools.jackson.core.JacksonException malformed) {
					MapFirstDiagnosticContext.report(diagnosticStage, MapFirstDiagnosticEvent.Branch.TAVILY_BODY_PARSE,
							MapFirstDiagnosticEvent.Outcome.REJECTED, MapFirstDiagnosticEvent.Reason.CONTENT_INVALID);
					call.complete(observation(stage, "INVALID_OUTPUT", start, null)); throw invalid();
				}
				if (root == null || !root.isObject()) {
					MapFirstDiagnosticContext.report(diagnosticStage, MapFirstDiagnosticEvent.Branch.TAVILY_BODY_PARSE,
							MapFirstDiagnosticEvent.Outcome.REJECTED, MapFirstDiagnosticEvent.Reason.CONTENT_INVALID);
					call.complete(observation(stage, "INVALID_OUTPUT", start, null)); throw invalid();
				}
				BigDecimal credits = decimal(root.path("usage").get("credits"), BigDecimal.valueOf(100));
				if (credits == null) MapFirstDiagnosticContext.report(diagnosticStage, MapFirstDiagnosticEvent.Branch.TAVILY_USAGE,
						MapFirstDiagnosticEvent.Outcome.UNKNOWN, MapFirstDiagnosticEvent.Reason.NATIVE_USAGE_UNKNOWN);
				T result;
				try { result = parse.apply(root); }
				catch (MapFirstProviderFailure failure) {
					call.complete(observation(stage, failure.hardStop() ? "POLICY_REJECTED" : "INVALID_OUTPUT", start, credits));
					throw failure;
				}
				catch (IllegalArgumentException | tools.jackson.core.JacksonException malformed) {
					call.complete(observation(stage, "INVALID_OUTPUT", start, credits)); throw invalid();
				}
				observedOutcome = "success";
                call.complete(observation(stage, "SUCCEEDED", start, credits));
				this.access.check(); return result;
				} catch (MapFirstProviderFailure failed) {
                    if (!observedOutcome.equals("http_error")) observedOutcome = switch (failed.reason()) {
                        case CALLER_CANCELLED, CANCELLED -> "cancelled";
                        case DEADLINE, TIMEOUT -> "timeout";
                        default -> "invalid_response";
                    };
                    throw failed;
                } finally { response.complete(observedOutcome); }
			}
			catch (HttpTimeoutException timeout) { call.complete(observation(stage, "TIMED_OUT", start, null)); throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.TIMEOUT, true, false); }
			catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); call.complete(unknown(stage, start)); throw cancelled(); }
			catch (TavilyResponseTooLargeException tooLarge) { call.complete(observation(stage, "RESPONSE_TOO_LARGE", start, null)); throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.RESPONSE_TOO_LARGE, false, false); }
			catch (IOException | TavilyTransportProtocolException transportFailure) { call.complete(unknown(stage, start)); throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.TRANSPORT_FAILED, true, false); }
		}
		catch (MapFirstProviderFailure failure) {
			MapFirstDiagnosticContext.report(diagnosticStage, MapFirstDiagnosticEvent.Branch.TAVILY_HTTP,
					MapFirstDiagnosticEvent.Outcome.THROWN, MapFirstDiagnosticContext.providerReason(failure.reason().name()));
			this.access.failure(failure); throw failure;
		}
	}
	private void recordExhaustedFailures(List<ProviderFailure> failures) {
		if (failures.isEmpty()) { return; }
		ProviderFailure failure = failures.stream().filter(diagnosticInput -> diagnosticInput.retryEligible()).findFirst().orElse(failures.getFirst());
		MapFirstProviderFailure.Reason reason = switch (failure.kind() ){
			case TIMEOUT -> MapFirstProviderFailure.Reason.TIMEOUT;
			case RATE_LIMIT -> MapFirstProviderFailure.Reason.RATE_LIMITED;
			case SERVER_ERROR -> MapFirstProviderFailure.Reason.TAVILY_SERVER_ERROR;
			case RESPONSE_TOO_LARGE -> MapFirstProviderFailure.Reason.RESPONSE_TOO_LARGE;
			case LOGIN_REQUIRED, PRIVATE_CONTENT, POLICY_BLOCKED, CHALLENGE_REQUIRED -> MapFirstProviderFailure.Reason.ACCESS_BLOCKED;
			default -> MapFirstProviderFailure.Reason.INVALID_OUTPUT;
		};
		Integer retry = failure.retryAfter() == null ? null : (int) failure.retryAfter().toSeconds();
		if (retry != null && (retry < 1 || retry > 900)) {
			this.access.failure(new MapFirstProviderFailure(MapFirstProviderFailure.Reason.RETRY_AFTER_OUT_OF_POLICY, false, false));
			{ return; }
		}
		this.access.failure(new MapFirstProviderFailure(reason, failure.retryEligible(), false, retry));
	}
	private static MapFirstCallObservation unknown(MapFirstCallObservation.Stage stage, long start) {
		return new MapFirstCallObservation(stage, MapFirstCallObservation.Outcome.UNKNOWN,
				Math.min(240000, Duration.ofNanos(System.nanoTime() - start).toMillis()), null, null, null, null, null, null);
	}
	private static MapFirstCallObservation observation(MapFirstCallObservation.Stage stage, String outcome, long start, BigDecimal credits) {
		return new MapFirstCallObservation(stage, MapFirstCallObservation.Outcome.valueOf(outcome), Math.min(240000, Duration.ofNanos(System.nanoTime() - start).toMillis()), 1, credits, null, null, null, null);
	}
	public static Map<String, Object> searchRequest(TargetProfile target, Set<Field> missing) {
		List<String> terms = missing.stream().sorted().map(field -> switch (field) { case MENU -> "메뉴"; case PRICE -> "가격"; case PARKING -> "주차"; case BUSINESS_HOURS -> "영업시간"; default -> { throw new IllegalArgumentException("invalid field"); } }).toList();
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("query", (target.target().name() + " " + Objects.toString(target.target().roadAddress(), target.target().lotAddress()) + " " + String.join(" ", terms) + " 분위기 맛 특징 방문 후기").strip());
		body.put("search_depth", "basic"); body.put("topic", "general"); body.put("max_results", 10);
		body.put("include_answer", false); body.put("include_raw_content", missing.isEmpty() ? false : "markdown");
		body.put("include_images", false); body.put("include_favicon", false); body.put("include_usage", true);
		body.put("include_published_date", true); body.put("auto_parameters", false); return body;
	}
	private static SourceTier tier(URI uri) { String host = uri.getHost(); return host != null && (host.equals("blog.naver.com") || host.endsWith(".tistory.com")) ? SourceTier.EDITORIAL : SourceTier.OTHER; }
	private static boolean same(URI a, URI b) { return canonicalUrl(a).equals(canonicalUrl(b)); }
	private static String text(JsonNode root, String key) { JsonNode v = root == null ? null : root.get(key); return v != null && v.isString() ? v.stringValue() : null; }
	private static URI requiredUrl(JsonNode row) { String value = text(row, "url"); if (value == null) throw new IllegalArgumentException("missing source URL"); return URI.create(value); }
	private static URI uri(JsonNode root, String key) { String value = text(root, key); return value == null ? null : URI.create(value); }
	private static BigDecimal decimal(JsonNode value, BigDecimal max) { if (value == null || !value.isNumber()) return null; BigDecimal n = value.decimalValue(); return n.signum() >= 0 && n.compareTo(max) <= 0 ? n : null; }
	private static FailureKind classify(String error) { String value = Objects.toString(error, "").toLowerCase(Locale.ROOT); return value.contains("timeout") ? FailureKind.TIMEOUT : value.contains("rate") ? FailureKind.RATE_LIMIT : value.contains("server") ? FailureKind.SERVER_ERROR : value.contains("login") ? FailureKind.LOGIN_REQUIRED : value.contains("private") ? FailureKind.PRIVATE_CONTENT : value.contains("captcha") || value.contains("challenge") ? FailureKind.CHALLENGE_REQUIRED : value.contains("policy") || value.contains("forbidden") ? FailureKind.POLICY_BLOCKED : FailureKind.PROVIDER_ERROR; }
	private static MapFirstProviderFailure invalid() { return new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT, false, false); }
	private static MapFirstProviderFailure cancelled() { return new MapFirstProviderFailure(MapFirstProviderFailure.Reason.CALLER_CANCELLED, false, true); }
}
