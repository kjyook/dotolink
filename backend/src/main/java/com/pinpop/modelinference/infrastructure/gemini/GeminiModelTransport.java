package com.pinpop.modelinference.infrastructure.gemini;

import java.util.Objects;



import com.pinpop.modelinference.application.port.out.ModelOutputSchemaValidator;
import com.pinpop.modelinference.application.port.out.ProviderUsageObserver;
import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransport;
import com.pinpop.modelinference.application.port.out.ModelTransportFailureReason;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * The Gemini binding of the outbound transport port. It composes one request envelope, performs
 * at most one bounded exchange and judges the delivered response, so a caller receives either
 * model text that already satisfies its own schema or a classified failure.
 *
 * <p>A schema this adapter cannot enforce is refused before the exchange, which keeps a
 * configuration fault at zero provider calls instead of spending one to learn the same thing.
 * Response validation happens here rather than in the application because the sanitized
 * diagnostic codes that consumers publish are provider vocabulary.
 */
public final class GeminiModelTransport implements ModelTransport {

	private final GeminiExchange exchange;

	private final ModelOutputSchemaValidator schemaValidator;

	private final ObjectMapper objectMapper;

	private final Logger logger;
	private final ProviderUsageObserver usageObserver;

	public GeminiModelTransport(
			GeminiExchange exchange,
			ModelOutputSchemaValidator schemaValidator,
			ObjectMapper objectMapper) {
		this(exchange, schemaValidator, objectMapper,
				LoggerFactory.getLogger(GeminiModelTransport.class));
	}

	public GeminiModelTransport(GeminiExchange exchange, ModelOutputSchemaValidator schemaValidator, ObjectMapper mapper, ProviderUsageObserver observer) {
		this(exchange, schemaValidator, mapper, LoggerFactory.getLogger(GeminiModelTransport.class), observer);
	}

	GeminiModelTransport(GeminiExchange exchange, ModelOutputSchemaValidator schemaValidator,
			ObjectMapper objectMapper, Logger logger) {
		this(exchange, schemaValidator, objectMapper, logger, ProviderUsageObserver.noop());
	}

	private GeminiModelTransport(GeminiExchange exchange, ModelOutputSchemaValidator schemaValidator, ObjectMapper objectMapper, Logger logger, ProviderUsageObserver observer) {
		this.usageObserver = ProviderUsageObserver.safe(Objects.requireNonNull(observer));
		this.usageObserver.activate("generate_content", "gemini-3.5-flash-lite");
		this.logger = Objects.requireNonNull(logger, "logger");
		this.exchange = Objects.requireNonNull(exchange, "exchange");
		this.schemaValidator = Objects.requireNonNull(schemaValidator, "schemaValidator");
		this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
	}

	@Override
	public ModelTransportResult send(ModelTransportRequest request) {
		Objects.requireNonNull(request, "request");
		GeminiCostObservation observation = new GeminiCostObservation(this.usageObserver, request.modelId());
		ModelTransportResult result = null;
		try {
			result = sendOnce(request, observation);
			observe(Stage.TERMINAL, result, GeminiResponseEnvelope.DiagnosticCategory.NONE, null);
			return result;
		} finally { observation.finish(result); }
	}

	private ModelTransportResult sendOnce(ModelTransportRequest request, GeminiCostObservation observation) {
		if (!this.schemaValidator.isEnforceable(request.responseSchemaJson())
                || !this.schemaValidator.isEnforceable(request.acceptanceSchemaJson())) {
			return misconfigured();
		}
		byte[] requestBody = GeminiRequestEnvelope.requestBody(request, this.objectMapper);
		if (requestBody == null) {
			return misconfigured();
		}
		GeminiExchangeOutcome outcome = this.exchange.send(request, requestBody, observation);
		return switch (outcome) {
			case GeminiExchangeOutcome.Rejected rejected -> rejected.failure();
			case GeminiExchangeOutcome.Delivered delivered -> {
				observation.delivered(delivered.response().body());
				GeminiResponseEnvelope.Diagnosed parsed = GeminiResponseEnvelope.diagnose(
						delivered.response().body(), this.objectMapper);
				observe(Stage.ENVELOPE, parsed.result(), parsed.category(), null);
				yield completed(judge(parsed.result(), request));
			}
		};
	}

	private ModelTransportResult judge(ModelTransportResult parsed, ModelTransportRequest request) {
		if (!(parsed instanceof ModelTransportResult.Succeeded succeeded)) {
			return parsed;
		}
		ModelOutputVerdict verdict =
				this.schemaValidator.validate(request.acceptanceSchemaJson(), succeeded.modelJson());
        // The consumer supplies this extra structural bound. Other schema failures must
        // never become eligible for recovery merely because the array is also too large.
        boolean sourceLimit = verdict == ModelOutputVerdict.CONFORMS
                && structuredOutputLimit(request, succeeded.modelJson());
        if (sourceLimit) verdict = ModelOutputVerdict.SCHEMA_MISMATCH;
		try { request.outputObserver().accept(succeeded.modelJson(), verdict.name()); } catch (RuntimeException ignored) { /* diagnostics must not alter inference */ }
		ModelTransportResult result = switch (verdict) {
			case CONFORMS -> succeeded;
			case MALFORMED_JSON -> rejectedOutput("GEMINI_INVALID_JSON", succeeded.tokenUsage());
			case SCHEMA_MISMATCH -> new ModelTransportResult.Failed(ModelTransportFailureReason.INVALID_OUTPUT,
                    "GEMINI_SCHEMA_MISMATCH", false, succeeded.tokenUsage(), ModelTransportResult.Completion.ENDED,
                    sourceLimit ? ModelTransportResult.RecoveryTrigger.STRUCTURED_OUTPUT_LIMIT
                            : ModelTransportResult.RecoveryTrigger.NONE);
		};
		observe(Stage.SCHEMA, result, GeminiResponseEnvelope.DiagnosticCategory.NONE, verdict);
		return result;
	}

    private static final ObjectMapper STRICT_OUTPUT = tools.jackson.databind.json.JsonMapper.builder(
            tools.jackson.core.json.JsonFactory.builder()
                    .enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder()
                            .maxNestingDepth(32).maxDocumentLength(131_072).maxStringLength(131_072).build()).build())
            .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private static boolean structuredOutputLimit(ModelTransportRequest request, String text) {
        if (request.recoveryPolicy() != ModelTransportRequest.RecoveryPolicy.NAVER_SOURCE_RECOVERY) return false;
        try {
            var root = STRICT_OUTPUT.readTree(text);
            var limit = request.outputArrayLimit();
            return root != null && root.isObject() && root.path(limit.propertyName()).isArray()
                    && root.path(limit.propertyName()).size() > limit.maxItems();
        } catch (RuntimeException invalid) { return false; }
    }

    private static ModelTransportResult completed(ModelTransportResult result) {
        if (!(result instanceof ModelTransportResult.Failed failure)) return result;
        return new ModelTransportResult.Failed(failure.reason(), failure.providerReasonCode(), failure.retryable(),
                failure.tokenUsage(), ModelTransportResult.Completion.ENDED, failure.recoveryTrigger());
    }

	private void observe(Stage stage, ModelTransportResult result,
			GeminiResponseEnvelope.DiagnosticCategory category, ModelOutputVerdict verdict) {
		try {
			ModelTransportResult.Failed failed = result instanceof ModelTransportResult.Failed f ? f : null;
			ModelTokenUsage usage = failed == null
					? ((ModelTransportResult.Succeeded) result).tokenUsage() : failed.tokenUsage();
			this.logger.info(
					"pipeline provider=GEMINI stage={} event=OBSERVED outcome={} reason={} diagnostic={} schema={} tokens={}",
					stage, failed == null ? Outcome.SUCCEEDED : Outcome.REJECTED,
					failed == null ? null : failed.reason(), category, verdict,
					usage.totalTokenCount() == null ? null : Math.min(usage.totalTokenCount(), 1_000_000L));
		}
		catch (RuntimeException ignored) {
			// Never log the result, model text, schema, provider reason string or exception.
		}
	}

	private enum Stage { ENVELOPE, SCHEMA, TERMINAL }
	private enum Outcome { SUCCEEDED, REJECTED }

	private static ModelTransportResult rejectedOutput(String reasonCode, ModelTokenUsage usage) {
		return new ModelTransportResult.Failed(
				ModelTransportFailureReason.INVALID_OUTPUT, reasonCode, false, usage);
	}

	private static ModelTransportResult misconfigured() {
		return new ModelTransportResult.Failed(
				ModelTransportFailureReason.MISCONFIGURED, null, false, ModelTokenUsage.absent());
	}
}
