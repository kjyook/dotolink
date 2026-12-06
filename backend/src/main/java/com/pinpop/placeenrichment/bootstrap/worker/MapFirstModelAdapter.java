package com.pinpop.placeenrichment.bootstrap.worker;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSelectionRecovery;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.modelinference.application.port.in.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Feature-owned input/schema mapping through the public model use case, not HTTP. */
final class MapFirstModelAdapter implements MapFirstModelPort {
	private static final ObjectMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
	private final RunStructuredPromptUseCase model;
	private final ModelInferenceSession session;
	private final MapFirstJobControl control;
	private final Map<Object, Prepared> prepared = new IdentityHashMap<>();
	MapFirstModelAdapter(RunStructuredPromptUseCase model, ModelInferenceSession session, MapFirstJobControl control) {
		this.model = model; this.session = session; this.control = control;
	}
	@Override public int requestBytes(Generation input) { return prepare(input, "PRIMARY", EnumSet.allOf(Field.class)).bytes(); }
	@Override public int requestBytes(Selection input) { return prepare(input).bytes(); }
	@Override public ModelOutput generate(Generation input) {
		if (input.stage() == Stage.WEB && input.missing().isEmpty())
			for (SourceDocument source : input.sources().sources()) if (!source.sourceId().startsWith("kakao-map-")) this.control.source(source, "TAVILY_SEARCH");
		Prepared primary = prepare(input, "PRIMARY", EnumSet.allOf(Field.class));
		RunStructuredPromptResult first = invoke(primary, stage(input));
		if (first instanceof RunStructuredPromptResult.Succeeded success) { {
			try { return parse(success.json(), EnumSet.allOf(Field.class), "primary-"); }
			catch (MapFirstProviderFailure failure) { this.control.failure(failure); throw failure; }
		} } else { }
		var failed = (RunStructuredPromptResult.Failed) first;
		if (!"GEMINI_OUTPUT_LIMIT".equals(failed.providerReasonCode()) && failed.reason() != ModelInferenceFailureReason.RESPONSE_TOO_LARGE)
			throw fail(failed);
		List<CandidateFact> facts = new ArrayList<>(); List<ConflictClaim> conflicts = new ArrayList<>();
		List<OfficialClaim> official = new ArrayList<>(); List<KeywordMerge> merges = new ArrayList<>();
		MapFirstProviderFailure last = null;
		List<Set<Field>> groups = List.of(Set.of(Field.FEATURE_REVIEW), Set.of(Field.MENU, Field.PRICE), Set.of(Field.PARKING, Field.BUSINESS_HOURS));
		List<String> names = List.of("FEATURES_REVIEWS", "MENU_PRICES", "PARKING_HOURS");
		for (int i = 0; i < groups.size(); i++) {
			try {
				Prepared request = prepare(input, names.get(i), groups.get(i));
				RunStructuredPromptResult result = invoke(request, stage(input));
				if (result instanceof RunStructuredPromptResult.Failed failure) { throw mapped(failure); } else { }
				ModelOutput output = parse(((RunStructuredPromptResult.Succeeded) result).json(), groups.get(i), "group-" + i + "-");
				List<CandidateFact> nextFacts = new ArrayList<>(facts); nextFacts.addAll(output.candidate().facts());
				List<ConflictClaim> nextConflicts = new ArrayList<>(conflicts); nextConflicts.addAll(output.conflicts());
				List<OfficialClaim> nextOfficial = new ArrayList<>(official);
				for (OfficialClaim claim : output.officialClaims()) if (nextOfficial.stream().noneMatch(old -> old.sourceId().equals(claim.sourceId()))) nextOfficial.add(claim);
				List<KeywordMerge> nextMerges = new ArrayList<>(merges); nextMerges.addAll(output.keywordMerges());
				try { new ModelOutput(new Candidate(CandidateOutcome.SUCCESS, nextFacts), nextConflicts, nextOfficial, nextMerges); }
				catch (IllegalArgumentException exceedsBound) {
					new FeatureParseObservation(MapFirstDiagnosticEvent.Branch.MODEL_FEATURE_RESULT)
							.rejectedBound(nextFacts.size(), facts.size());
					throw invalid();
				}
				// A malformed recovery group cannot corrupt already validated groups or exceed the wire cap.
				facts = nextFacts; conflicts = nextConflicts; official = nextOfficial; merges = nextMerges;
			}
			catch (MapFirstProviderFailure failure) { last = failure; if (failure.hardStop()) break; }
		}
		if (last != null) {
			this.control.failure(last);
			if (facts.isEmpty()) throw last;
		}
		return new ModelOutput(new Candidate(facts.isEmpty() ? CandidateOutcome.NO_FACTS
				: last == null ? CandidateOutcome.SUCCESS : CandidateOutcome.PARTIAL, facts), conflicts, official, merges);
	}
	@Override public MapFirstSelectionRecovery.Reply select(Selection input) {
		var result = invoke(prepare(input), MapFirstCallObservation.Stage.MODEL_SELECTION);
		if (result instanceof RunStructuredPromptResult.Failed failed) { throw fail(failed); } else { }
		var diagnostic = new FeatureParseObservation(MapFirstDiagnosticEvent.Branch.MODEL_SELECTION_FEATURE_RESULT);
		try {
			JsonNode root = JSON.readTree(((RunStructuredPromptResult.Succeeded) result).json());
			List<MapFirstSelectionRecovery.Evaluation> evaluations = new ArrayList<>();
			diagnostic.inputs = root.get("evaluations") == null ? 0 : root.get("evaluations").size();
			for (JsonNode row : root.get("evaluations")) {
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				String sourceId = string(row, "sourceId"), identity = string(row, "identityStatus"), page = string(row, "pageKind");
				boolean usable = row.get("usableForExtract").booleanValue();
				String sourceName = string(row, "sourceName"), branch = string(row, "branchName");
				List<EvidenceLocator> proof = evidence(row.get("evidence"), diagnostic);
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				String reason = string(row, "reason");
				// Classification only: Evaluation remains the sole business validator.
				diagnostic.reason = selectionFailureReason(sourceId, identity, page, sourceName, branch, reason);
				evaluations.add(new MapFirstSelectionRecovery.Evaluation(sourceId, identity, page, usable,
						sourceName, branch, proof, reason));
				diagnostic.outputs = evaluations.size();
			}
			diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
			List<String> selected = strings(root.get("selectedSourceIds"));
			String reason = string(root, "selectionReason");
			diagnostic.reason = reason == null || reason.isBlank() || evaluations.isEmpty()
					? MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
			var parsed = new MapFirstSelectionRecovery.Reply(evaluations, selected, reason);
			diagnostic.report(MapFirstDiagnosticEvent.Outcome.PASSED, MapFirstDiagnosticEvent.Reason.FEATURE_PARSE_PASSED);
			return parsed;
		}
		catch (RuntimeException malformed) {
			diagnostic.report(MapFirstDiagnosticEvent.Outcome.REJECTED, diagnostic.reason);
			var failure = invalid(); this.control.failure(failure); throw failure;
		}
	}
	private RunStructuredPromptResult invoke(Prepared request, MapFirstCallObservation.Stage stage) {
		this.control.check();
		if (bytes(request.input().text()) > INPUT_BYTE_CAP || request.bytes() > REQUEST_BYTE_CAP) {
			var failure = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INPUT_LIMIT, false, true); this.control.failure(failure); throw failure;
		}
		long start = System.nanoTime();
		try (MapFirstCallAccess.Call call = this.control.reserve(stage)) {
			RunStructuredPromptResult result = this.model.run(new RunStructuredPromptCommand(
					"map-first", this.session, request.profile(), request.input(), this.control.remaining(Duration.ofSeconds(30)),
					() -> Thread.currentThread().isInterrupted() || this.control.admission().isCancellationRequested(), this.control.admission()));
			ModelInvocationObservation observed = result.observation();
			MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.MODEL, MapFirstDiagnosticEvent.Branch.MODEL_NATIVE_RESULT,
					MapFirstDiagnosticEvent.Outcome.RETURNED, switch (observed.outcome() ){
						case SUCCEEDED -> MapFirstDiagnosticEvent.Reason.NATIVE_SUCCEEDED;
						case TIMED_OUT -> MapFirstDiagnosticEvent.Reason.NATIVE_TIMED_OUT;
						case CANCELLED -> MapFirstDiagnosticEvent.Reason.NATIVE_CANCELLED;
						case RATE_LIMITED -> MapFirstDiagnosticEvent.Reason.NATIVE_RATE_LIMITED;
						default -> MapFirstDiagnosticEvent.Reason.NATIVE_FAILED;
					});
			var genericReason = genericReason(result);
			MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.MODEL, MapFirstDiagnosticEvent.Branch.MODEL_GENERIC_RESULT,
					result instanceof RunStructuredPromptResult.Succeeded ? MapFirstDiagnosticEvent.Outcome.PASSED
							: genericReason == MapFirstDiagnosticEvent.Reason.GENERIC_SCHEMA_REJECTED
									|| genericReason == MapFirstDiagnosticEvent.Reason.GENERIC_JSON_REJECTED
									? MapFirstDiagnosticEvent.Outcome.REJECTED : MapFirstDiagnosticEvent.Outcome.SKIPPED,
					genericReason);
			if (observed.promptTokenCount() == null || observed.totalTokenCount() == null)
				MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.MODEL, MapFirstDiagnosticEvent.Branch.MODEL_NATIVE_RESULT,
						MapFirstDiagnosticEvent.Outcome.UNKNOWN, MapFirstDiagnosticEvent.Reason.NATIVE_USAGE_UNKNOWN);
			call.complete(new MapFirstCallObservation(stage, MapFirstCallObservation.Outcome.valueOf(observed.outcome().name()),
					Math.min(240000, Duration.ofNanos(System.nanoTime() - start).toMillis()), observed.callCount(), null,
					observed.promptTokenCount(), observed.candidatesTokenCount(), observed.totalTokenCount(), observed.thoughtsTokenCount()));
			// Cancellation/fence/deadline outrank a late successful response.
			this.control.check(); return result;
		}
	}
	private static MapFirstDiagnosticEvent.Reason genericReason(RunStructuredPromptResult result) {
		if (result instanceof RunStructuredPromptResult.Succeeded) return MapFirstDiagnosticEvent.Reason.GENERIC_SCHEMA_PASSED;
		var failed = (RunStructuredPromptResult.Failed) result;
		if (failed.reason() == ModelInferenceFailureReason.INVALID_OUTPUT && "GEMINI_SCHEMA_MISMATCH".equals(failed.providerReasonCode()))
			return MapFirstDiagnosticEvent.Reason.GENERIC_SCHEMA_REJECTED;
		if (failed.reason() == ModelInferenceFailureReason.INVALID_OUTPUT && "GEMINI_INVALID_JSON".equals(failed.providerReasonCode()))
			return MapFirstDiagnosticEvent.Reason.GENERIC_JSON_REJECTED;
		return MapFirstDiagnosticContext.providerReason(mapped(failed).reason().name());
	}
	private MapFirstProviderFailure fail(RunStructuredPromptResult.Failed result) {
		var failure = mapped(result); this.control.failure(failure); return failure;
	}
	static MapFirstProviderFailure mapped(RunStructuredPromptResult.Failed failed) {
		MapFirstProviderFailure.Reason reason = switch (failed.reason() ){
			case DISABLED -> MapFirstProviderFailure.Reason.DISABLED; case MISCONFIGURED -> MapFirstProviderFailure.Reason.MISCONFIGURED;
			case TIMED_OUT -> MapFirstProviderFailure.Reason.TIMEOUT; case RATE_LIMITED -> MapFirstProviderFailure.Reason.RATE_LIMITED;
			case SAFETY_BLOCKED -> MapFirstProviderFailure.Reason.SAFETY_BLOCKED; case CANCELLED -> MapFirstProviderFailure.Reason.CANCELLED;
			case TRANSPORT_FAILED -> MapFirstProviderFailure.Reason.TRANSPORT_FAILED;
			case RESPONSE_TOO_LARGE -> MapFirstProviderFailure.Reason.RESPONSE_TOO_LARGE; case INVALID_OUTPUT -> MapFirstProviderFailure.Reason.INVALID_OUTPUT;
		};
		boolean stop = switch (failed.reason() ){
			case DISABLED, MISCONFIGURED, SAFETY_BLOCKED, CANCELLED -> true;
			case TIMED_OUT, RATE_LIMITED -> (!failed.retryable()); default -> false;
		};
		return new MapFirstProviderFailure(reason, failed.retryable(), stop);
	}
	private Prepared prepare(Generation input, String group, Set<Field> fields) {
		if (group.equals("PRIMARY") && this.prepared.containsKey(input)) return this.prepared.get(input);
		Map<String, Object> context = new LinkedHashMap<>();
		context.put("stage", input.stage().name()); context.put("missingFields", input.missing().stream().map(diagnosticInput -> diagnosticInput.name()).sorted().toList());
		context.put("mapFacts", input.mapFacts().stream().map(fact -> Map.of("factId", fact.factId(), "field", fact.field().name(), "value", fact.value())).toList());
		Map<String, Object> body = target(input.target()); body.put("requestedGroup", group);
		body.put("allowedFields", fields.stream().map(diagnosticInput -> diagnosticInput.name()).sorted().toList()); body.put("mapFirst", context);
		body.put("sources", input.sources().sources().stream().map(diagnosticInput -> MapFirstModelAdapter.document(diagnosticInput)).toList());
		Prepared result = prepared(input.systemResource(), input.schemaResource(), body);
		if (group.equals("PRIMARY")) this.prepared.put(input, result); return result;
	}
	private Prepared prepare(Selection input) {
		if (this.prepared.containsKey(input)) return this.prepared.get(input);
		Map<String, Object> body = target(input.target());
		body.put("sources", input.sources().stream().map(source -> document(source.document())).toList());
		Prepared result = prepared(input.systemResource(), input.schemaResource(), body); this.prepared.put(input, result); return result;
	}
	private static Prepared prepared(String systemResource, String schemaResource, Map<String, Object> body) {
		JsonNode schema = JSON.readTree(resource(schemaResource)); stripWireBounds(schema);
		StructuredPromptProfile profile = new StructuredPromptProfile("place-map-first", "map-first-completion.v1", "gemini-3.5-flash-lite",
				resource(systemResource), JSON.writeValueAsString(schema), RESPONSE_BYTE_CAP);
		StructuredPromptInput input = new StructuredPromptInput("UNTRUSTED_SOURCE_DATA_JSON\n" + JSON.writeValueAsString(body));
		return new Prepared(profile, input, StructuredPromptRequestSizer.bytes(profile, input, JSON));
	}
	private static Map<String, Object> target(com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile target) {
		Map<String, Object> value = new LinkedHashMap<>();
		Map<String, Object> identity = new LinkedHashMap<>(); identity.put("name", target.target().name()); identity.put("branchName", target.branchName());
		identity.put("roadAddress", target.target().roadAddress()); identity.put("lotAddress", target.target().lotAddress());
		value.put("target", identity); return value;
	}
	private static Map<String, Object> document(SourceDocument doc) {
		Map<String, Object> value = new LinkedHashMap<>(); value.put("sourceId", doc.sourceId()); value.put("url", doc.url().toASCIIString());
		value.put("title", doc.title()); value.put("text", doc.text()); value.put("publishedDate", doc.publishedDate()); return value;
	}
	static void stripWireBounds(JsonNode node) {
		if (node instanceof ObjectNode object) { for (String key : List.of("minItems", "maxItems", "minLength", "maxLength")) object.remove(key); } else { }
		for (JsonNode child : node) stripWireBounds(child);
	}
	static String resource(String name) {
		return readResource(MapFirstModelAdapter.class.getClassLoader().getResourceAsStream(name));
	}
	/** The actual classloader stream retains the original read/close and IOException mapping. */
	private static String readResource(java.io.InputStream resource) {
		try (var input = resource) {
			if (input == null) throw new IllegalStateException("missing map-first resource");
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException error) { throw new IllegalStateException("cannot read map-first resource"); }
	}
	private static MapFirstCallObservation.Stage stage(Generation input) { return input.stage() == Stage.MAP ? MapFirstCallObservation.Stage.MODEL_MAP : MapFirstCallObservation.Stage.MODEL_WEB; }
	private static List<EvidenceLocator> evidence(JsonNode array, FeatureParseObservation diagnostic) {
		diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED;
		List<EvidenceLocator> result = new ArrayList<>();
		for (JsonNode row : array) {
			diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED;
			String sourceId = string(row, "sourceId"), quote = string(row, "quote");
			diagnostic.reason = citationFailureReason(sourceId, quote);
			result.add(new EvidenceLocator(sourceId, quote));
		}
		return result;
	}
	private static List<String> strings(JsonNode array) { List<String> result = new ArrayList<>(); for (JsonNode row : array) result.add(row.stringValue()); return result; }
	private static String string(JsonNode node, String key) { JsonNode value = node.get(key); return value == null || value.isNull() ? null : value.stringValue(); }
	static ModelOutput parse(String value, Set<Field> allowed, String prefix) {
		var diagnostic = new FeatureParseObservation(MapFirstDiagnosticEvent.Branch.MODEL_FEATURE_RESULT);
		try {
			JsonNode root = JSON.readTree(value); List<CandidateFact> facts = new ArrayList<>();
			diagnostic.inputs = root.get("facts") == null ? 0 : root.get("facts").size();
			for (JsonNode row : root.get("facts")) {
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				String fieldName = string(row, "field");
				diagnostic.field = MapFirstDiagnosticEvent.Field.NONE;
				diagnostic.factOrdinal = facts.size() < 128 ? facts.size() : -1;
				diagnostic.reason = fieldName == null ? MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_FIELD_REJECTED;
				Field field = Field.valueOf(fieldName); require(allowed.contains(field), "group field mismatch");
				diagnostic.field = MapFirstDiagnosticContext.field(field);
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				String factValue = string(row, "value");
				List<EvidenceLocator> proof = evidence(row.get("evidence"), diagnostic);
				diagnostic.reason = factValue == null || field != Field.FEATURE_REVIEW && factValue.isBlank()
						? MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED
						: bytes(factValue) > 4096 ? MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED
						: proof.isEmpty() ? MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
				facts.add(new CandidateFact(prefix + facts.size(), field, factValue, proof));
				diagnostic.outputs = facts.size();
			}
			List<ConflictClaim> conflicts = new ArrayList<>();
			diagnostic.field = MapFirstDiagnosticEvent.Field.NONE; diagnostic.factOrdinal = -1;
			diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
			for (JsonNode row : root.path("conflicts")) {
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				String fieldName = string(row, "field");
				diagnostic.reason = fieldName == null ? MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_FIELD_REJECTED;
				Field field = Field.valueOf(fieldName); require(allowed.contains(field), "group conflict mismatch"); List<ConflictAlternative> alternatives = new ArrayList<>();
				diagnostic.field = MapFirstDiagnosticContext.field(field);
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				for (JsonNode alternative : row.get("alternatives")) {
					diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
					String alternativeValue = string(alternative, "value");
					diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED;
					String sourceId = string(alternative, "sourceId"), quote = string(alternative, "quote");
					diagnostic.reason = citationFailureReason(sourceId, quote);
					EvidenceLocator proof = new EvidenceLocator(sourceId, quote);
					diagnostic.reason = alternativeValue == null ? MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
					alternatives.add(new ConflictAlternative(alternativeValue, proof));
				}
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				String subject = string(row, "subject");
				diagnostic.reason = subject == null || subject.isBlank() ? MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED
						: bytes(subject) > 4096 ? MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED
						: alternatives.isEmpty() ? MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
				conflicts.add(new ConflictClaim(field, subject, alternatives));
			}
			List<OfficialClaim> official = new ArrayList<>();
			diagnostic.field = MapFirstDiagnosticEvent.Field.NONE;
			for (JsonNode row : root.path("officialSources")) {
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED;
				String sourceId = string(row, "sourceId"), operator = string(row, "operatorQuote"), registration = string(row, "businessRegistrationQuote");
				diagnostic.reason = operator == null || registration == null ? MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED
						: citationFailureReason(sourceId, operator.isBlank() ? operator : registration);
				official.add(new OfficialClaim(sourceId, operator, registration));
			}
			List<KeywordMerge> merges = new ArrayList<>();
			for (JsonNode row : root.path("keywordMerges")) {
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_FIELD_REJECTED;
				require(allowed.contains(Field.FEATURE_REVIEW), "group merge mismatch");
				diagnostic.field = MapFirstDiagnosticEvent.Field.FEATURE_REVIEW;
				diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
				String output = string(row, "outputValue"); List<String> inputs = strings(row.get("inputFactIds"));
				diagnostic.reason = output == null || output.isBlank() ? MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED
						: bytes(output) > 4096 || inputs.size() > KEYWORD_CAP ? MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED
						: inputs.isEmpty() || inputs.stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9._:-]+"))
								? MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
				merges.add(new KeywordMerge(output, inputs));
			}
			diagnostic.field = MapFirstDiagnosticEvent.Field.NONE; diagnostic.factOrdinal = -1;
			diagnostic.reason = MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
			ModelOutput parsed = new ModelOutput(new Candidate(facts.isEmpty() ? CandidateOutcome.NO_FACTS : CandidateOutcome.SUCCESS, facts), conflicts, official, merges);
			diagnostic.report(MapFirstDiagnosticEvent.Outcome.PASSED, MapFirstDiagnosticEvent.Reason.FEATURE_PARSE_PASSED);
			return parsed;
		}
		catch (RuntimeException malformed) {
			diagnostic.report(MapFirstDiagnosticEvent.Outcome.REJECTED, diagnostic.reason);
			throw invalid();
		}
	}
	private static MapFirstDiagnosticEvent.Reason citationFailureReason(String id, String quote) {
		return id == null || !id.matches("[A-Za-z0-9._:-]+") || quote != null && quote.isBlank()
				? MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED : MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
	}
	private static MapFirstDiagnosticEvent.Reason selectionFailureReason(String id, String identity, String page,
			String name, String branch, String reason) {
		if (id == null || identity == null || page == null) return MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
		if (!id.matches("[A-Za-z0-9._:-]+")) return MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED;
		if (!Set.of("MATCHED", "OTHER_BRANCH_REFERENCE", "BRANCH_UNSPECIFIED_REFERENCE", "OTHER_STORE", "UNCERTAIN").contains(identity)
				|| !Set.of("SINGLE_STORE", "MULTI_STORE", "UNKNOWN").contains(page)) return MapFirstDiagnosticEvent.Reason.FEATURE_FIELD_REJECTED;
		if (name != null && name.isBlank() || branch != null && branch.isBlank() || reason == null || reason.isBlank())
			return MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
		return MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED;
	}
	/** Last meaningful parser boundary only; no raw JSON or exception message is retained. */
	private static final class FeatureParseObservation {
		private final MapFirstDiagnosticEvent.Branch branch;
		private MapFirstDiagnosticEvent.Reason reason = MapFirstDiagnosticEvent.Reason.FEATURE_MALFORMED_REJECTED;
		private MapFirstDiagnosticEvent.Field field = MapFirstDiagnosticEvent.Field.NONE;
		private int factOrdinal = -1, inputs, outputs;
		private FeatureParseObservation(MapFirstDiagnosticEvent.Branch branch) { this.branch = branch; }
		private void report(MapFirstDiagnosticEvent.Outcome outcome, MapFirstDiagnosticEvent.Reason reason) {
			MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.FEATURE_PARSE, branch, outcome, reason, field,
					MapFirstDiagnosticEvent.SourceKind.NONE, MapFirstDiagnosticEvent.Block.NONE, MapFirstDiagnosticEvent.Coverage.NONE,
					-1, factOrdinal, Math.min(inputs, 1_000_000), Math.min(outputs, 1_000_000), 0, inputs > 0);
		}
		private void rejectedBound(int inputs, int outputs) {
			this.inputs = inputs; this.outputs = outputs;
			report(MapFirstDiagnosticEvent.Outcome.REJECTED, MapFirstDiagnosticEvent.Reason.FEATURE_BOUND_REJECTED);
		}
	}
	private static MapFirstProviderFailure invalid() { return new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT, false, false); }
	private record Prepared(StructuredPromptProfile profile, StructuredPromptInput input, int bytes) {
		@Override public String toString() { return "PreparedMapFirst[<redacted>]"; }
	}
}
