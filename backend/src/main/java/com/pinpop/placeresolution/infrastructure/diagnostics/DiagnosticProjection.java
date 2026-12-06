package com.pinpop.placeresolution.infrastructure.diagnostics;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import java.util.regex.Pattern;

import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Omission;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Loss-aware projection of known extraction fields; never falls back to raw text. */
final class DiagnosticProjection {
	static final int INPUT_CAP = 131_072;
	static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
					.maxStringLength(INPUT_CAP).maxDocumentLength(INPUT_CAP).build()).build())
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
	private static final Pattern SENSITIVE = Pattern.compile(
			"(?is)-----BEGIN [^-]*(?:PRIVATE KEY|CERTIFICATE)-----.*?-----END [^-]+-----"
			+ "|\\bBearer\\s+[^\\s,;]+|\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"
			+ "|(?:https?://|www\\.)[^\\s<>]+|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"
			+ "|(?<![\\w@])@[A-Za-z0-9_.]+|(?<![0-9])(?:0(?:1[016789]|2|[3-6][1-5]|50[0-9]?|70)|\\+82[- .]?(?:0)?(?:1[016789]|2|[3-6][1-5]|50[0-9]?|70))[- .]?[0-9]{3,4}[- .]?[0-9]{4}(?![0-9])"
			+ "|\\b(?:sk-|AIza|ghp_|github_pat_|AKIA)[A-Za-z0-9_/-]{12,}"
			+ "|(?i:(?:token|password|secret|authorization|cookie|session|proof|credential)\\s*[:=]\\s*)[^\\s,;]+"
			+ "|(?<![A-Za-z0-9])[A-Za-z0-9_+/=-]{48,}(?![A-Za-z0-9])");

	static String sanitizeContentText(String text) { return SENSITIVE.matcher(text).replaceAll("[REDACTED]"); }

	record Projection(JsonNode value, int redacted, int omitted, Omission omission) {
		String state() { return value == null ? "OMITTED" : omitted > 0 ? "PARTIAL" : redacted > 0 ? "REDACTED" : "COMPLETE"; }
	}

	static Projection parse(String text) {
		return parse(text, "gemini-place-collection-context-v3");
	}

	static Projection parse(String text, String profile) {
		if (text == null) return new Projection(null, 0, 0, Omission.NO_MODEL_OUTPUT);
		if (text.getBytes(StandardCharsets.UTF_8).length > INPUT_CAP)
			return new Projection(null, 0, 1, Omission.SIZE_LIMIT);
		try {
			JsonNode node = JSON.readTree(text);
			if (node == null || !node.isObject()) return new Projection(null, 0, 1, Omission.MALFORMED_JSON);
			return project(node, modelRule(profile));
		}
		catch (tools.jackson.core.exc.StreamConstraintsException ignored) {
			return new Projection(null, 0, 1, Omission.DEPTH_LIMIT);
		}
		catch (tools.jackson.core.exc.StreamReadException failure) {
			// Classify locally; parser diagnostics (which can contain values) never leave this method.
			String message = failure.getOriginalMessage();
			return new Projection(null, 0, 1, message != null && message.startsWith("Duplicate")
					? Omission.DUPLICATE_KEY : Omission.MALFORMED_JSON);
		}
		catch (RuntimeException ignored) {
			return new Projection(null, 0, 1, ignored.getMessage() != null && ignored.getMessage().startsWith("Duplicate")
					? Omission.DUPLICATE_KEY : Omission.MALFORMED_JSON);
		}
	}

	static Projection project(JsonNode node) {
		return project(node, recordRule(SourceContextSnapshot.class));
	}

	private static Projection project(JsonNode node, Rule rule) {
		int[] counts = new int[2];
		try {
			JsonNode safe = copy(node, rule, 0, counts);
			return new Projection(safe, counts[0], counts[1], counts[1] > 0 ? Omission.UNKNOWN_FIELDS : null);
		}
		catch (RuntimeException ignored) {
			return new Projection(null, 0, 1, Omission.REDACTION_FAILED);
		}
	}

	/** Rules follow the model schema or the actual quote-free snapshot records, never global key names. */
	private record Rule(String type, boolean nullable, Map<String, Rule> fields, Rule item, int cap) { }

	private static Rule modelRule(String profile) {
		String version = switch (profile) {
			case "gemini-place-collection-context-v2" -> "v2";
			case "gemini-place-collection-context-v3" -> "v3";
			default -> throw new IllegalArgumentException();
		};
		try (var input = DiagnosticProjection.class.getResourceAsStream(
				"/place-resolution/context/gemini-place-collection-context-" + version + "-schema.json")) {
			if (input == null) throw new IllegalStateException();
			JsonNode schema = JSON.readTree(input);
			return schemaRule(schema, schema);
		}
		catch (java.io.IOException failure) { throw new IllegalStateException(); }
	}

	private static Rule schemaRule(JsonNode node, JsonNode root) {
		if (node.has("$ref")) return schemaRule(root.at(node.path("$ref").stringValue().substring(1)), root);
		JsonNode typeNode = node.path("type");
		String type = typeNode.isString() ? typeNode.stringValue() : typeNode.isArray() ? typeNode.get(0).stringValue() : "string";
		boolean nullable = typeNode.isArray() && typeNode.toString().contains("null");
		Map<String, Rule> fields = new LinkedHashMap<>();
		for (var field : node.path("properties").properties()) fields.put(field.getKey(), schemaRule(field.getValue(), root));
		return new Rule(type, nullable, Map.copyOf(fields), "array".equals(type) ? schemaRule(node.path("items"), root) : null,
				node.has("maxItems") ? node.path("maxItems").intValue() : 100);
	}

	private static Rule recordRule(java.lang.reflect.Type type) {
		if (type instanceof java.lang.reflect.ParameterizedType generic && generic.getRawType() == List.class)
			return new Rule("array", false, Map.of(), recordRule(generic.getActualTypeArguments()[0]), 100);
		Class<?> target = (Class<?>) type;
		String scalar = target == boolean.class || target == Boolean.class ? "boolean"
				: target == int.class || target == Integer.class ? "integer" : "string";
		if (!target.isRecord()) return new Rule(scalar, !target.isPrimitive(), Map.of(), null, 0);
		Map<String, Rule> fields = new LinkedHashMap<>();
		for (var component : target.getRecordComponents()) fields.put(component.getName(), recordRule(component.getGenericType()));
		return new Rule("object", true, Map.copyOf(fields), null, 0);
	}

	private static JsonNode copy(JsonNode node, Rule rule, int depth, int[] counts) {
		if (depth > 32 || node == null || !matches(node, rule)) { counts[1]++; return null; }
		if (node.isNull()) return node;
		if (node.isObject()) {
			ObjectNode result = JSON.createObjectNode();
			for (var field : node.properties()) {
				Rule child = rule.fields().get(field.getKey());
				if (child == null) { counts[1]++; continue; }
				JsonNode safe = copy(field.getValue(), child, depth + 1, counts);
				if (safe != null) result.set(field.getKey(), safe);
			}
			for (String required : rule.fields().keySet()) if (!node.has(required)) counts[1]++;
			return result;
		}
		if (node.isArray()) {
			if (node.size() > rule.cap()) { counts[1] += node.size(); return null; }
			ArrayNode result = JSON.createArrayNode();
			for (JsonNode value : node) {
				JsonNode safe = copy(value, rule.item(), depth + 1, counts);
				if (safe != null) result.add(safe);
			}
			return result;
		}
		if (node.isString()) {
			String value = node.stringValue();
			String safe = SENSITIVE.matcher(value).replaceAll("[REDACTED]");
			if (!safe.equals(value)) counts[0]++;
			return JSON.getNodeFactory().stringNode(safe);
		}
		return node;
	}

	private static boolean matches(JsonNode value, Rule rule) {
		if (value.isNull()) return rule.nullable();
		return switch (rule.type()) {
			case "object" -> value.isObject(); case "array" -> value.isArray();
			case "integer" -> value.isIntegralNumber(); case "boolean" -> value.isBoolean();
			case "string" -> value.isString(); default -> false;
		};
	}
}
