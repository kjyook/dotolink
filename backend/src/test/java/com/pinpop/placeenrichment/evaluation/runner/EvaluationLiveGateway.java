package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence;
import com.pinpop.placeenrichment.evaluation.core.MapFirstEnrichmentContract;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Production endpoints used only by the explicit, approval-gated test-classpath launcher. */
final class EvaluationLiveGateway implements EvaluationRunner.Gateway {

	private static final int EXTRACT_RESPONSE_CAP = 32 * 1_024 * 1_024;
	private static final int GEMINI_RESPONSE_CAP = RESPONSE_BYTE_CAP;
	private static final int PROVIDER_ERROR_RESPONSE_CAP = 64 * 1_024;
	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private final EvaluationExecutionGate.ApprovedRun approved;
	private final HttpClient http;
	private final EvaluationRunner.EvidenceReviewBundle trace;
	private MapFirstEnrichmentContract.SearchDiagnostic searchDiagnostic;

	EvaluationLiveGateway(EvaluationExecutionGate.ApprovedRun approved) {
		this(approved, EvaluationRunner.EvidenceReviewBundle.none());
	}

	EvaluationLiveGateway(EvaluationExecutionGate.ApprovedRun approved, EvaluationRunner.EvidenceReviewBundle trace) {
		this(approved, HttpClient.newBuilder().proxy(new NoProxySelector())
				.connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER)
				.build(), trace);
	}

	EvaluationLiveGateway(EvaluationExecutionGate.ApprovedRun approved, HttpClient http) {
		this(approved, http, EvaluationRunner.EvidenceReviewBundle.none());
	}
	EvaluationLiveGateway(EvaluationExecutionGate.ApprovedRun approved, HttpClient http,
			EvaluationRunner.EvidenceReviewBundle trace) {
		this.approved = Objects.requireNonNull(approved);
		this.http = Objects.requireNonNull(http);
		this.trace = Objects.requireNonNull(trace);
	}

	@Override
	public SearchAcquisition search(TargetProfile target, EvaluationRunner.DispatchControl control) {
		return search(target, Search10EvaluationContract.searchRequest(target), control, false);
	}

	@Override
	public MapFirstEnrichmentContract.SearchDiagnostic lastSearchDiagnostic() { return this.searchDiagnostic; }

	@Override
	public EvaluationRunner.SearchExchange search(TargetProfile target, Set<Field> missing,
			EvaluationRunner.DispatchControl control) {
		SearchAcquisition acquisition = search(target,
				MapFirstEnrichmentContract.searchRequest(target.target(), missing), control, true);
		return new EvaluationRunner.SearchExchange(acquisition, this.searchDiagnostic);
	}

	private SearchAcquisition search(TargetProfile target, Map<String, Object> request,
			EvaluationRunner.DispatchControl control, boolean diagnostic) {
		this.searchDiagnostic = null;
		EvaluationRunProtocol.OperationBinding approvedBinding = binding(
				EvaluationRunProtocol.Operation.SEARCH);
		EvaluationRunProtocol.OperationBinding actual = EvaluationRunProtocol.expectedBinding(
				EvaluationRunProtocol.Operation.SEARCH, approvedBinding.timeout(),
				approvedBinding.maximumUsdPerCall());
		try {
			return control.dispatch(EvaluationRunner.Stage.SEARCH,
					EvaluationRunProtocol.Operation.SEARCH, actual, timeout -> {
					byte[] requestBody = encode(request);
					if (diagnostic) this.searchDiagnostic = new MapFirstEnrichmentContract.SearchDiagnostic(request, null, null);
					WireRead wire = exchange(EvaluationRunner.Stage.SEARCH, actual.endpoint(), requestBody,
							timeout, SEARCH_RESPONSE_BODY_CAP, control, false);
					HttpResponse<InputStream> response = wire.response();
					if (response.statusCode() < 200 || response.statusCode() >= 300
							|| !json(response)) {
						SearchAcquisition failed = SearchAcquisition.failed(
								failure(response.statusCode()));
						return new EvaluationRunner.DispatchReply<>(failed, Optional.empty(),
								EvaluationRunner.CallTerminal.PROVIDER_FAILURE, "search_http_rejected");
					}
					byte[] body = wire.body();
					if (body.length > SEARCH_RESPONSE_BODY_CAP) {
						SearchAcquisition tooLarge = new SearchAcquisition(
								SearchAcquisitionOutcome.SEARCH_RESPONSE_TOO_LARGE,
								List.of(), null, body.length);
						return new EvaluationRunner.DispatchReply<>(tooLarge, Optional.empty(),
								EvaluationRunner.CallTerminal.PROVIDER_FAILURE,
								"search_response_too_large");
					}
					EvaluationLiveSearchMapper.MappedSearch mapped;
					SearchAcquisition acquisition;
					try {
						mapped = EvaluationLiveSearchMapper.parse(body, target);
						if (diagnostic) {
							JsonNode responseJson = JSON.readTree(body);
							this.searchDiagnostic = new MapFirstEnrichmentContract.SearchDiagnostic(request,
									optionalString(responseJson, "query"), optionalString(responseJson, "request_id"));
						}
						acquisition = new SearchAcquisition(
								SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
								mapped.sources(), null, body.length);
					}
					catch (RuntimeException invalid) {
						mapped = null;
						acquisition = SearchAcquisition.failed(
								SearchFailureReason.MALFORMED_RESPONSE);
					}
					return new EvaluationRunner.DispatchReply<>(acquisition,
							tavilyCost(mapped == null ? null : mapped.credits()),
							callTerminal(acquisition),
							acquisition.outcome() == SearchAcquisitionOutcome.SEARCH_SUCCEEDED
									? null : acquisition.outcome().code());
				});
		}
		catch (EvaluationRunner.ProviderCallFailure failure) {
			return SearchAcquisition.failed(SearchFailureReason.PROVIDER_ERROR);
		}
	}

	private static String optionalString(JsonNode object, String key) {
		JsonNode value = object.get(key);
		if (value == null || value.isNull()) return null;
		if (!value.isString()) throw new IllegalArgumentException("invalid Search diagnostic field");
		return value.stringValue();
	}

	@Override
	public Search10ExtractContract.BasicBatch mapExtract(String placeId, EvaluationRunner.DispatchControl control) {
		URI url = KakaoMapEvidence.placeUrl(placeId);
		EvaluationRunProtocol.Operation operation = this.approved.record().authority().repair()
				? EvaluationRunProtocol.Operation.MAP_EXTRACT : EvaluationRunProtocol.Operation.ADVANCED_EXTRACT;
		EvaluationRunProtocol.OperationBinding approvedBinding = binding(operation);
		EvaluationRunProtocol.OperationBinding actual = EvaluationRunProtocol.expectedBinding(operation,
				approvedBinding.timeout(), approvedBinding.maximumUsdPerCall());
		try {
			return control.dispatch(EvaluationRunner.Stage.MAP_EXTRACT, operation, actual,
					timeout -> extract(actual, List.of(url), Search10ExtractContract.ExtractDepth.ADVANCED,
							timeout, EvaluationRunner.Stage.MAP_EXTRACT, control));
		}
		catch (EvaluationRunner.ProviderCallFailure failure) {
			return failedBatch(List.of(url), dispatchFailure(failure), null);
		}
	}

	@Override
	public Search10ExtractContract.BasicBatch basicExtract(List<URI> urls,
			EvaluationRunner.DispatchControl control) {
		EvaluationRunProtocol.Operation operation = EvaluationRunProtocol.Operation.BASIC_EXTRACT;
		EvaluationRunProtocol.OperationBinding approvedBinding = binding(operation);
		EvaluationRunProtocol.OperationBinding actual = EvaluationRunProtocol.expectedBinding(operation,
				approvedBinding.timeout(), approvedBinding.maximumUsdPerCall());
		try {
			return control.dispatch(EvaluationRunner.Stage.BASIC_EXTRACT, operation, actual,
					timeout -> extract(actual, urls, Search10ExtractContract.ExtractDepth.BASIC,
							timeout, EvaluationRunner.Stage.BASIC_EXTRACT, control));
		}
		catch (EvaluationRunner.ProviderCallFailure failure) {
			return new Search10ExtractContract.BasicBatch(List.of(), urls.stream()
					.map(url -> new Search10ExtractContract.ProviderFailure(url,
							dispatchFailure(failure), null)).toList());
		}
	}

	@Override
	public Search10ExtractContract.AdvancedReply advancedExtract(URI url,
			EvaluationRunner.DispatchControl control) {
		EvaluationRunProtocol.Operation operation = EvaluationRunProtocol.Operation.ADVANCED_EXTRACT;
		EvaluationRunProtocol.OperationBinding approvedBinding = binding(operation);
		EvaluationRunProtocol.OperationBinding actual = EvaluationRunProtocol.expectedBinding(operation,
				approvedBinding.timeout(), approvedBinding.maximumUsdPerCall());
		try {
			Search10ExtractContract.BasicBatch batch = control.dispatch(
					EvaluationRunner.Stage.ADVANCED_EXTRACT, operation, actual,
					timeout -> extract(actual, List.of(url),
							Search10ExtractContract.ExtractDepth.ADVANCED, timeout,
							EvaluationRunner.Stage.ADVANCED_EXTRACT, control));
			if (batch.results().size() == 1 && batch.failedResults().isEmpty()) {
				return Search10ExtractContract.AdvancedReply.success(batch.results().getFirst());
			}
			Search10ExtractContract.ProviderFailure failure = batch.failedResults().isEmpty()
					? new Search10ExtractContract.ProviderFailure(url,
							Search10ExtractContract.FailureKind.PROVIDER_ERROR, null)
					: batch.failedResults().getFirst();
			return Search10ExtractContract.AdvancedReply.failed(failure);
		}
		catch (EvaluationRunner.ProviderCallFailure failure) {
			return Search10ExtractContract.AdvancedReply.failed(
					new Search10ExtractContract.ProviderFailure(url,
							dispatchFailure(failure), null));
		}
	}

	private EvaluationRunner.DispatchReply<Search10ExtractContract.BasicBatch> extract(
			EvaluationRunProtocol.OperationBinding actual, List<URI> urls,
			Search10ExtractContract.ExtractDepth depth, Duration timeout, EvaluationRunner.Stage stage,
			EvaluationRunner.DispatchControl control) throws Exception {
		Map<String, Object> request = new java.util.LinkedHashMap<>(Search10ExtractContract.extractRequest(urls, depth));
		if (stage == EvaluationRunner.Stage.MAP_EXTRACT && this.approved.record().authority().repair())
			request.put("timeout", 60);
		byte[] requestBody = encode(request);
		WireRead wire = exchange(stage, actual.endpoint(), requestBody, timeout, EXTRACT_RESPONSE_CAP, control, false);
		HttpResponse<InputStream> response = wire.response();
		if (response.statusCode() < 200 || response.statusCode() >= 300 || !json(response)) {
			Search10ExtractContract.FailureKind kind = extractFailure(response.statusCode());
			if (json(response)) {
				byte[] error = wire.body();
				if (error.length <= PROVIDER_ERROR_RESPONSE_CAP)
					kind = extractHttpFailure(response.statusCode(), error);
			}
			Search10ExtractContract.BasicBatch failed = failedBatch(urls, kind, retryAfter(response));
			return new EvaluationRunner.DispatchReply<>(failed, Optional.empty(),
					EvaluationRunner.CallTerminal.PROVIDER_FAILURE, "extract_http_rejected");
		}
		byte[] body = wire.body();
		if (body.length > EXTRACT_RESPONSE_CAP) {
			Search10ExtractContract.BasicBatch failed = failedBatch(urls,
					Search10ExtractContract.FailureKind.RESPONSE_TOO_LARGE, null);
			return new EvaluationRunner.DispatchReply<>(failed, Optional.empty(),
					EvaluationRunner.CallTerminal.PROVIDER_FAILURE, "extract_response_too_large");
		}
		ParsedExtract parsed = parseExtract(body, urls);
		return new EvaluationRunner.DispatchReply<>(parsed.batch(), tavilyCost(parsed.credits()),
				EvaluationRunner.CallTerminal.SUCCESS, null);
	}

	@Override
	public EvaluationCandidateAdapter.ModelResponse selectSources(
			EvaluationCandidateAdapter.Invocation invocation,
			EvaluationRunner.DispatchControl control) {
		GeminiWire wire = gemini(EvaluationRunner.Stage.SELECTION_RECOVERY,
				EvaluationRunProtocol.Operation.FLASH, invocation.modelId(),
				invocation.wireRequestBody(), control);
		if (wire.candidateFailure() != null)
			throw new EvaluationCandidateAdapter.TransportFailure(wire.candidateFailure());
		return new EvaluationCandidateAdapter.ModelResponse(wire.finishReason(), wire.body());
	}

	@Override
	public EvaluationCandidateAdapter.ModelResponse flash(
			EvaluationCandidateAdapter.Invocation invocation,
			EvaluationRunner.DispatchControl control) {
		return generate(EvaluationRunner.Stage.FLASH, invocation, control);
	}

	@Override
	public EvaluationCandidateAdapter.ModelResponse mapFlash(EvaluationCandidateAdapter.Invocation invocation,
			EvaluationRunner.DispatchControl control) {
		return generate(EvaluationRunner.Stage.MAP_FLASH, invocation, control);
	}

	private EvaluationCandidateAdapter.ModelResponse generate(EvaluationRunner.Stage stage,
			EvaluationCandidateAdapter.Invocation invocation, EvaluationRunner.DispatchControl control) {
		GeminiWire wire = gemini(stage,
				EvaluationRunProtocol.Operation.FLASH, invocation.modelId(),
				invocation.wireRequestBody(), control);
		if (wire.candidateFailure() != null)
			throw new EvaluationCandidateAdapter.TransportFailure(wire.candidateFailure());
		return new EvaluationCandidateAdapter.ModelResponse(wire.finishReason(), wire.body());
	}

	private GeminiWire gemini(EvaluationRunner.Stage stage,
			EvaluationRunProtocol.Operation operation, String modelId, String wireBody,
			EvaluationRunner.DispatchControl control) {
		EvaluationRunProtocol.OperationBinding approvedBinding = binding(operation);
		URI endpoint = URI.create(GeminiProtocol.PRODUCTION_BASE_URI
				+ GeminiProtocol.endpointPath(modelId));
		EvaluationRunProtocol.OperationBinding actual = new EvaluationRunProtocol.OperationBinding(
				"GEMINI", "GENERATE_CONTENT", modelId, endpoint, approvedBinding.timeout(),
				approvedBinding.maximumUsdPerCall());
		try {
			return control.dispatch(stage, operation, actual, timeout -> {
				WireRead wire = exchange(stage, endpoint, wireBody.getBytes(StandardCharsets.UTF_8),
						timeout, GEMINI_RESPONSE_CAP, control, true);
				HttpResponse<InputStream> response = wire.response();
				if (response.statusCode() < 200 || response.statusCode() >= 300 || !json(response)) {
					boolean inputLimit = false;
					if (response.statusCode() == 400 && json(response)) {
						byte[] failureBody = wire.body();
						inputLimit = failureBody.length <= PROVIDER_ERROR_RESPONSE_CAP
								&& providerDeclaredGeminiInputLimit(response.statusCode(), failureBody);
					}
					GeminiWire failed = GeminiWire.failure(inputLimit
							? CandidateOutcome.INPUT_LIMIT : CandidateOutcome.PROVIDER_FAILURE);
					return new EvaluationRunner.DispatchReply<>(failed, Optional.empty(),
							EvaluationRunner.CallTerminal.PROVIDER_FAILURE,
							inputLimit ? "gemini_input_limit" : "gemini_http_rejected");
				}
				byte[] body = wire.body();
				if (body.length > GEMINI_RESPONSE_CAP) {
					return new EvaluationRunner.DispatchReply<>(GeminiWire.failure(
							CandidateOutcome.RESPONSE_TOO_LARGE),
							Optional.empty(), EvaluationRunner.CallTerminal.PROVIDER_FAILURE,
							"gemini_response_too_large");
				}
				GeminiWire result = envelope(body);
				return new EvaluationRunner.DispatchReply<>(result,
						geminiCost(result.usage()), EvaluationRunner.CallTerminal.SUCCESS, null);
			});
		}
		catch (EvaluationRunner.ProviderCallFailure failure) {
			return GeminiWire.failure(CandidateOutcome.PROVIDER_FAILURE);
		}
	}

	/** Request/response bodies only. Headers, credentials and provider exception messages are never logged. */
	private WireRead exchange(EvaluationRunner.Stage stage, URI endpoint, byte[] request,
			Duration timeout, int successCap, EvaluationRunner.DispatchControl control, boolean gemini) throws Exception {
		String caseId = control.reportCaseId();
		this.trace.trace(caseId, stage.name(), Map.of("kind", "REQUEST", "endpoint", endpoint.toASCIIString(),
				"timeoutMillis", timeout.toMillis(), "body", redact(new String(request, StandardCharsets.UTF_8))));
		long started = System.nanoTime();
		int status = 0;
		try {
			HttpResponse<InputStream> response = send(endpoint, request, gemini ? null : this.approved.tavilyCredential(),
					gemini ? this.approved.geminiCredential() : null, timeout);
			status = response.statusCode();
			int cap = status >= 200 && status < 300 ? successCap : PROVIDER_ERROR_RESPONSE_CAP;
			byte[] body = bounded(response.body(), cap + 1, remaining(timeout, started));
			this.trace.trace(caseId, stage.name(), Map.of("kind", "RESPONSE", "httpStatus", status,
					"elapsedMillis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
					"readComplete", body.length <= cap, "observedBytes", body.length,
					"body", redact(new String(body, StandardCharsets.UTF_8))));
			return new WireRead(response, body);
		}
		catch (Exception failure) {
			this.trace.trace(caseId, stage.name(), Map.of("kind", "TRANSPORT_FAILURE", "httpStatus", status,
					"elapsedMillis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
					"readComplete", false, "failureType", failure.getClass().getSimpleName()));
			throw failure;
		}
	}
	private String redact(String text) {
		String first = this.approved.tavilyCredential(), second = this.approved.geminiCredential();
		if (first.length() < second.length()) { String swap = first; first = second; second = swap; }
		return text.replace(first, "<credential-redacted>").replace(second, "<credential-redacted>");
	}
	private record WireRead(HttpResponse<InputStream> response, byte[] body) { }

	private HttpResponse<InputStream> send(URI endpoint, byte[] body, String tavilyCredential,
			String geminiCredential, Duration timeout) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint).timeout(timeout)
				.header("Accept", "application/json").header("Accept-Encoding", "identity")
				.header("Content-Type", "application/json");
		if (tavilyCredential != null) builder.header("Authorization", "Bearer " + tavilyCredential);
		if (geminiCredential != null) builder.header("x-goog-api-key", geminiCredential);
		try {
			return this.http.send(builder.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
					HttpResponse.BodyHandlers.ofInputStream());
		}
		catch (HttpTimeoutException failure) { throw new EvaluationRunner.TransportTimedOut(); }
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new EvaluationRunner.TransportTimedOut();
		}
	}

	static ParsedExtract parseExtract(byte[] body, List<URI> requested) {
		JsonNode root = JSON.readTree(body);
		JsonNode results = root == null ? null : root.get("results");
		JsonNode failures = root == null ? null : root.get("failed_results");
		if (results == null || !results.isArray() || failures == null || !failures.isArray())
			throw new IllegalArgumentException("invalid Extract result envelope");
		List<Search10ExtractContract.ProviderResult> success = new ArrayList<>();
		for (JsonNode item : results) {
			String url = string(item, "url");
			String raw = string(item, "raw_content");
			if (url == null || raw == null || raw.isBlank()) continue;
			try {
				URI returned = URI.create(url);
				URI requestedUrl = requested.stream().filter(value -> canonicalUrl(value)
						.equals(canonicalUrl(returned))).findFirst().orElse(returned);
				success.add(new Search10ExtractContract.ProviderResult(requestedUrl, returned,
						nullableUri(item, "final_url"), nullableUri(item, "canonical_url"),
						Objects.toString(string(item, "title"), ""), raw,
						SourceCoverage.FULL));
			}
			catch (RuntimeException invalidMember) { }
		}
		List<Search10ExtractContract.ProviderFailure> failed = new ArrayList<>();
		for (JsonNode item : failures) {
			String url = string(item, "url");
			if (url == null) continue;
			try {
				failed.add(new Search10ExtractContract.ProviderFailure(URI.create(url),
						classifyError(string(item, "error")), null));
			}
			catch (RuntimeException invalidMember) { }
		}
		return new ParsedExtract(new Search10ExtractContract.BasicBatch(success, failed),
				credits(root));
	}

	private static GeminiWire envelope(byte[] body) {
		try {
			JsonNode root = JSON.readTree(body);
			TokenUsage usage = usage(root == null ? null : root.get("usageMetadata"));
			JsonNode candidates = root == null ? null : root.get("candidates");
			if (candidates == null || !candidates.isArray() || candidates.size() != 1
					|| !candidates.get(0).isObject()) return GeminiWire.invalid(usage);
			JsonNode candidate = candidates.get(0);
			JsonNode finish = candidate.get("finishReason");
			if (finish == null || !finish.isString()) return GeminiWire.invalid(usage);
			FinishReason reason = "STOP".equals(finish.stringValue()) ? FinishReason.STOP
					: "MAX_TOKENS".equals(finish.stringValue()) ? FinishReason.MAX_TOKENS
					: FinishReason.OTHER;
			String text = null;
			if (reason == FinishReason.STOP) {
				JsonNode parts = candidate.path("content").path("parts");
				if (!parts.isArray() || parts.size() != 1 || !validTextPart(parts.get(0)))
					return GeminiWire.invalid(usage);
				text = parts.get(0).get("text").stringValue();
			}
			return new GeminiWire(reason, text, null, usage);
		}
		catch (RuntimeException invalid) { return GeminiWire.invalid(TokenUsage.absent()); }
	}

	private static boolean validTextPart(JsonNode part) {
		if (part == null || !part.isObject() || part.get("text") == null
				|| !part.get("text").isString()) return false;
		int allowed = 1;
		JsonNode thought = part.get("thought");
		if (thought != null) {
			if (!thought.isBoolean() || thought.booleanValue()) return false;
			allowed++;
		}
		JsonNode signature = part.get("thoughtSignature");
		if (signature != null) {
			if (!signature.isString() || !base64(signature.stringValue())) return false;
			allowed++;
		}
		return part.size() == allowed;
	}

	static boolean providerDeclaredGeminiInputLimit(int status, byte[] body) {
		if (status != 400 || body == null) return false;
		try {
			JsonNode error = JSON.readTree(body).path("error");
			if (!error.isObject()
					|| !"INVALID_ARGUMENT".equals(string(error, "status"))) return false;
			String message = Objects.toString(string(error, "message"), "")
					.toLowerCase(Locale.ROOT);
			return message.contains("input token count")
					&& (message.contains("exceed") || message.contains("maximum"));
		}
		catch (RuntimeException invalid) { return false; }
	}

	private Optional<BigDecimal> tavilyCost(BigDecimal credits) {
		if (credits == null || credits.signum() <= 0) return Optional.empty();
		BigDecimal value = usd(credits.multiply(
				this.approved.record().authority().pricing().tavilyUsdPerCredit()));
		return value.signum() > 0 ? Optional.of(value) : Optional.empty();
	}

	private Optional<BigDecimal> geminiCost(TokenUsage usage) {
		if (usage.input() == null || usage.output() == null) return Optional.empty();
		EvaluationRunProtocol.Pricing pricing = this.approved.record().authority().pricing();
		BigDecimal inputRate = pricing.flashInputUsdPerMillionTokens();
		BigDecimal outputRate = pricing.flashOutputUsdPerMillionTokens();
		BigDecimal value = usd(BigDecimal.valueOf(usage.input()).multiply(inputRate)
				.add(BigDecimal.valueOf(usage.output()).multiply(outputRate))
				.divide(BigDecimal.valueOf(1_000_000), 9, RoundingMode.CEILING));
		return value.signum() > 0 ? Optional.of(value) : Optional.empty();
	}

	private EvaluationRunProtocol.OperationBinding binding(EvaluationRunProtocol.Operation value) {
		return this.approved.record().authority().operations().get(value);
	}

	private static byte[] encode(Map<String, Object> value) {
		try { return JSON.writeValueAsBytes(value); }
		catch (RuntimeException failure) { throw new IllegalArgumentException("request encoding failed"); }
	}

	static byte[] bounded(InputStream input, int cap, Duration timeout) throws IOException {
		Objects.requireNonNull(input, "input");
		if (cap <= 0 || timeout == null || timeout.isNegative() || timeout.isZero()) {
			close(input);
			throw new EvaluationRunner.TransportTimedOut();
		}
		FutureTask<byte[]> read = new FutureTask<>(() -> {
			try (input) { return input.readNBytes(cap); }
		});
		Thread reader = Thread.ofVirtual().name("pinpop-evaluation-body-read").start(read);
		try {
			return read.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
		}
		catch (TimeoutException failure) {
			close(input);
			read.cancel(true);
			throw new EvaluationRunner.TransportTimedOut();
		}
		catch (InterruptedException failure) {
			close(input);
			read.cancel(true);
			Thread.currentThread().interrupt();
			throw new EvaluationRunner.TransportTimedOut();
		}
		catch (ExecutionException failure) {
			Throwable cause = failure.getCause();
			if (cause instanceof IOException io) throw io;
			if (cause instanceof RuntimeException runtime) throw runtime;
			throw new IOException("response body read failed", cause);
		}
		finally {
			if (read.isDone()) reader.interrupt();
		}
	}

	private static Duration remaining(Duration timeout, long started) {
		long elapsedNanos = Math.max(0, System.nanoTime() - started);
		Duration remaining = timeout.minusNanos(Math.min(elapsedNanos, timeout.toNanos()));
		if (remaining.isZero() || remaining.isNegative())
			throw new EvaluationRunner.TransportTimedOut();
		return remaining;
	}

	private static void close(InputStream input) {
		try { input.close(); } catch (IOException ignored) { }
	}

	private static boolean json(HttpResponse<?> response) {
		return response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0]
				.trim().equalsIgnoreCase("application/json");
	}

	private static Duration retryAfter(HttpResponse<?> response) {
		return retryAfter(response.headers().firstValue("Retry-After").orElse(null),
				Instant.now());
	}

	static Duration retryAfter(String value, Instant now) {
		if (value == null || now == null) return null;
		if (value.matches("[0-9]{1,6}")) return Duration.ofSeconds(Long.parseLong(value));
		try {
			Duration delay = Duration.between(now, ZonedDateTime.parse(value,
					DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
			return delay.isNegative() ? Duration.ZERO : delay;
		}
		catch (DateTimeParseException invalid) { return null; }
	}

	static Search10ExtractContract.FailureKind dispatchFailure(
			EvaluationRunner.ProviderCallFailure failure) {
		return "provider_timeout".equals(failure.getMessage())
				? Search10ExtractContract.FailureKind.TIMEOUT
				: Search10ExtractContract.FailureKind.PROVIDER_ERROR;
	}

	private static SearchFailureReason failure(int status) {
		if (status == 429) return SearchFailureReason.RATE_LIMIT;
		if (status >= 500) return SearchFailureReason.SERVER_ERROR;
		return SearchFailureReason.PROVIDER_ERROR;
	}

	private static Search10ExtractContract.FailureKind extractFailure(int status) {
		if (status == 429) return Search10ExtractContract.FailureKind.RATE_LIMIT;
		if (status >= 500) return Search10ExtractContract.FailureKind.SERVER_ERROR;
		return Search10ExtractContract.FailureKind.PROVIDER_ERROR;
	}

	static Search10ExtractContract.FailureKind extractHttpFailure(int status, byte[] body) {
		try {
			JsonNode root = JSON.readTree(body);
			JsonNode error = root == null ? null : root.get("error");
			String message = error != null && error.isString() ? error.stringValue()
					: string(error, "message");
			if (message == null) message = string(root, "detail");
			Search10ExtractContract.FailureKind declared = classifyError(message);
			if (declared.accessBlocked()) return declared;
		}
		catch (RuntimeException invalid) { }
		return extractFailure(status);
	}

	static Search10ExtractContract.FailureKind classifyError(String error) {
		String value = Objects.toString(error, "").toLowerCase(Locale.ROOT);
		if (value.contains("login")) return Search10ExtractContract.FailureKind.LOGIN_REQUIRED;
		if (value.contains("private")) return Search10ExtractContract.FailureKind.PRIVATE_CONTENT;
		if (value.contains("policy_blocked") || value.contains("policy blocked")
				|| value.contains("blocked by policy"))
			return Search10ExtractContract.FailureKind.POLICY_BLOCKED;
		if (value.contains("challenge") || value.contains("captcha"))
			return Search10ExtractContract.FailureKind.CHALLENGE_REQUIRED;
		if (value.contains("rate") || value.contains("429"))
			return Search10ExtractContract.FailureKind.RATE_LIMIT;
		if (value.contains("timeout")) return Search10ExtractContract.FailureKind.TIMEOUT;
		return Search10ExtractContract.FailureKind.PROVIDER_ERROR;
	}

	private static Search10ExtractContract.BasicBatch failedBatch(List<URI> urls,
			Search10ExtractContract.FailureKind kind, Duration retryAfter) {
		return new Search10ExtractContract.BasicBatch(List.of(), urls.stream()
				.map(url -> new Search10ExtractContract.ProviderFailure(url, kind, retryAfter)).toList());
	}

	private static EvaluationRunner.CallTerminal callTerminal(SearchAcquisition value) {
		return value.outcome() == SearchAcquisitionOutcome.SEARCH_SUCCEEDED
				? EvaluationRunner.CallTerminal.SUCCESS : EvaluationRunner.CallTerminal.PROVIDER_FAILURE;
	}

	private static BigDecimal credits(JsonNode root) {
		JsonNode value = root == null ? null : root.path("usage").get("credits");
		return value != null && value.isNumber() && value.decimalValue().signum() >= 0
				? value.decimalValue() : null;
	}

	private static String string(JsonNode object, String key) {
		JsonNode value = object == null ? null : object.get(key);
		return value != null && value.isString() ? value.stringValue() : null;
	}

	private static URI nullableUri(JsonNode object, String key) {
		String value = string(object, key);
		return value == null || value.isBlank() ? null : URI.create(value);
	}

	private static TokenUsage usage(JsonNode value) {
		return value == null || !value.isObject() ? TokenUsage.absent()
				: new TokenUsage(nonnegative(value.get("promptTokenCount")),
						nonnegative(value.get("candidatesTokenCount")),
						nonnegative(value.get("thoughtsTokenCount")));
	}

	private static Long nonnegative(JsonNode value) {
		return value != null && value.isIntegralNumber() && value.canConvertToLong()
				&& value.longValue() >= 0 ? value.longValue() : null;
	}

	private static boolean base64(String value) {
		if (value == null || value.isBlank()) return false;
		for (Base64.Decoder decoder : List.of(Base64.getDecoder(), Base64.getUrlDecoder())) {
			try { decoder.decode(value); return true; }
			catch (IllegalArgumentException invalid) { }
		}
		return false;
	}

	private static BigDecimal usd(BigDecimal value) {
		return value.setScale(9, RoundingMode.CEILING).stripTrailingZeros();
	}

	record ParsedExtract(Search10ExtractContract.BasicBatch batch, BigDecimal credits) { }
	private record TokenUsage(Long input, Long candidateOutput, Long thoughts) {
		static TokenUsage absent() { return new TokenUsage(null, null, null); }
		Long output() {
			return this.candidateOutput == null ? null
					: Math.addExact(this.candidateOutput, this.thoughts == null ? 0 : this.thoughts);
		}
	}
	private record GeminiWire(FinishReason finishReason, String body,
			CandidateOutcome candidateFailure, TokenUsage usage) {
		static GeminiWire failure(CandidateOutcome candidate) {
			return new GeminiWire(null, null, candidate, TokenUsage.absent());
		}
		static GeminiWire invalid(TokenUsage usage) {
			return new GeminiWire(FinishReason.OTHER, null, null, usage);
		}
	}

	private static final class NoProxySelector extends ProxySelector {
		@Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
		@Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
	}
}
