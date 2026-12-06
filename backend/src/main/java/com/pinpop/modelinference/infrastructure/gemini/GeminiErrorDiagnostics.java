package com.pinpop.modelinference.infrastructure.gemini;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.JsonParser;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Closed, bounded projections of provider error text and request shape for opt-in logs. */
final class GeminiErrorDiagnostics {

	private static final int BODY_CAP = 32_768;
	private static final int TEXT_CAP = 4_096;
	private static final int SHAPE_NODE_CAP = 4_096;
	private static final ObjectMapper ERROR_JSON = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8)
					.maxStringLength(TEXT_CAP).maxDocumentLength(BODY_CAP).build()).build()).build();
	private static final ObjectMapper SCHEMA_JSON = JsonMapper.builder().build();
	private static final Pattern FIELD_PATH = Pattern.compile(
			"(?i)\\b(?:at|field|path)\\s*[:=]?\\s*['\"]([a-z_][a-z_0-9]*(?:\\[[0-9]+\\])?(?:\\.[a-z_][a-z_0-9]*(?:\\[[0-9]+\\])?)*)['\"]");

	private GeminiErrorDiagnostics() { }

	enum ProviderStatus { INVALID_ARGUMENT, FAILED_PRECONDITION, UNAUTHENTICATED,
		PERMISSION_DENIED, NOT_FOUND, RESOURCE_EXHAUSTED, UNAVAILABLE, INTERNAL, UNKNOWN }
	enum FieldCategory { RESPONSE_JSON_SCHEMA, THINKING_CONFIG, MAX_OUTPUT_TOKENS,
		CONTENTS, SYSTEM_INSTRUCTION, MODEL, STORE, UNKNOWN }
	enum Disposition { CLASSIFIED, UNRECOGNIZED, EMPTY, INVALID_JSON, LIMIT_EXCEEDED }
	record ErrorClassification(ProviderStatus status, FieldCategory field, Disposition disposition) {
		static ErrorClassification of(Disposition disposition) {
			return new ErrorClassification(ProviderStatus.UNKNOWN, FieldCategory.UNKNOWN, disposition);
		}
	}
	record RequestShape(int inputTextUtf8Bytes, int systemInstructionUtf8Bytes,
			int schemaSourceUtf8Bytes, int schemaPropertyCount, int schemaRefCount,
			int schemaMaxDepth, boolean shapeCountsSaturated) { }

    private static final Pattern RETRY_DELAY = Pattern.compile("([0-9]{1,5})(?:\\.([0-9]{1,9}))?s");

    enum QuotaKind { REQUESTS, TOKENS, UNKNOWN }
    record RateLimit(ProviderStatus status, QuotaKind quota, Integer retryAfterSeconds) {}

    static Integer boundedSeconds(List<String> values) {
        if (values.size() != 1 || !values.getFirst().matches("[0-9]{1,5}")) return null;
        int value = Integer.parseInt(values.getFirst());
        return value <= 86_400 ? value : null;
    }

    static RateLimit rateLimit(byte[] body, Integer headerSeconds) {
        if (body.length == 0 || body.length > BODY_CAP)
            return new RateLimit(ProviderStatus.UNKNOWN, QuotaKind.UNKNOWN, headerSeconds);
        try {
            JsonNode root;
            try (JsonParser parser = ERROR_JSON.tokenStreamFactory().createParser(body)) {
                root = ERROR_JSON.readTree(parser);
                if (parser.nextToken() != null) root = null;
            }
            if (root == null || !withinTreeBounds(root, 1))
                return new RateLimit(ProviderStatus.UNKNOWN, QuotaKind.UNKNOWN, headerSeconds);
            JsonNode error = root.path("error");
            JsonNode code = error.path("code");
            if (!code.isIntegralNumber() || !code.canConvertToInt() || code.intValue() != 429
                    || !error.path("status").isString()
                    || !"RESOURCE_EXHAUSTED".equals(error.path("status").stringValue()))
                return new RateLimit(ProviderStatus.UNKNOWN, QuotaKind.UNKNOWN, headerSeconds);
            Set<QuotaKind> observed = new HashSet<>();
            Set<Integer> retry = new HashSet<>();
            for (JsonNode detail : error.path("details")) {
                if (!detail.path("@type").isString()) continue;
                switch (detail.path("@type").stringValue()) {
                    case "type.googleapis.com/google.rpc.QuotaFailure" -> {
                        for (JsonNode violation : detail.path("violations")) {
                            var metric = violation.path("quotaMetric");
                            if (!metric.isString()) continue;
                            String name = metric.stringValue();
                            if (name.equals("generativelanguage.googleapis.com/generate_content_free_tier_requests")
                                    || name.equals("generativelanguage.googleapis.com/generate_content_paid_tier_requests"))
                                observed.add(QuotaKind.REQUESTS);
                            if (name.equals("generativelanguage.googleapis.com/generate_content_free_tier_input_token_count")
                                    || name.equals("generativelanguage.googleapis.com/generate_content_paid_tier_input_token_count"))
                                observed.add(QuotaKind.TOKENS);
                        }
                    }
                    case "type.googleapis.com/google.rpc.RetryInfo" -> {
                        var delay = detail.path("retryDelay");
                        if (!delay.isString()) continue;
                        Matcher parsed = RETRY_DELAY.matcher(delay.stringValue());
                        if (!parsed.matches()) continue;
                        int seconds = Integer.parseInt(parsed.group(1));
                        String fraction = parsed.group(2);
                        if (fraction != null && Integer.parseInt(fraction) > 0) seconds++;
                        if (seconds <= 86_400) retry.add(seconds);
                    }
                    default -> { }
                }
            }
            return new RateLimit(ProviderStatus.RESOURCE_EXHAUSTED,
                    observed.size() == 1 ? observed.iterator().next() : QuotaKind.UNKNOWN,
                    headerSeconds != null ? headerSeconds : retry.size() == 1 ? retry.iterator().next() : null);
        } catch (RuntimeException ignored) {
            return new RateLimit(ProviderStatus.UNKNOWN, QuotaKind.UNKNOWN, headerSeconds);
        }
    }

	static ErrorClassification classify(byte[] body) {
		if (body.length == 0) return ErrorClassification.of(Disposition.EMPTY);
		if (body.length > BODY_CAP) return ErrorClassification.of(Disposition.LIMIT_EXCEEDED);
		try {
			String decoded = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(body)).toString();
			JsonNode root;
			try (JsonParser parser = ERROR_JSON.tokenStreamFactory()
					.createParser(decoded.getBytes(StandardCharsets.UTF_8))) {
				if (parser.nextToken() == null) return ErrorClassification.of(Disposition.EMPTY);
				root = ERROR_JSON.readTree(parser);
				if (parser.nextToken() != null) return ErrorClassification.of(Disposition.INVALID_JSON);
			}
			if (root == null || !root.isObject()) return ErrorClassification.of(Disposition.INVALID_JSON);
			if (!withinTreeBounds(root, 1)) return ErrorClassification.of(Disposition.LIMIT_EXCEEDED);
			JsonNode error = root.path("error");
			JsonNode code = error.path("code");
			JsonNode status = error.path("status");
			JsonNode message = error.path("message");
			if (!error.isObject() || !code.isIntegralNumber() || !code.canConvertToInt()
					|| !status.isString() || !message.isString()) {
				return ErrorClassification.of(Disposition.UNRECOGNIZED);
			}
			ProviderStatus providerStatus;
			try { providerStatus = ProviderStatus.valueOf(status.stringValue()); }
			catch (IllegalArgumentException ignored) { providerStatus = ProviderStatus.UNKNOWN; }
			if (providerStatus == ProviderStatus.UNKNOWN) return ErrorClassification.of(Disposition.UNRECOGNIZED);
			return new ErrorClassification(providerStatus, fieldCategory(message.stringValue()),
					Disposition.CLASSIFIED);
		}
		catch (CharacterCodingException ignored) {
			return ErrorClassification.of(Disposition.INVALID_JSON);
		}
		catch (tools.jackson.core.exc.StreamConstraintsException ignored) {
			return ErrorClassification.of(Disposition.LIMIT_EXCEEDED);
		}
		catch (RuntimeException ignored) {
			// Parser exception text can contain the provider body. It must never cross this boundary.
			return ErrorClassification.of(Disposition.INVALID_JSON);
		}
	}

	private static boolean withinTreeBounds(JsonNode node, int depth) {
		if (depth > 8) return false;
		if (node.isString()) return utf8(node.stringValue()) <= TEXT_CAP;
		if (node.isArray()) {
			if (node.size() > 16) return false;
			for (JsonNode child : node) if (!withinTreeBounds(child, depth + 1)) return false;
		}
		if (node.isObject()) {
			for (var field : node.properties()) {
				if (utf8(field.getKey()) > TEXT_CAP
						|| !withinTreeBounds(field.getValue(), depth + 1)) return false;
			}
		}
		return true;
	}

	private static FieldCategory fieldCategory(String message) {
		Matcher paths = FIELD_PATH.matcher(message);
		Set<FieldCategory> found = new HashSet<>();
		while (paths.find()) {
			FieldCategory category = categoryForPath(paths.group(1));
			if (category != FieldCategory.UNKNOWN) found.add(category);
		}
		return found.size() == 1 ? found.iterator().next() : FieldCategory.UNKNOWN;
	}

	private static FieldCategory categoryForPath(String path) {
		String normalized = path.replaceAll("\\[[0-9]+\\]", "").replace("_", "")
				.toLowerCase(java.util.Locale.ROOT);
		if (normalized.startsWith("generationconfig.")) normalized = normalized.substring(17);
		if (normalized.equals("responsejsonschema") || normalized.startsWith("responsejsonschema."))
			return FieldCategory.RESPONSE_JSON_SCHEMA;
		if (normalized.equals("thinkingconfig") || normalized.startsWith("thinkingconfig."))
			return FieldCategory.THINKING_CONFIG;
		if (normalized.equals("maxoutputtokens") || normalized.startsWith("maxoutputtokens."))
			return FieldCategory.MAX_OUTPUT_TOKENS;
		if (normalized.equals("contents") || normalized.startsWith("contents.")) return FieldCategory.CONTENTS;
		if (normalized.equals("systeminstruction") || normalized.startsWith("systeminstruction."))
			return FieldCategory.SYSTEM_INSTRUCTION;
		if (normalized.equals("model")) return FieldCategory.MODEL;
		if (normalized.equals("store")) return FieldCategory.STORE;
		return FieldCategory.UNKNOWN;
	}

	static RequestShape shape(ModelTransportRequest request) {
		int rawInputBytes = utf8(request.inputText());
		int rawSystemBytes = utf8(request.systemInstruction());
		int rawSchemaBytes = utf8(request.responseSchemaJson());
		int inputBytes = Math.min(2_097_152, rawInputBytes);
		int systemBytes = Math.min(2_097_152, rawSystemBytes);
		int schemaBytes = Math.min(2_097_152, rawSchemaBytes);
		try {
			JsonNode root = SCHEMA_JSON.readTree(request.responseSchemaJson());
			if (root == null) return new RequestShape(inputBytes, systemBytes, schemaBytes, 0, 0, 0, true);
			ArrayDeque<ShapeNode> pending = new ArrayDeque<>();
			pending.push(new ShapeNode(root, 0));
			int nodes = 0, properties = 0, refs = 0, maxDepth = 0;
			boolean saturated = rawInputBytes > 2_097_152 || rawSystemBytes > 2_097_152
					|| rawSchemaBytes > 2_097_152;
			while (!pending.isEmpty()) {
				ShapeNode current = pending.pop();
				if (++nodes > SHAPE_NODE_CAP || current.depth() > 32) {
					saturated = true;
					properties = 4_096;
					refs = 4_096;
					maxDepth = 32;
					break;
				}
				maxDepth = Math.max(maxDepth, current.depth());
				JsonNode node = current.node();
				if (node.isObject()) {
					JsonNode propertyMap = node.path("properties");
					if (propertyMap.isObject()) {
						if (propertyMap.size() > 4_096 - properties) saturated = true;
						properties = Math.min(4_096, properties + propertyMap.size());
					}
					if (node.path("$ref").isString()) {
						if (refs == 4_096) saturated = true;
						refs = Math.min(4_096, refs + 1);
					}
					for (var field : node.properties()) pending.push(new ShapeNode(field.getValue(), current.depth() + 1));
				}
				else if (node.isArray()) {
					for (JsonNode child : node) pending.push(new ShapeNode(child, current.depth() + 1));
				}
			}
			if (!pending.isEmpty()) saturated = true;
			return new RequestShape(inputBytes, systemBytes, schemaBytes, properties, refs,
					Math.min(32, maxDepth), saturated);
		}
		catch (RuntimeException ignored) {
			return new RequestShape(inputBytes, systemBytes, schemaBytes, 0, 0, 0, true);
		}
	}

	private record ShapeNode(JsonNode node, int depth) { }
	private static int utf8(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }
}
