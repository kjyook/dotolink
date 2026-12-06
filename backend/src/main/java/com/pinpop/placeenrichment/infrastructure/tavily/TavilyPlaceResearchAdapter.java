package com.pinpop.placeenrichment.infrastructure.tavily;

import java.io.IOException;
import java.math.BigInteger;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import javax.net.ssl.SSLException;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Failure;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.FailureReason;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Request;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus;
import com.pinpop.placeenrichment.domain.research.BusinessHoursParser;
import com.pinpop.placeenrichment.domain.research.KakaoPlacePageText;
import com.pinpop.placeenrichment.domain.research.CitationUrlCanonicalizer;
import com.pinpop.placeenrichment.domain.research.CitationUrlCanonicalizer.CanonicalUrl;
import com.pinpop.placeenrichment.domain.research.GeneralResearchParser;
import com.pinpop.placeenrichment.domain.research.KakaoPlaceUrlCanonicalizer;
import com.pinpop.placeenrichment.domain.research.PlaceIdentityMatcher;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Citation;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RetrievalMethod;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SourceKind;
import com.pinpop.placeenrichment.domain.research.ResearchText;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Event;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Diagnostic;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Operation;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Outcome;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Provider;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Reason;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.Stage;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Plain, non-registering Tavily Search/Extract adapter for one PP-181 attempt. */
public final class TavilyPlaceResearchAdapter implements PlaceResearchPort {

	private static final int CALL_BODY_CAP_BYTES = 262_144;

	private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(8);

	private static final Duration EXTRACT_TIMEOUT = Duration.ofSeconds(10);

	private static final Duration TOTAL_BUDGET = Duration.ofSeconds(12);

	private static final java.util.concurrent.ThreadFactory CALL_THREAD_FACTORY =
			Thread.ofVirtual().name("pinpop-tavily-call-", 0).factory();

	private static final DateTimeFormatter IMF_FIXDATE = new DateTimeFormatterBuilder()
			.parseCaseSensitive()
			.appendPattern("EEE, dd MMM uuuu HH:mm:ss 'GMT'")
			.toFormatter(Locale.US)
			.withResolverStyle(java.time.format.ResolverStyle.STRICT)
			.withZone(ZoneOffset.UTC);

	private static final ObjectMapper JSON = JsonMapper.builder(
			JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
		.build();

	private final TavilyEndpoint endpoint;
	private final TavilyHttpTransport transport;
	private final TavilyTelemetry telemetry;
	private final Duration totalBudget;

	public TavilyPlaceResearchAdapter(
			TavilyEndpoint endpoint,
			TavilyHttpTransport transport,
			TavilyTelemetry telemetry) {
		this(endpoint, transport, telemetry, TOTAL_BUDGET);
	}

	TavilyPlaceResearchAdapter(
			TavilyEndpoint endpoint,
			TavilyHttpTransport transport,
			TavilyTelemetry telemetry,
			Duration totalBudget) {
		this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
		this.transport = Objects.requireNonNull(transport, "transport");
		this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
		this.totalBudget = Objects.requireNonNull(totalBudget, "totalBudget");
		if (totalBudget.isZero() || totalBudget.isNegative()
				|| totalBudget.compareTo(TOTAL_BUDGET) > 0) {
			throw new IllegalArgumentException("invalid Tavily total budget");
		}
	}

	@Override
	public PlaceResearchTypes.Result research(Request request) {
		Objects.requireNonNull(request, "request");
		CallState searchCall = new CallState();
		CallState extractCall = new CallState();
		CompletableFuture<StageExecution> search = new CompletableFuture<>();
		CompletableFuture<StageExecution> extract = new CompletableFuture<>();
		long dispatchStartedNanos = System.nanoTime();
		long deadlineNanos = dispatchStartedNanos + this.totalBudget.toNanos();
		Thread searchThread = CALL_THREAD_FACTORY.newThread(
				() -> complete(search, searchCall, () -> search(request, searchCall, deadlineNanos)));
		Thread extractThread = CALL_THREAD_FACTORY.newThread(
				() -> complete(extract, extractCall, () -> extract(request, extractCall, deadlineNanos)));
		searchThread.start();
		extractThread.start();
		boolean restoreInterrupt = false;
		try {
			long remainingNanos = deadlineNanos - System.nanoTime();
			if (remainingNanos <= 0) {
				throw new TimeoutException("Tavily total budget elapsed during dispatch");
			}
			CompletableFuture.allOf(search, extract).get(remainingNanos, TimeUnit.NANOSECONDS);
		}
		catch (TimeoutException exception) {
			boolean stopSearch = forceTimeout(
					search, searchCall, dispatchStartedNanos, Diagnostic.ATTEMPT_DEADLINE);
			boolean stopExtract = forceTimeout(
					extract, extractCall, dispatchStartedNanos, Diagnostic.ATTEMPT_DEADLINE);
			interrupt(stopSearch, searchThread);
			interrupt(stopExtract, extractThread);
			restoreInterrupt = join(searchThread, extractThread);
		}
		catch (InterruptedException exception) {
			boolean stopSearch = forceTimeout(
					search, searchCall, dispatchStartedNanos, Diagnostic.TRANSPORT_INTERRUPTED);
			boolean stopExtract = forceTimeout(
					extract, extractCall, dispatchStartedNanos, Diagnostic.TRANSPORT_INTERRUPTED);
			interrupt(stopSearch, searchThread);
			interrupt(stopExtract, extractThread);
			restoreInterrupt = true;
			restoreInterrupt |= join(searchThread, extractThread);
		}
		catch (ExecutionException exception) {
			// allOf waits for both stages; drain before propagating a fatal task failure.
			restoreInterrupt |= join(searchThread, extractThread);
		}
		if (restoreInterrupt) {
			Thread.currentThread().interrupt();
		}
		StageExecution searchExecution = completedOrTimeout(
				search, searchCall.called(), dispatchStartedNanos);
		StageExecution extractExecution = completedOrTimeout(
				extract, extractCall.called(), dispatchStartedNanos);
		record(Operation.SEARCH_BASIC, searchExecution.observed(),
				searchExecution.called(), searchExecution.durationMillis());
		record(Operation.EXTRACT_ADVANCED, extractExecution.observed(),
				extractExecution.called(), extractExecution.durationMillis());
		return new PlaceResearchTypes.Result(searchExecution.observed().result(),
				extractExecution.observed().result());
	}

	/** Research production composition reuses only the exact-Kakao extraction stage. */
	public StageResult researchBusinessHours(Request request) {
		return researchBusinessHours(request, 30_000);
	}

	public StageResult researchBusinessHours(Request request, long budgetMillis) {
		long started = System.nanoTime();
		if (budgetMillis < 1) return failed(FailureReason.PROVIDER_TIMEOUT, true, 60);
		ObservedStage stage;
		try {
			stage = callExtract(request, Duration.ofMillis(Math.min(30_000,
					budgetMillis)));
		}
		catch (ExceptionInInitializerError invalid) {
			stage = ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		catch (Error fatal) {
			throw fatal;
		}
		catch (RuntimeException invalid) {
			stage = ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		record(Operation.EXTRACT_ADVANCED, stage, true,
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
		return stage.result();
	}

	private StageExecution search(
			Request request, CallState callState, long deadlineNanos) {
		long started = System.nanoTime();
		ObservedStage observed;
		boolean called = true;
		String query = query(request);
		if (query.getBytes(StandardCharsets.UTF_8).length > 512) {
			observed = ObservedStage.of(
					failed(FailureReason.PROVIDER_POLICY_REJECTED, false, 0));
			called = false;
		}
		else if (callState.begin(deadlineNanos)) {
			observed = callSearch(request, query);
		}
		else {
			return timeoutExecution(false, started);
		}
		return new StageExecution(observed, called, started);
	}

	private StageExecution extract(
			Request request, CallState callState, long deadlineNanos) {
		long started = System.nanoTime();
		if (!callState.begin(deadlineNanos)) {
			return timeoutExecution(false, started);
		}
		ObservedStage observed = callExtract(request);
		return new StageExecution(observed, true, started);
	}

	private ObservedStage callSearch(Request request, String query) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("query", query);
		body.put("topic", "general");
		body.put("search_depth", "basic");
		body.put("auto_parameters", false);
		body.put("max_results", 5);
		body.put("include_answer", false);
		body.put("include_raw_content", "markdown");
		body.put("include_images", false);
		body.put("include_image_descriptions", false);
		body.put("include_favicon", false);
		body.put("include_usage", false);
		body.put("safe_search", false);
		body.put("exact_match", false);
		body.put("language", "ko");
		body.put("filter_by_language", false);
		body.put("country", "south korea");
		TavilyBoundedResponse response;
		try {
			response = this.transport.send(httpRequest(
					this.endpoint.searchUri(), SEARCH_TIMEOUT, JSON.writeValueAsBytes(body)),
					CALL_BODY_CAP_BYTES);
		}
		catch (Exception exception) {
			if (exception instanceof RuntimeException unexpected) {
				throw unexpected;
			}
			return ObservedStage.failure(transportFailure(exception), transportDiagnostic(exception));
		}
		StageResult status = status(response);
		if (status != null) {
			return ObservedStage.of(status);
		}
		if (!jsonMediaType(response.headers())) {
			return ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		JsonNode root = parse(response.body());
		if (root == null || !root.isObject()) {
			return ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		JsonNode results = root.get("results");
		if (results == null || !results.isArray() || results.size() > 5) {
			return ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		List<GeneralResearchParser.SearchSource> sources = new ArrayList<>();
		int rejected = 0;
		int validChannels = 0;
		for (int index = 0; index < results.size(); index++) {
			JsonNode result = results.get(index);
			SearchMember member = searchMember(result, request.observedAt());
			rejected += member.rejectedChannelCount();
			validChannels += member.sources().size();
			for (SearchSource source : member.sources()) {
				sources.add(new GeneralResearchParser.SearchSource(
						source.citation(), source.rawMarkdown(), index));
			}
		}
		GeneralResearchParser.ParseResult parsed = GeneralResearchParser.parse(
				sources, request.name(), request.roadAddress(), request.lotAddress());
		StageStatus stageStatus = switch (parsed.status()) {
			case AVAILABLE -> StageStatus.AVAILABLE;
			case NOT_FOUND -> StageStatus.NOT_FOUND;
			case CONFLICTED -> StageStatus.CONFLICTED;
		};
		StageResult result = new StageResult(stageStatus, parsed.facts(), null,
				parsed.validSubsetOnly() || rejected > 0 && !parsed.facts().isEmpty(),
				parsed.capDropped());
		Diagnostic diagnostic = results.isEmpty() ? Diagnostic.EMPTY_RESULTS
				: parsed.boundedInputTruncated() ? Diagnostic.INPUT_TRUNCATED
				: parsed.identityInsufficient() && parsed.facts().isEmpty()
						? Diagnostic.IDENTITY_INSUFFICIENT
				: validChannels == 0 && rejected > 0 ? Diagnostic.RESULT_MEMBER_INVALID
				: validChannels == 0 && !results.isEmpty() ? Diagnostic.CONTENT_MISSING
				: rejected > 0 || parsed.localRejection() ? Diagnostic.CANDIDATE_REJECTED
				: parsed.facts().isEmpty() ? Diagnostic.NO_SUPPORTED_FACT : Diagnostic.NONE;
		return new ObservedStage(result, diagnostic,
				rejected + parsed.rejectedSourceCount(),
				parsed.boundedInputTruncated() ? 1 : 0,
				results.size(), 0, 0, validChannels,
				parsed.candidateCount(), parsed.acceptedCandidateCount(),
				parsed.rejectedCandidateCount(), parsed.deduplicatedCandidateCount(),
				parsed.conflictRemovedCandidateCount(), parsed.capDroppedCandidateCount());
	}

	private ObservedStage callExtract(Request request) {
		return callExtract(request, EXTRACT_TIMEOUT);
	}

	private ObservedStage callExtract(Request request, Duration timeout) {
		String placeUrl = "https://place.map.kakao.com/" + request.providerPlaceId();
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("urls", List.of(placeUrl));
		body.put("extract_depth", "advanced");
		body.put("format", "markdown");
		body.put("include_images", false);
		body.put("include_favicon", false);
		body.put("include_usage", true);
		body.put("timeout", Math.max(1, timeout.toSeconds()));
		TavilyBoundedResponse response;
		try {
			response = this.transport.send(httpRequest(
					this.endpoint.extractUri(), timeout, JSON.writeValueAsBytes(body)),
					CALL_BODY_CAP_BYTES);
		}
		catch (Exception exception) {
			if (exception instanceof RuntimeException unexpected) {
				throw unexpected;
			}
			return ObservedStage.failure(transportFailure(exception), transportDiagnostic(exception));
		}
		String observedOutcome = "invalid_response";
		try {
			ObservedStage result = parseExtract(request,response);
			observedOutcome = response.statusCode()!=200 ? "http_error"
					: result.result().failure()==null ? "success" : "invalid_response";
			return result;
		} finally { response.complete(observedOutcome); }
	}

	private ObservedStage parseExtract(Request request,TavilyBoundedResponse response) {
		String placeUrl = "https://place.map.kakao.com/" + request.providerPlaceId();
		StageResult status = status(response);
		if (status != null) {
			return ObservedStage.of(status);
		}
		if (!jsonMediaType(response.headers())) {
			return ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		JsonNode root = parse(response.body());
		if (root == null || !root.isObject()) {
			return ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		JsonNode results = root.get("results");
		JsonNode failedResults = root.get("failed_results");
		if (results == null || !results.isArray()
				|| failedResults != null && !failedResults.isArray()) {
			return ObservedStage.failure(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.NORMALIZATION_FAILURE);
		}
		int resultCount = results.size();
		int failedResultCount = failedResults == null ? 0 : failedResults.size();
		int rejected = 0;
		int wrongSource = 0;
		int matchingSourceCount = 0;
		int validTextChannelCount = 0;
		boolean matchingContentMissing = false;
		Map<String, String> bodies = new LinkedHashMap<>();
		for (JsonNode result : results) {
			if (result == null || !result.isObject() || !text(result.get("url"))) {
				rejected++;
				continue;
			}
			String canonical;
			try {
				canonical = KakaoPlaceUrlCanonicalizer.canonicalize(
						result.get("url").stringValue(), request.providerPlaceId());
			}
			catch (IllegalArgumentException exception) {
				wrongSource++;
				continue;
			}
			matchingSourceCount++;
			JsonNode raw = result.get("raw_content");
			if (raw == null || raw.isNull()) {
				matchingContentMissing = true;
				continue;
			}
			if (!raw.isString()) {
				rejected++;
				continue;
			}
			if (raw.stringValue().getBytes(StandardCharsets.UTF_8).length > 131_072) {
				return ObservedStage.extract(
						failed(FailureReason.PROVIDER_RESPONSE_TOO_LARGE, false, 0),
						Diagnostic.NORMALIZATION_FAILURE, rejected + 1,
						resultCount, failedResultCount, matchingSourceCount,
						validTextChannelCount, 0, 0, 0);
			}
			String normalized;
			try {
				normalized = TavilyExtractBodyNormalizer.normalize(
						raw.stringValue(), 131_072);
			}
			catch (IllegalArgumentException exception) {
				return ObservedStage.extract(
						failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
						Diagnostic.NORMALIZATION_FAILURE, rejected + 1,
						resultCount, failedResultCount, matchingSourceCount,
						validTextChannelCount, 0, 0, 0);
			}
			validTextChannelCount++;
			bodies.putIfAbsent(normalized, canonical);
		}
		rejected += wrongSource;
		boolean matchingFailure = false;
		Diagnostic sourceFailure = null;
		if (failedResults != null) {
			for (JsonNode failure : failedResults) {
				if (failure == null || !failure.isObject() || !text(failure.get("url"))) {
					rejected++;
					continue;
				}
				try {
					KakaoPlaceUrlCanonicalizer.canonicalize(
							failure.get("url").stringValue(), request.providerPlaceId());
					matchingFailure = true;
					sourceFailure = TavilySourceFailure.combine(sourceFailure,
							TavilySourceFailure.classify(failure.get("error")));
				}
				catch (IllegalArgumentException exception) {
					// A failed member for another source is not evidence about this request.
				}
			}
		}
		if (bodies.size() > 1) {
			return ObservedStage.extract(
					failed(FailureReason.SOURCE_IDENTITY_UNVERIFIED, false, 0),
					Diagnostic.BODY_IDENTITY_CONFLICT, rejected,
					resultCount, failedResultCount, matchingSourceCount,
					validTextChannelCount, validTextChannelCount, 0,
					validTextChannelCount);
		}
		if (bodies.isEmpty()) {
			if (matchingContentMissing) {
				return ObservedStage.extract(notFound(), Diagnostic.CONTENT_MISSING, rejected,
						resultCount, failedResultCount, matchingSourceCount,
						validTextChannelCount, 0, 0, 0);
			}
			if (resultCount == 0 && failedResultCount == 0) {
				return ObservedStage.extract(notFound(), Diagnostic.EMPTY_RESULTS, rejected,
						resultCount, failedResultCount, matchingSourceCount,
						validTextChannelCount, 0, 0, 0);
			}
			if (matchingFailure) {
				return ObservedStage.extract(notFound(), sourceFailure, rejected,
						resultCount, failedResultCount, matchingSourceCount,
						validTextChannelCount, 0, 0, 0);
			}
			if (wrongSource > 0) {
				return ObservedStage.extract(
						failed(FailureReason.SOURCE_IDENTITY_UNVERIFIED, false, 0),
						Diagnostic.CANONICAL_URL_MISMATCH, rejected,
						resultCount, failedResultCount, matchingSourceCount,
						validTextChannelCount, 0, 0, 0);
			}
			return ObservedStage.extract(
					failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.RESULT_MEMBER_INVALID, rejected,
					resultCount, failedResultCount, matchingSourceCount,
					validTextChannelCount, 0, 0, 0);
		}
		String markdown = bodies.keySet().iterator().next();
		if (markdown.isEmpty()) {
			return ObservedStage.extract(notFound(), Diagnostic.CONTENT_MISSING, rejected,
					resultCount, failedResultCount, matchingSourceCount,
					validTextChannelCount, 0, 0, 0);
		}
		KakaoPlacePageText.Selection page = KakaoPlacePageText.select(markdown);
		PlaceIdentityMatcher.Assessment identity = PlaceIdentityMatcher.assess(
				ResearchText.document(page.identityText()), request.name(),
				request.roadAddress(), request.lotAddress());
		if (identity.explicitConflict()) {
			return ObservedStage.extract(
					failed(FailureReason.SOURCE_IDENTITY_UNVERIFIED, false, 0),
					Diagnostic.IDENTITY_INSUFFICIENT, rejected + 1,
					resultCount, failedResultCount, matchingSourceCount,
					validTextChannelCount, 1, 0, 1);
		}
		Citation citation = new Citation(SourceKind.KAKAO_MAP_PLACE_PAGE,
				RetrievalMethod.TAVILY_EXTRACT, placeUrl,
				null, null, request.observedAt());
		BusinessHoursParser.ParseResult parsed = BusinessHoursParser.parse(markdown, citation);
		if (parsed.status() == BusinessHoursParser.Status.FAILED) {
			return ObservedStage.extract(
					failed(parsed.failure() == BusinessHoursParser.Failure.UNSUPPORTED_HOURS_SHAPE
							? FailureReason.UNSUPPORTED_HOURS_SHAPE
							: FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
					Diagnostic.CANDIDATE_REJECTED, rejected + 1,
					resultCount, failedResultCount, matchingSourceCount,
					validTextChannelCount, 1, 0, 1);
		}
		StageStatus stageStatus = switch (parsed.status()) {
			case AVAILABLE -> StageStatus.AVAILABLE;
			case NOT_FOUND -> StageStatus.NOT_FOUND;
			case CONFLICTED -> StageStatus.CONFLICTED;
			case FAILED -> throw new IllegalStateException("handled above");
		};
		StageResult result = new StageResult(stageStatus,
				parsed.fact() == null ? List.of() : List.of(parsed.fact()), null,
				parsed.validSubsetOnly() || rejected > 0 && parsed.fact() != null, false);
		Diagnostic diagnostic = parsed.validSubsetOnly() || rejected > 0
				? Diagnostic.CANDIDATE_REJECTED
				: parsed.fact() != null ? Diagnostic.NONE
				: page.sourceIncomplete() ? Diagnostic.SOURCE_BODY_INCOMPLETE
				: !page.hoursSectionFound() ? Diagnostic.HOURS_SECTION_MISSING
				: Diagnostic.NO_SUPPORTED_FACT;
		int accepted = parsed.fact() == null ? 0 : 1;
		int rejectedCandidates = parsed.validSubsetOnly() ? 1 : 0;
		return ObservedStage.extract(result, diagnostic, rejected,
				resultCount, failedResultCount, matchingSourceCount, validTextChannelCount,
				accepted + rejectedCandidates, accepted, rejectedCandidates);
	}

	private HttpRequest httpRequest(java.net.URI uri, Duration timeout, byte[] body) {
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
				.timeout(timeout)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("Accept-Encoding", "identity");
		if (this.endpoint.production()) {
			builder.header("Authorization", "Bearer " + this.endpoint.credential());
		}
		return builder.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
	}

	private static SearchMember searchMember(JsonNode result, Instant observedAt) {
		if (result == null || !result.isObject() || !text(result.get("url"))) {
			return SearchMember.invalid();
		}
		String sourceUrl = result.get("url").stringValue();
		if (sourceUrl.getBytes(StandardCharsets.UTF_8).length > 2_048) {
			return SearchMember.invalid();
		}
		CanonicalUrl url;
		try {
			url = CitationUrlCanonicalizer.canonicalize(sourceUrl);
		}
		catch (IllegalArgumentException exception) {
			return SearchMember.invalid();
		}
		JsonNode titleNode = result.get("title");
		boolean invalidTitle = titleNode != null && !titleNode.isNull()
				&& (!titleNode.isString()
						|| titleNode.stringValue().getBytes(StandardCharsets.UTF_8).length > 256);
		String title = !invalidTitle && titleNode != null && titleNode.isString()
				? ResearchText.sourceTitle(titleNode.stringValue()) : null;
		invalidTitle |= titleNode != null && titleNode.isString() && title == null;
		Citation citation = new Citation(SourceKind.GENERAL_WEB_PAGE,
				RetrievalMethod.TAVILY_SEARCH, url.value(), title, null, observedAt);
		List<SearchSource> sources = new ArrayList<>(2);
		int rejected = invalidTitle ? 1 : 0;
		TextChannel content = textChannel(result.get("content"));
		TextChannel raw = textChannel(result.get("raw_content"));
		if (content.value() != null) {
			sources.add(new SearchSource(citation, content.value()));
		}
		if (raw.value() != null) {
			sources.add(new SearchSource(citation, raw.value()));
		}
		rejected += content.rejected() ? 1 : 0;
		rejected += raw.rejected() ? 1 : 0;
		return new SearchMember(List.copyOf(sources), rejected);
	}

	private static TextChannel textChannel(JsonNode node) {
		if (node == null || node.isNull()) {
			return new TextChannel(null, false);
		}
		if (!node.isString()) {
			return new TextChannel(null, true);
		}
		String value = node.stringValue();
		if (value.isEmpty()) {
			return new TextChannel(null, false);
		}
		if (value.getBytes(StandardCharsets.UTF_8).length > 65_536) {
			return new TextChannel(null, true);
		}
		return new TextChannel(value, false);
	}

	static StageResult status(TavilyBoundedResponse response) {
		int status = response.statusCode();
		if (status == 200) {
			return null;
		}
		if (status == 429 || status >= 500 && status <= 599) {
			RetryAfter retry = retryAfter(response.headers());
			if (retry.outOfPolicy()) {
				return failed(FailureReason.RETRY_AFTER_OUT_OF_POLICY, false, 0);
			}
			return failed(status == 429 ? FailureReason.PROVIDER_RATE_LIMITED
					: FailureReason.PROVIDER_SERVER_ERROR, true, retry.seconds());
		}
		if (status >= 300 && status <= 399) {
			return failed(FailureReason.PROVIDER_POLICY_REJECTED, false, 0);
		}
		if (status >= 400 && status <= 499) {
			return failed(FailureReason.PROVIDER_CLIENT_ERROR, false, 0);
		}
		return failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0);
	}

	static RetryAfter retryAfter(HttpHeaders headers) {
		List<String> values = headers.allValues("Retry-After");
		if (values.size() != 1) {
			return new RetryAfter(60, false);
		}
		String value = values.get(0).trim();
		Long seconds = null;
		if (value.matches("[0-9]+")) {
			BigInteger parsed = new BigInteger(value);
			if (parsed.compareTo(BigInteger.valueOf(900)) > 0) {
				return new RetryAfter(0, true);
			}
			seconds = parsed.longValue();
		}
		else {
			List<String> dates = headers.allValues("Date");
			if (dates.size() == 1) {
				try {
					Instant responseDate = imfFixdate(dates.get(0));
					Instant retryDate = imfFixdate(value);
					seconds = Duration.between(responseDate, retryDate).getSeconds();
				}
				catch (DateTimeParseException exception) {
					return new RetryAfter(60, false);
				}
			}
		}
		if (seconds == null || seconds <= 0) {
			return new RetryAfter(60, false);
		}
		return seconds > 900 ? new RetryAfter(0, true)
				: new RetryAfter(seconds.intValue(), false);
	}

	private static Instant imfFixdate(String value) {
		if (!value.matches("[A-Z][a-z]{2}, [0-9]{2} [A-Z][a-z]{2} [0-9]{4} "
				+ "[0-9]{2}:[0-9]{2}:[0-9]{2} GMT")) {
			throw new DateTimeParseException("not IMF-fixdate", value, 0);
		}
		return Instant.from(IMF_FIXDATE.parse(value));
	}

	static Diagnostic transportDiagnostic(Throwable exception) {
		if (exception instanceof TavilyResponseTooLargeException
				|| exception instanceof TavilyTransportProtocolException) {
			return Diagnostic.NONE; // The existing closed failure reason describes these protocol failures.
		}
		Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		boolean ioFailure = false;
		Throwable current = exception;
		for (int depth = 0; depth < 8 && current != null && visited.add(current); depth++) {
			if (current instanceof HttpConnectTimeoutException) {
				return Diagnostic.CONNECT_TIMEOUT;
			}
			if (current instanceof HttpTimeoutException) {
				return Diagnostic.REQUEST_TIMEOUT;
			}
			if (current instanceof UnknownHostException || current instanceof UnresolvedAddressException) {
				return Diagnostic.DNS_FAILURE;
			}
			if (current instanceof SSLException) {
				return Diagnostic.TLS_FAILURE;
			}
			if (current instanceof ConnectException) {
				return Diagnostic.CONNECTION_FAILURE;
			}
			if (current instanceof InterruptedException) {
				return Diagnostic.TRANSPORT_INTERRUPTED;
			}
			ioFailure |= current instanceof IOException;
			current = current.getCause();
		}
		return ioFailure ? Diagnostic.TRANSPORT_IO_FAILURE : Diagnostic.TRANSPORT_UNCLASSIFIED;
	}

	private static StageResult transportFailure(Exception exception) {
		if (exception instanceof HttpTimeoutException) {
			return failed(FailureReason.PROVIDER_TIMEOUT, true, 60);
		}
		if (exception instanceof TavilyResponseTooLargeException) {
			return failed(FailureReason.PROVIDER_RESPONSE_TOO_LARGE, false, 0);
		}
		if (exception instanceof TavilyTransportProtocolException) {
			return failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0);
		}
		if (exception instanceof InterruptedException) {
			Thread.currentThread().interrupt();
			return failed(FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE, true, 60);
		}
		if (exception instanceof IOException) {
			return failed(FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE, true, 60);
		}
		return failed(FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE, true, 60);
	}

	private static boolean jsonMediaType(HttpHeaders headers) {
		List<String> encodings = headers.allValues("Content-Encoding");
		if (encodings.size() > 1 || encodings.size() == 1
				&& !"identity".equalsIgnoreCase(encodings.get(0).trim())) {
			return false;
		}
		List<String> values = headers.allValues("Content-Type");
		if (values.size() != 1) {
			return false;
		}
		List<String> parts = mediaTypeParts(values.get(0));
		if (parts == null || !"application/json".equalsIgnoreCase(parts.get(0).trim())) {
			return false;
		}
		java.util.Set<String> names = new java.util.HashSet<>();
		for (int index = 1; index < parts.size(); index++) {
			String parameter = parts.get(index).trim();
			int equals = parameterEquals(parameter);
			if (equals <= 0 || equals == parameter.length() - 1) {
				return false;
			}
			String name = parameter.substring(0, equals).trim();
			String value = parameterValue(parameter.substring(equals + 1).trim());
			if (!name.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]+")
					|| !names.add(name.toLowerCase(java.util.Locale.ROOT))
					|| value == null || "charset".equalsIgnoreCase(name)
							&& !"utf-8".equalsIgnoreCase(value)) {
				return false;
			}
		}
		return true;
	}

	private static int parameterEquals(String parameter) {
		boolean quoted = false;
		boolean escaped = false;
		int result = -1;
		for (int index = 0; index < parameter.length(); index++) {
			char character = parameter.charAt(index);
			if (escaped) {
				escaped = false;
				continue;
			}
			if (quoted && character == '\\') {
				escaped = true;
			}
			else if (character == '"') {
				quoted = !quoted;
			}
			else if (!quoted && character == '=') {
				if (result >= 0) {
					return -1;
				}
				result = index;
			}
		}
		return quoted || escaped ? -1 : result;
	}

	private static List<String> mediaTypeParts(String value) {
		List<String> parts = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		boolean quoted = false;
		boolean escaped = false;
		for (int index = 0; index < value.length(); index++) {
			char character = value.charAt(index);
			if (escaped) {
				current.append(character);
				escaped = false;
				continue;
			}
			if (quoted && character == '\\') {
				current.append(character);
				escaped = true;
				continue;
			}
			if (character == '"') {
				quoted = !quoted;
				current.append(character);
				continue;
			}
			if (!quoted && character == ';') {
				parts.add(current.toString());
				current.setLength(0);
			}
			else {
				current.append(character);
			}
		}
		if (quoted || escaped) {
			return null;
		}
		parts.add(current.toString());
		return List.copyOf(parts);
	}

	private static String parameterValue(String value) {
		if (value.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]+")) {
			return value;
		}
		if (value.length() < 2 || value.charAt(0) != '"'
				|| value.charAt(value.length() - 1) != '"') {
			return null;
		}
		StringBuilder decoded = new StringBuilder();
		for (int index = 1; index < value.length() - 1; index++) {
			char character = value.charAt(index);
			if (character == '\\') {
				if (++index >= value.length() - 1) {
					return null;
				}
				character = value.charAt(index);
				if (!(character == '\t' || character >= 0x20 && character != 0x7f)) {
					return null;
				}
				decoded.append(character);
			}
			else if (character == '"' || character < 0x20 && character != '\t'
					|| character == 0x7f) {
				return null;
			}
			else {
				decoded.append(character);
			}
		}
		return decoded.toString();
	}

	private static JsonNode parse(byte[] body) {
		try (JsonParser parser = JSON.tokenStreamFactory().createParser(body)) {
			JsonToken first = parser.nextToken();
			if (first == null) {
				return null;
			}
			JsonNode root = JSON.readTree(parser);
			return parser.nextToken() == null ? root : null;
		}
		catch (JacksonException exception) {
			return null;
		}
	}

	private static String query(Request request) {
		return request.name() + " " + request.preferredAddress();
	}

	private static StageExecution completedOrTimeout(
			CompletableFuture<StageExecution> future,
			boolean called,
			long startedNanos) {
		StageExecution timeout = timeoutExecution(called, startedNanos);
		if (!future.isDone()) {
			return timeout;
		}
		try {
			return future.getNow(timeout);
		}
		catch (CompletionException failure) {
			if (failure.getCause() instanceof Error fatal) {
				throw fatal;
			}
			return normalizationFailure(called, startedNanos);
		}
	}

	private static boolean forceTimeout(
			CompletableFuture<StageExecution> future,
			CallState callState,
			long startedNanos, Diagnostic diagnostic) {
		if (future.isDone()) {
			return false;
		}
		return future.complete(timeoutExecution(callState.cancel(), startedNanos, diagnostic));
	}

	private static StageExecution timeoutExecution(boolean called, long startedNanos) {
		return timeoutExecution(called, startedNanos, Diagnostic.ATTEMPT_DEADLINE);
	}

	private static StageExecution timeoutExecution(boolean called, long startedNanos, Diagnostic diagnostic) {
		return new StageExecution(ObservedStage.failure(
				failed(FailureReason.PROVIDER_TIMEOUT, true, 60), diagnostic), called, startedNanos);
	}

	private static void complete(
			CompletableFuture<StageExecution> future,
			CallState callState,
			Supplier<StageExecution> operation) {
		long started = System.nanoTime();
		try {
			future.complete(operation.get());
		}
		catch (ExceptionInInitializerError invalid) {
			future.complete(normalizationFailure(callState.called(), started));
		}
		catch (Error fatal) {
			future.completeExceptionally(fatal);
		}
		catch (RuntimeException failure) {
			// Parser/normalizer failures are invalid responses, never invented timeouts.
			future.complete(normalizationFailure(callState.called(), started));
		}
	}

	private static StageExecution normalizationFailure(boolean called, long startedNanos) {
		return new StageExecution(ObservedStage.failure(
				failed(FailureReason.PROVIDER_RESPONSE_INVALID, false, 0),
				Diagnostic.NORMALIZATION_FAILURE), called, startedNanos);
	}

	private static void interrupt(boolean required, Thread thread) {
		if (required) {
			thread.interrupt();
		}
	}

	private static boolean join(Thread... threads) {
		boolean interrupted = false;
		for (Thread thread : threads) {
			while (thread.isAlive()) {
				try {
					thread.join();
				}
				catch (InterruptedException exception) {
					interrupted = true;
					for (Thread running : threads) {
						running.interrupt();
					}
				}
			}
		}
		return interrupted;
	}

	private void record(
			Operation operation, ObservedStage observed, boolean called, long duration) {
		StageResult result = observed.result();
		Outcome outcome;
		Reason reason = Reason.NONE;
		if (result.failure() != null) {
			outcome = result.failure().retryable() ? Outcome.RETRY_PENDING : Outcome.FAILED;
			reason = Reason.valueOf(result.failure().reason().name());
		}
		else if (result.status() == StageStatus.CONFLICTED) {
			outcome = Outcome.CONFLICTED;
			reason = operation == Operation.SEARCH_BASIC
					? Reason.GENERAL_CONFLICT : Reason.BUSINESS_HOURS_CONFLICT;
		}
		else if (result.candidateCapDropped()) {
			outcome = Outcome.PARTIAL;
			reason = Reason.CANDIDATE_CAP_DROPPED;
		}
		else if (result.validSubsetOnly()) {
			outcome = Outcome.PARTIAL;
			reason = Reason.VALID_SUBSET_ONLY;
		}
		else {
			outcome = result.status() == StageStatus.AVAILABLE
					? Outcome.AVAILABLE : Outcome.NOT_FOUND;
		}
		Stage stage = operation == Operation.SEARCH_BASIC
				? Stage.TAVILY_SEARCH : Stage.TAVILY_EXTRACT;
		this.telemetry.record(new Event(
				Provider.TAVILY, operation, stage, outcome, reason, observed.diagnostic(),
				"tavily-place-research-repair.v4", called ? 1 : 0,
				observed.localRejectionCount(), observed.boundedInputTruncationCount(),
				observed.resultCount(), observed.failedResultCount(),
				observed.matchingSourceCount(), observed.validTextChannelCount(),
				observed.candidateCount(), observed.acceptedCandidateCount(),
				observed.rejectedCandidateCount(), observed.deduplicatedCandidateCount(),
				observed.conflictRemovedCandidateCount(), observed.capDroppedCandidateCount(), duration));
	}

	private static StageResult failed(
			FailureReason reason, boolean retryable, int retryAfterSeconds) {
		return StageResult.failed(new Failure(reason, retryable, retryAfterSeconds));
	}

	private static StageResult notFound() {
		return new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false);
	}

	private static boolean text(JsonNode node) {
		return node != null && node.isString();
	}

	private record SearchSource(Citation citation, String rawMarkdown) {
	}

	private record SearchMember(List<SearchSource> sources, int rejectedChannelCount) {

		private SearchMember {
			sources = List.copyOf(sources);
			if (rejectedChannelCount < 0) {
				throw new IllegalArgumentException("rejected channel count must be nonnegative");
			}
		}

		private static SearchMember invalid() {
			return new SearchMember(List.of(), 1);
		}
	}

	private record TextChannel(String value, boolean rejected) {
	}

	private record ObservedStage(
			StageResult result,
			Diagnostic diagnostic,
			int localRejectionCount,
			int boundedInputTruncationCount,
			int resultCount,
			int failedResultCount,
			int matchingSourceCount,
			int validTextChannelCount,
			int candidateCount,
			int acceptedCandidateCount,
			int rejectedCandidateCount,
			int deduplicatedCandidateCount,
			int conflictRemovedCandidateCount,
			int capDroppedCandidateCount) {

		private ObservedStage(StageResult result, Diagnostic diagnostic,
				int localRejectionCount, int boundedInputTruncationCount, int resultCount,
				int failedResultCount, int matchingSourceCount, int validTextChannelCount,
				int candidateCount, int acceptedCandidateCount, int rejectedCandidateCount) {
			this(result, diagnostic, localRejectionCount, boundedInputTruncationCount,
					resultCount, failedResultCount, matchingSourceCount, validTextChannelCount,
					candidateCount, acceptedCandidateCount, rejectedCandidateCount, 0, 0, 0);
		}

		private ObservedStage {
			Objects.requireNonNull(result, "result");
			Objects.requireNonNull(diagnostic, "diagnostic");
			if (localRejectionCount < 0 || boundedInputTruncationCount < 0
					|| resultCount < 0 || failedResultCount < 0
					|| matchingSourceCount < 0 || validTextChannelCount < 0
					|| candidateCount < 0 || acceptedCandidateCount < 0
					|| rejectedCandidateCount < 0) {
				throw new IllegalArgumentException("invalid bounded Tavily observation count");
			}
		}

		private static ObservedStage of(StageResult result) {
			return new ObservedStage(result, Diagnostic.NONE, 0, 0,
					0, 0, 0, 0, 0, 0, 0);
		}

		private static ObservedStage failure(StageResult result, Diagnostic diagnostic) {
			return new ObservedStage(result, diagnostic, 0, 0,
					0, 0, 0, 0, 0, 0, 0);
		}

		private static ObservedStage extract(
				StageResult result,
				Diagnostic diagnostic,
				int rejected,
				int results,
				int failedResults,
				int matchingSources,
				int validTextChannels,
				int candidates,
				int acceptedCandidates,
				int rejectedCandidates) {
			return new ObservedStage(result, diagnostic, rejected, 0,
					results, failedResults, matchingSources, validTextChannels,
					candidates, acceptedCandidates, rejectedCandidates);
		}
	}

	private record StageExecution(
			ObservedStage observed, boolean called, long startedNanos, long finishedNanos) {

		private StageExecution(ObservedStage observed, boolean called, long startedNanos) {
			this(observed, called, startedNanos, System.nanoTime());
		}

		private StageExecution {
			Objects.requireNonNull(observed, "observed");
		}

		private long durationMillis() {
			return Math.max(0, TimeUnit.NANOSECONDS.toMillis(this.finishedNanos - this.startedNanos));
		}
	}

	private static final class CallState {

		private static final int NOT_STARTED = 0;
		private static final int CALLED = 1;
		private static final int CANCELLED = 2;

		private int value = NOT_STARTED;

		private synchronized boolean begin(long deadlineNanos) {
			if (this.value != NOT_STARTED) {
				return false;
			}
			if (deadlineNanos - System.nanoTime() <= 0) {
				this.value = CANCELLED;
				return false;
			}
			this.value = CALLED;
			return true;
		}

		private synchronized boolean cancel() {
			if (this.value == NOT_STARTED) {
				this.value = CANCELLED;
				return false;
			}
			return called();
		}

		private synchronized boolean called() {
			return this.value == CALLED;
		}
	}

	record RetryAfter(int seconds, boolean outOfPolicy) {
	}
}
