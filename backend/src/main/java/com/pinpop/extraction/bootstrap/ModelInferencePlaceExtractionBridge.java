package com.pinpop.extraction.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import com.pinpop.extraction.application.port.out.EvidenceOffsets;
import com.pinpop.extraction.application.port.out.ExtractionOutcome;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.PlaceExtractionResult;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.infrastructure.placeextraction.MappedPlaceExtraction;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionJson;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionMapper;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservation;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservationSink;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionProtocol;
import com.pinpop.extraction.infrastructure.placeextraction.SanitizedCounts;
import com.pinpop.modelinference.application.port.in.ModelInvocationObservation;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import tools.jackson.databind.ObjectMapper;

/**
 * Binds the extraction place-extraction port to the model inference capability.
 *
 * <p>This bridge lives in bootstrap because ADR 0005 allows a cross-feature import only from
 * {@code application.service} and {@code bootstrap}. It owns everything the capability must not
 * know: the tracked {@code gemini-place-v1} prompt/schema resources, the exact caption framing,
 * the mapping of delivered JSON to place candidates — delegated to this feature's own
 * infrastructure mapper — and the synthesis of the legacy provider observation.
 *
 * <p>Wire parity is anchored in the profile it assembles. The system instruction keeps the
 * resource's bytes minus exactly one terminal newline and the response schema keeps the raw
 * resource bytes, so the capability's prompt and schema hashes equal the ones the deleted
 * adapter emitted.
 */
public final class ModelInferencePlaceExtractionBridge implements PlaceExtraction {

	private static final String CAPTION_PREFIX = "SOURCE_CAPTION_JSON:\n{\"caption\":";

	private final RunStructuredPromptUseCase runStructuredPrompt;
	private final StructuredPromptProfile profile;
	private final ObjectMapper objectMapper;
	private final PlaceExtractionMapper mapper;
	private final PlaceExtractionObservationSink observationSink;

	public ModelInferencePlaceExtractionBridge(
			RunStructuredPromptUseCase runStructuredPrompt,
			ObjectMapper objectMapper,
			PlaceExtractionObservationSink observationSink) {
		this.runStructuredPrompt = Objects.requireNonNull(runStructuredPrompt, "runStructuredPrompt");
		this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
		this.observationSink = Objects.requireNonNull(observationSink, "observationSink");
		this.profile = loadProfile();
		this.mapper = new PlaceExtractionMapper(PlaceExtractionJson.canonicalMapper());
	}

	@Override
	public PlaceExtractionResult extract(
			String requestId,
			InputRouteKind routeKind,
			String boundedCaption,
			PlaceExtraction.Context context,
			Duration remainingRequestBudget,
			AdmissionLease admissionLease) {
		requireInputs(requestId, routeKind, boundedCaption);
		if (!(context instanceof ModelInferenceExecutionContext inferenceContext)) {
			throw new IllegalArgumentException(
					"place extraction requires a model inference execution context");
		}
		RunStructuredPromptResult result = this.runStructuredPrompt.run(new RunStructuredPromptCommand(
				requestId,
				inferenceContext.session(),
				this.profile,
				new StructuredPromptInput(framedCaption(boundedCaption)),
				effectiveBudget(remainingRequestBudget),
				() -> false,
				admissionLease));
		Mapped mapped = map(result, boundedCaption);
		emitObservation(requestId, routeKind, mapped, result.observation());
		return new PlaceExtractionResult(mapped.result().extraction(), mapped.result().places());
	}

	private Mapped map(RunStructuredPromptResult result, String caption) {
		return switch (result) {
			case RunStructuredPromptResult.Succeeded succeeded -> {
				PlaceExtractionMapper.ModelParse parse =
						this.mapper.validate(succeeded.json(), caption);
				yield new Mapped(parse.result(), parse.counts());
			}
			case RunStructuredPromptResult.Failed failed -> new Mapped(
					new MappedPlaceExtraction(
							failureOutcome(failed), List.of(), 1),
					SanitizedCounts.empty());
		};
	}

	/**
	 * Restores the legacy status for every failure from the {@code (reason, providerReasonCode)}
	 * pair. The provider code is carried 1:1; the split of {@code GEMINI_UNEXPECTED_RESPONSE}
	 * between {@code FAILED} and {@code INVALID_OUTPUT} rides on the capability's reason, which
	 * encodes it losslessly for exactly this mapping.
	 */
	private static ExtractionOutcome failureOutcome(RunStructuredPromptResult.Failed failed) {
		return switch (failed.reason()) {
			case TIMED_OUT -> outcome(ExtractionStatus.TIMED_OUT, failed);
			case RATE_LIMITED -> outcome(ExtractionStatus.RATE_LIMITED, failed);
			case SAFETY_BLOCKED -> outcome(ExtractionStatus.SAFETY_BLOCKED, failed);
			case INVALID_OUTPUT -> outcome(ExtractionStatus.INVALID_OUTPUT, failed);
			case RESPONSE_TOO_LARGE, TRANSPORT_FAILED -> outcome(ExtractionStatus.FAILED, failed);
			/*
			 * The deleted adapter reached the JDK client before noticing an interrupt, so a
			 * cancelled attempt has always surfaced as the retryable timeout with its code. The
			 * capability notices earlier and reports CANCELLED with no provider code; the public
			 * contract keeps the legacy shape.
			 */
			case CANCELLED -> new ExtractionOutcome(
					ExtractionStatus.TIMED_OUT, "GEMINI_TIMED_OUT", true, List.of());
			/*
			 * A readiness check that approved this session already ruled both states out, so
			 * reaching here means the capability found the tracked profile unusable after the
			 * preflight passed. Escaping the port would replace the sanitized outcome this
			 * endpoint publishes with an internal error, so it reports the non-retryable provider
			 * failure instead.
			 *
			 * The preflight's own DISABLED codes cannot be reused: the response contract reserves
			 * that status for the preflight tuple, where nothing was acquired. By this point a
			 * caption has been acquired and cleaned up, so the outcome must be one the contract
			 * allows after a provider call. This pair already exists on the public surface for a
			 * response the adapter cannot use, which is what an unusable profile amounts to here.
			 */
			case DISABLED, MISCONFIGURED -> new ExtractionOutcome(
					ExtractionStatus.FAILED, "GEMINI_UNEXPECTED_RESPONSE", false, List.of());
		};
	}

	private static ExtractionOutcome outcome(
			ExtractionStatus status, RunStructuredPromptResult.Failed failed) {
		return new ExtractionOutcome(
				status, failed.providerReasonCode(), failed.retryable(), List.of());
	}

	private void emitObservation(
			String requestId,
			InputRouteKind routeKind,
			Mapped mapped,
			ModelInvocationObservation observation) {
		try {
			this.observationSink.record(new PlaceExtractionObservation(
					requestId,
					routeKind,
					mapped.result().extraction().status(),
					mapped.result().extraction().reasonCode(),
					/*
					 * The legacy observation counted every attempt as the one approved call, even
					 * one interrupted before dispatch, and its invariant requires exactly 1.
					 */
					1,
					latencyBucket(observation),
					observation.modelId(),
					observation.profileVersion(),
					observation.promptHash(),
					observation.schemaHash(),
					observation.promptTokenCount(),
					observation.candidatesTokenCount(),
					observation.totalTokenCount(),
					observation.thoughtsTokenCount(),
					mapped.counts().resultCandidateCount(),
					mapped.counts().evidenceMismatchFieldCount(),
					mapped.counts().candidateLimitReachedCount()));
		}
		catch (RuntimeException ignored) {
			// Observability never alters the provider result.
		}
	}

	private static PlaceExtractionObservation.LatencyBucket latencyBucket(
			ModelInvocationObservation observation) {
		return switch (observation.latencyBucket()) {
			case LT_100_MS -> PlaceExtractionObservation.LatencyBucket.LT_100_MS;
			case LT_1_S -> PlaceExtractionObservation.LatencyBucket.LT_1_S;
			case LT_5_S -> PlaceExtractionObservation.LatencyBucket.LT_5_S;
			case LT_15_S -> PlaceExtractionObservation.LatencyBucket.LT_15_S;
			case GTE_15_S -> PlaceExtractionObservation.LatencyBucket.GTE_15_S;
		};
	}

	private String framedCaption(String caption) {
		return CAPTION_PREFIX + this.objectMapper.writeValueAsString(caption) + "}";
	}

	private static void requireInputs(String requestId, InputRouteKind routeKind, String caption) {
		if (requestId == null || !PreviewContract.REQUEST_ID_PATTERN.matcher(requestId).matches()
				|| routeKind == null || caption == null || caption.isEmpty()) {
			throw new IllegalArgumentException("requestId, route and bounded caption must be present");
		}
		PreviewContract.requireWellFormedUnicode(caption, "bounded caption");
		if (EvidenceOffsets.utf8ByteLength(caption) > PreviewContract.CAPTION_MAX_BYTES) {
			throw new IllegalArgumentException("caption exceeds the approved UTF-8 byte cap");
		}
	}

	/** The capability may not outwait this feature's provider deadline, whatever its own is. */
	private static Duration effectiveBudget(Duration remainingRequestBudget) {
		if (remainingRequestBudget == null
				|| remainingRequestBudget.isZero()
				|| remainingRequestBudget.isNegative()) {
			throw new IllegalArgumentException("remaining provider request budget must be positive");
		}
		return remainingRequestBudget.compareTo(PlaceExtractionProtocol.DEADLINE) < 0
				? remainingRequestBudget
				: PlaceExtractionProtocol.DEADLINE;
	}

	private static StructuredPromptProfile loadProfile() {
		byte[] promptBytes = readResource(PlaceExtractionProtocol.SYSTEM_RESOURCE);
		byte[] schemaBytes = readResource(PlaceExtractionProtocol.SCHEMA_RESOURCE);
		String systemInstruction =
				removeOneTerminalNewline(new String(promptBytes, StandardCharsets.UTF_8));
		String responseSchemaJson = new String(schemaBytes, StandardCharsets.UTF_8);
		if (systemInstruction.isEmpty() || responseSchemaJson.isBlank()) {
			throw new IllegalStateException("extraction prompt resources must be non-empty");
		}
		return new StructuredPromptProfile(
				PlaceExtractionProtocol.PROFILE_VERSION,
				PlaceExtractionProtocol.PROFILE_VERSION,
				PlaceExtractionProtocol.MODEL,
				systemInstruction,
				responseSchemaJson,
				PlaceExtractionProtocol.MAX_OUTPUT_BYTES);
	}

	private static byte[] readResource(String path) {
		try (InputStream stream =
				ModelInferencePlaceExtractionBridge.class.getClassLoader().getResourceAsStream(path)) {
			if (stream == null) {
				throw new IllegalStateException("missing extraction resource: " + path);
			}
			return stream.readAllBytes();
		}
		catch (IOException exception) {
			throw new IllegalStateException("failed to read extraction resource: " + path, exception);
		}
	}

	private static String removeOneTerminalNewline(String value) {
		if (value.endsWith("\r\n")) {
			return value.substring(0, value.length() - 2);
		}
		if (value.endsWith("\n")) {
			return value.substring(0, value.length() - 1);
		}
		return value;
	}

	private record Mapped(MappedPlaceExtraction result, SanitizedCounts counts) {
	}
}
