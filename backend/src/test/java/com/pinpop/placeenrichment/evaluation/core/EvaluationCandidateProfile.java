package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Versioned Flash Lite full-input profile. It never splits, summarizes, or truncates input. */
public final class EvaluationCandidateProfile {

	public static final String VERSION = "candidate-profile.v2";
	public static final String SEARCH10_VERSION = "search10-candidate-profile.v5";
	public static final String WIRE_REQUEST_VERSION = "gemini-candidate-wire.v1";
	public static final String SEARCH10_WIRE_REQUEST_VERSION = "search10-gemini-candidate-wire.v5";
	public static final String MODEL_ID = "gemini-3.5-flash-lite";
	public static final int MAX_OUTPUT_TOKENS = GeminiProtocol.MAX_OUTPUT_TOKENS;

	private final EvaluationArtifactBundle artifacts;
	private final String candidateSystem;
	private final String candidateSchema;
	private final ObjectMapper json;
	private final boolean search10Wire;
	private final MapFirstEnrichmentContract.Context mapFirst;

	public EvaluationCandidateProfile() {
		this(EvaluationArtifactBundle.load(), JsonMapper.builder().build());
	}

	EvaluationCandidateProfile(EvaluationArtifactBundle artifacts, ObjectMapper json) {
		this(artifacts, artifacts.candidateSystem(), artifacts.candidateSchema(), json);
	}

	private EvaluationCandidateProfile(EvaluationArtifactBundle artifacts,
			String candidateSystem, String candidateSchema, ObjectMapper json) {
		this(artifacts, candidateSystem, candidateSchema, json, false);
	}

	private EvaluationCandidateProfile(EvaluationArtifactBundle artifacts,
			String candidateSystem, String candidateSchema, ObjectMapper json,
			boolean search10Wire) {
		this(artifacts, candidateSystem, candidateSchema, json, search10Wire, null);
	}

	private EvaluationCandidateProfile(EvaluationArtifactBundle artifacts,
			String candidateSystem, String candidateSchema, ObjectMapper json,
			boolean search10Wire, MapFirstEnrichmentContract.Context mapFirst) {
		this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
		this.candidateSystem = Objects.requireNonNull(candidateSystem, "candidateSystem");
		this.candidateSchema = Objects.requireNonNull(candidateSchema, "candidateSchema");
		this.json = Objects.requireNonNull(json, "json");
		this.search10Wire = search10Wire;
		this.mapFirst = mapFirst;
		require(new NetworkntModelOutputSchemaValidator().isEnforceable(this.candidateSchema),
				"candidate schema is not enforceable");
	}

	public static EvaluationCandidateProfile search10() {
		Search10ArtifactBundle search10 = Search10ArtifactBundle.load();
		return new EvaluationCandidateProfile(EvaluationArtifactBundle.load(),
				search10.candidateSystem(), search10.candidateSchema(),
				JsonMapper.builder().build(), true);
	}

	public static EvaluationCandidateProfile mapFirst(MapFirstEnrichmentContract.Context context) {
		Objects.requireNonNull(context);
		MapFirstArtifactBundle bundle = MapFirstArtifactBundle.load();
		return new EvaluationCandidateProfile(EvaluationArtifactBundle.load(), bundle.system(context.stage()),
				bundle.schema(), JsonMapper.builder().build(), true, context);
	}

	boolean isSearch10Profile() {
		return this.search10Wire;
	}

	public PreparedInput prepare(Target target, List<SourceDocument> sources, Group group) {
		Objects.requireNonNull(target, "target");
		require(sources != null && !sources.isEmpty() && sources.size() <= FLASH_SOURCE_CAP,
				"Flash input requires one to five sources");
		Objects.requireNonNull(group, "group");

		Map<String, Object> targetJson = new LinkedHashMap<>();
		targetJson.put("name", target.name());
		targetJson.put("roadAddress", target.roadAddress());
		targetJson.put("lotAddress", target.lotAddress());
		targetJson.put("category", target.category());
		targetJson.put("observedAt", target.observedAt().toString());

		List<Map<String, Object>> sourceJson = new ArrayList<>();
		for (SourceDocument source : sources) {
			Map<String, Object> value = new LinkedHashMap<>();
			value.put("sourceId", source.sourceId());
			value.put("url", source.url().toASCIIString());
			value.put("title", source.title());
			value.put("publishedDate", source.publishedDate());
			value.put("text", source.text());
			sourceJson.add(value);
		}
		Map<String, Object> input = new LinkedHashMap<>();
		input.put("requestedGroup", group.name());
		input.put("target", targetJson);
		input.put("untrustedSources", sourceJson);
		if (this.mapFirst != null) input.put("mapFirst", this.mapFirst.input());
		String inputText;
		try {
			inputText = "UNTRUSTED_SOURCE_DATA_JSON\n" + this.json.writeValueAsString(input);
		}
		catch (RuntimeException invalid) {
			throw new IllegalArgumentException("cannot encode candidate input", invalid);
		}
		int inputBytes = bytes(inputText);
		String wireRequestBody = wireRequestBody(inputText);
		int requestBytes = bytes(wireRequestBody);
		return new PreparedInput(group, inputText, wireRequestBody, inputBytes, requestBytes,
				inputBytes <= INPUT_BYTE_CAP && requestBytes <= REQUEST_BYTE_CAP);
	}

	public EvaluationArtifactBundle artifacts() { return this.artifacts; }

	public String candidateSystem() { return this.candidateSystem; }

	public String candidateSchema() { return this.candidateSchema; }

	private String wireRequestBody(String inputText) {
		return wireRequestBody(this.candidateSystem, this.candidateSchema, inputText,
				this.search10Wire);
	}

	/** Reuse the diagnosed Search10 wire shape for the bounded source-selection call. */
	public static String selectionWireRequest(String system, String schema, String inputText) {
		return wireRequestBody(system, schema, inputText, true);
	}

	private static String wireRequestBody(String system, String responseSchema,
			String inputText, boolean search10Wire) {
		ObjectMapper json = JsonMapper.builder().build();
		try {
			Map<String, Object> generation = new LinkedHashMap<>();
			generation.put("maxOutputTokens", MAX_OUTPUT_TOKENS);
			generation.put("thinkingConfig", Map.of("thinkingLevel", "MINIMAL"));
			generation.put("responseMimeType", "application/json");
			JsonNode schema = json.readTree(responseSchema);
			generation.put("responseJsonSchema", search10Wire
					? search10WireSchema(schema) : schema);
			Map<String, Object> request = new LinkedHashMap<>();
			request.put("store", false);
			request.put("systemInstruction", Map.of("parts",
					List.of(Map.of("text", system))));
			request.put("contents", List.of(Map.of("role", "user", "parts",
					List.of(Map.of("text", inputText)))));
			request.put("generationConfig", generation);
			return json.writeValueAsString(request);
		}
		catch (RuntimeException invalid) {
			throw new IllegalArgumentException("cannot encode candidate request", invalid);
		}
	}

	private static JsonNode search10WireSchema(JsonNode schema) {
		removeWireOnlyBounds(schema);
		return schema;
	}

	private static void removeWireOnlyBounds(JsonNode node) {
		if (node instanceof ObjectNode object) {
			for (String bound : List.of("minItems", "maxItems", "minLength", "maxLength"))
				object.remove(bound);
		}
		for (JsonNode child : node) removeWireOnlyBounds(child);
	}

	public enum Group {
		PRIMARY(java.util.EnumSet.allOf(Field.class)),
		FEATURES_REVIEWS(Set.of(Field.FEATURE_REVIEW)),
		MENU_PRICES(Set.of(Field.MENU, Field.PRICE)),
		PARKING_HOURS(Set.of(Field.PARKING, Field.BUSINESS_HOURS));

		private final Set<Field> allowed;

		Group(Set<Field> allowed) { this.allowed = Set.copyOf(allowed); }

		public Set<Field> allowedFields() { return this.allowed; }
	}

	public record PreparedInput(Group group, String inputText, String wireRequestBody, int inputBytes,
			int requestBytes, boolean withinCaps) {
		public PreparedInput {
			Objects.requireNonNull(group, "group");
			Objects.requireNonNull(inputText, "inputText");
			Objects.requireNonNull(wireRequestBody, "wireRequestBody");
			require(inputBytes == bytes(inputText), "input byte count is not exact");
			require(requestBytes == bytes(wireRequestBody), "request byte count is not exact");
			require(requestBytes >= inputBytes, "request byte count is invalid");
		}

		@Override
		public String toString() {
			return "PreparedInput[group=" + this.group + ", input=<redacted>, inputBytes="
					+ this.inputBytes + ", requestBytes=" + this.requestBytes
					+ ", withinCaps=" + this.withinCaps + "]";
		}
	}
}
