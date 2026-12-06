package com.pinpop.modelinference.infrastructure.gemini;

import java.util.Base64;
import java.util.List;

import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransportFailureReason;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the provider envelope of one delivered Gemini response and extracts the model text and
 * reported token usage, or classifies why neither is available.
 *
 * <p>The envelope is all this class understands. It never parses the model text, so a response
 * that is structurally sound reaches the caller exactly as the model wrote it.
 *
 * <p>Two failures share the {@code GEMINI_UNEXPECTED_RESPONSE} code but not their reason: an
 * envelope whose shape is wrong is {@code INVALID_OUTPUT}, while a completion the provider ended
 * in a state this adapter cannot interpret is {@code TRANSPORT_FAILED}. Consumers rely on that
 * split to keep their own two distinct statuses for the same diagnostic code.
 */
final class GeminiResponseEnvelope {

	private static final List<String> SAFETY_REASONS =
			List.of("SAFETY", "PROHIBITED_CONTENT", "RECITATION");

	private GeminiResponseEnvelope() {
	}

	/** Internal only: never added to the public model result or provider response. */
	enum DiagnosticCategory {
		NONE, ENVELOPE_INVALID_JSON, CANDIDATES_MISSING_OR_WRONG_TYPE,
		CANDIDATE_COUNT_INVALID, CANDIDATE_SHAPE_INVALID,
		FINISH_REASON_MISSING_OR_WRONG_TYPE, FINISH_SAFETY, FINISH_BLOCKLIST,
		FINISH_SPII, FINISH_OUTPUT_LIMIT, FINISH_OTHER, PART_COUNT_OR_SHAPE_INVALID,
		TEXT_MISSING_OR_WRONG_TYPE, PART_UNKNOWN_FIELD, THOUGHT_FLAG_INVALID,
		THOUGHT_SIGNATURE_INVALID, TEXT_BLANK
	}

	record Diagnosed(ModelTransportResult result, DiagnosticCategory category) { }

	static ModelTransportResult parse(byte[] responseBody, ObjectMapper objectMapper) {
		return diagnose(responseBody, objectMapper).result();
	}

	static Diagnosed diagnose(byte[] responseBody, ObjectMapper objectMapper) {
		JsonNode root = GeminiJsonDocuments.parseSingle(objectMapper, responseBody);
		if (root == null || !root.isObject()) {
			return new Diagnosed(invalidOutput("GEMINI_INVALID_JSON", ModelTokenUsage.absent()),
					DiagnosticCategory.ENVELOPE_INVALID_JSON);
		}
		ModelTokenUsage usage = tokenUsage(root.path("usageMetadata"));
		JsonNode candidates = root.get("candidates");
		if (candidates == null || !candidates.isArray()) {
			return isSafetyReason(root.path("promptFeedback").path("blockReason"))
					? new Diagnosed(safetyBlocked(usage), DiagnosticCategory.FINISH_SAFETY)
					: invalidShape(usage, DiagnosticCategory.CANDIDATES_MISSING_OR_WRONG_TYPE);
		}
		if (candidates.size() != 1) {
			return candidates.isEmpty()
					&& isSafetyReason(root.path("promptFeedback").path("blockReason"))
							? new Diagnosed(safetyBlocked(usage), DiagnosticCategory.FINISH_SAFETY)
							: invalidShape(usage, DiagnosticCategory.CANDIDATE_COUNT_INVALID);
		}
		JsonNode candidate = candidates.get(0);
		if (!candidate.isObject()) {
			return invalidShape(usage, DiagnosticCategory.CANDIDATE_SHAPE_INVALID);
		}
		JsonNode finishReason = candidate.get("finishReason");
		if (finishReason == null || !finishReason.isString()) {
			return new Diagnosed(uninterpretable(usage),
					DiagnosticCategory.FINISH_REASON_MISSING_OR_WRONG_TYPE);
		}
		String finish = finishReason.stringValue();
		if (SAFETY_REASONS.contains(finish)) {
			return new Diagnosed(safetyBlocked(usage), DiagnosticCategory.FINISH_SAFETY);
		}
		if ("MAX_TOKENS".equals(finish)) {
			return new Diagnosed(invalidOutput("GEMINI_OUTPUT_LIMIT", usage),
					DiagnosticCategory.FINISH_OUTPUT_LIMIT);
		}
		if (!"STOP".equals(finish)) {
			DiagnosticCategory category = switch (finish) {
				case "BLOCKLIST" -> DiagnosticCategory.FINISH_BLOCKLIST;
				case "SPII" -> DiagnosticCategory.FINISH_SPII;
				default -> DiagnosticCategory.FINISH_OTHER;
			};
			return new Diagnosed(uninterpretable(usage), category);
		}
		JsonNode parts = candidate.path("content").path("parts");
		if (!parts.isArray() || parts.size() != 1 || !parts.get(0).isObject()) {
			return invalidShape(usage, DiagnosticCategory.PART_COUNT_OR_SHAPE_INVALID);
		}
		JsonNode part = parts.get(0);
		JsonNode text = part.get("text");
		if (text == null || !text.isString()) {
			return invalidShape(usage, DiagnosticCategory.TEXT_MISSING_OR_WRONG_TYPE);
		}
		DiagnosticCategory partCategory = partCategory(part);
		if (partCategory != DiagnosticCategory.NONE) {
			return invalidShape(usage, partCategory);
		}
		if (text.stringValue().isBlank()) {
			return new Diagnosed(invalidOutput("GEMINI_INVALID_JSON", usage),
					DiagnosticCategory.TEXT_BLANK);
		}
		return new Diagnosed(new ModelTransportResult.Succeeded(text.stringValue(), usage),
				DiagnosticCategory.NONE);
	}

	private static Diagnosed invalidShape(ModelTokenUsage usage, DiagnosticCategory category) {
		return new Diagnosed(invalidOutput("GEMINI_UNEXPECTED_RESPONSE", usage), category);
	}

	/** Preserve the existing accepted part shape and validation precedence. */
	private static DiagnosticCategory partCategory(JsonNode part) {
		int allowedFieldCount = 1;
		JsonNode thoughtSignature = part.get("thoughtSignature");
		if (thoughtSignature != null) {
			if (!isThoughtSignature(thoughtSignature)) {
				return DiagnosticCategory.THOUGHT_SIGNATURE_INVALID;
			}
			allowedFieldCount++;
		}
		JsonNode thought = part.get("thought");
		if (thought != null) {
			if (!thought.isBoolean() || thought.booleanValue()) {
				return DiagnosticCategory.THOUGHT_FLAG_INVALID;
			}
			allowedFieldCount++;
		}
		return part.size() == allowedFieldCount
				? DiagnosticCategory.NONE : DiagnosticCategory.PART_UNKNOWN_FIELD;
	}

	private static boolean isThoughtSignature(JsonNode node) {
		if (!node.isString() || node.stringValue().isEmpty()) {
			return false;
		}
		return canDecode(Base64.getDecoder(), node.stringValue())
				|| canDecode(Base64.getUrlDecoder(), node.stringValue());
	}

	private static boolean canDecode(Base64.Decoder decoder, String value) {
		try {
			decoder.decode(value);
			return true;
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	private static boolean isSafetyReason(JsonNode node) {
		return node != null && node.isString() && SAFETY_REASONS.contains(node.stringValue());
	}

	private static ModelTokenUsage tokenUsage(JsonNode node) {
		if (node == null || !node.isObject()) {
			return ModelTokenUsage.absent();
		}
		return new ModelTokenUsage(
				nonNegativeLong(node.get("promptTokenCount")),
				nonNegativeLong(node.get("candidatesTokenCount")),
				nonNegativeLong(node.get("totalTokenCount")),
				nonNegativeLong(node.get("thoughtsTokenCount")),
				nonNegativeLong(node.get("cachedContentTokenCount")));
	}

	private static Long nonNegativeLong(JsonNode node) {
		if (node == null || !node.isIntegralNumber() || !node.canConvertToLong()) {
			return null;
		}
		long value = node.longValue();
		return value < 0 ? null : value;
	}

	private static ModelTransportResult invalidOutput(String reasonCode, ModelTokenUsage usage) {
		return new ModelTransportResult.Failed(
				ModelTransportFailureReason.INVALID_OUTPUT, reasonCode, false, usage);
	}

	private static ModelTransportResult uninterpretable(ModelTokenUsage usage) {
		return new ModelTransportResult.Failed(
				ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE", false, usage);
	}

	private static ModelTransportResult safetyBlocked(ModelTokenUsage usage) {
		return new ModelTransportResult.Failed(
				ModelTransportFailureReason.SAFETY_BLOCKED, "GEMINI_SAFETY_BLOCKED", false, usage);
	}
}
