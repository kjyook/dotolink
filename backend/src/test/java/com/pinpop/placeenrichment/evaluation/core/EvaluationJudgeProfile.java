package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Single-call Pro-family Judge profile. */
public final class EvaluationJudgeProfile {

	public static final String VERSION = "judge-profile.v2";
	public static final String WIRE_REQUEST_VERSION = "gemini-judge-wire.v1";
	public static final String MODEL_ID = "gemini-3.1-pro-preview";
	public static final int MAX_OUTPUT_TOKENS = GeminiProtocol.MAX_OUTPUT_TOKENS;

	private final EvaluationArtifactBundle artifacts;
	private final ObjectMapper json;

	public EvaluationJudgeProfile() {
		this(EvaluationArtifactBundle.load(), JsonMapper.builder().build());
	}

	EvaluationJudgeProfile(EvaluationArtifactBundle artifacts, ObjectMapper json) {
		this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
		this.json = Objects.requireNonNull(json, "json");
		require(new NetworkntModelOutputSchemaValidator().isEnforceable(artifacts.judgeSchema()),
				"Judge schema is not enforceable");
	}

	public PreparedJudge prepare(EvaluationJudgePacketFactory.JudgePacket packet) {
		Objects.requireNonNull(packet, "packet");
		int inputBytes = bytes(packet.inputText());
		String wireRequestBody = wireRequestBody(packet.inputText());
		int requestBytes = bytes(wireRequestBody);
		return new PreparedJudge(packet, wireRequestBody, inputBytes, requestBytes,
				inputBytes <= INPUT_BYTE_CAP && requestBytes <= REQUEST_BYTE_CAP);
	}

	public EvaluationArtifactBundle artifacts() { return this.artifacts; }

	private String wireRequestBody(String input) {
		try {
			Map<String, Object> generation = new LinkedHashMap<>();
			generation.put("maxOutputTokens", MAX_OUTPUT_TOKENS);
			generation.put("thinkingConfig", Map.of("thinkingLevel", "HIGH"));
			generation.put("responseMimeType", "application/json");
			generation.put("responseJsonSchema", this.json.readTree(this.artifacts.judgeSchema()));
			Map<String, Object> request = new LinkedHashMap<>();
			request.put("store", false);
			request.put("systemInstruction", Map.of("parts",
					List.of(Map.of("text", this.artifacts.judgeSystem()))));
			request.put("contents", List.of(Map.of("role", "user", "parts",
					List.of(Map.of("text", input)))));
			request.put("generationConfig", generation);
			return this.json.writeValueAsString(request);
		}
		catch (RuntimeException invalid) {
			throw new IllegalArgumentException("cannot encode Judge request", invalid);
		}
	}

	public record PreparedJudge(EvaluationJudgePacketFactory.JudgePacket packet,
			String wireRequestBody, int inputBytes, int requestBytes, boolean withinCaps) {
		public PreparedJudge {
			Objects.requireNonNull(packet, "packet");
			Objects.requireNonNull(wireRequestBody, "wireRequestBody");
			require(inputBytes == bytes(packet.inputText()), "Judge input bytes are not exact");
			require(requestBytes == bytes(wireRequestBody),
					"Judge request byte count is not exact");
			require(requestBytes >= inputBytes, "Judge request byte count is invalid");
		}

		@Override
		public String toString() {
			return "PreparedJudge[packet=<redacted>, request=<redacted>, inputBytes="
					+ this.inputBytes + ", requestBytes=" + this.requestBytes
					+ ", withinCaps=" + this.withinCaps + "]";
		}
	}
}
