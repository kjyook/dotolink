package com.pinpop.placeresolution.bootstrap;

import com.pinpop.modelinference.application.port.in.ModelDispatchObserver;
import com.pinpop.modelinference.application.port.in.ModelOutputObserver;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction;
import com.pinpop.placeresolution.application.service.ModelInferenceContext;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProtocolV3;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class ModelInferenceInstagramOcrBridge implements InstagramOcrContextExtraction {
    private static final String COLLECTION_LOOKUP_AREA = "collectionLookupArea";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final RunStructuredPromptUseCase inference;
    private final StructuredPromptProfile tiktokProfile = profile("gemini-instagram-ocr-context-v1", false);
    private final StructuredPromptProfile instagramProfile = profile("gemini-instagram-ocr-context-v2", true);

    public ModelInferenceInstagramOcrBridge(RunStructuredPromptUseCase inference) {
        this.inference = inference;
    }

    @Override public Result extract(Command command, List<Image> images) {
        if (images.isEmpty() || !command.permitted().getAsBoolean()) return new Result(Status.FAILED, List.of());
        String input = JSON.writeValueAsString(new PromptInput(command.caption(), images));
        if (input.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) return new Result(Status.INPUT_LIMIT, List.of());
        if (!(command.context() instanceof ModelInferenceContext model)) throw new IllegalArgumentException("OCR model session");
        var result = inference.run(new RunStructuredPromptCommand(command.requestId(), model.session(),
                command.instagramNamedSearch() ? instagramProfile : tiktokProfile,
                new StructuredPromptInput(input), command.remaining(),
                command.cancelled()::getAsBoolean, command.admission(), ModelOutputObserver.NONE, null,
                RunStructuredPromptCommand.RecoveryPolicy.NONE, null, ModelDispatchObserver.NONE, command.permitted()));
        if (!(result instanceof RunStructuredPromptResult.Succeeded succeeded)) return new Result(Status.FAILED, List.of());
        try {
            var root = JSON.readTree(succeeded.json());
            var places = root.path("places");
            if (!places.isArray() || places.size() > 10) return new Result(Status.FAILED, List.of());
            var proposals = new ArrayList<Proposal>();
            for (var row : places) {
                var ordinal = row.path("ordinal");
                if (!ordinal.isIntegralNumber() || !ordinal.canConvertToInt() || ordinal.intValue() <= 0) continue;
                var name = quote(row.path("placeName"));
                if (name == null) continue;
                proposals.add(new Proposal(ordinal.intValue(), name, quote(row.path("branchHint")),
                        quote(row.path("regionHint")), quote(row.path("addressHint"))));
            }
            var locality = root.path(COLLECTION_LOOKUP_AREA);
            var area = command.instagramNamedSearch() && locality.isObject() && locality.size() == 2
                    && locality.path("value").isString() && locality.path("quote").isString()
                    ? new CollectionLookupArea(locality.path("value").asString(), locality.path("quote").asString()) : null;
            return new Result(Status.COMPLETED, proposals, area);
        } catch (RuntimeException invalid) {
            return new Result(Status.FAILED, List.of());
        }
    }

    record PromptInput(String caption, List<Image> images) {
        @Override public String toString() { return "OcrPromptInput[redacted]"; }
    }

    private static Quote quote(JsonNode node) {
        var line = node.path("line");
        var text = node.path("quote");
        return line.isIntegralNumber() && line.canConvertToInt() && line.intValue() > 0
                && text.isString() && !text.asString().isBlank()
                ? new Quote(line.intValue(), text.asString()) : null;
    }

    private static StructuredPromptProfile profile(String version, boolean instagramNamedSearch) {
        String schema = resource(version, "-schema.json");
        return new StructuredPromptProfile(version, version, SourceContextProtocolV3.MODEL,
                resource(version, "-system.txt"), schema, SourceContextProtocolV3.MAX_OUTPUT_BYTES,
                instagramNamedSearch ? instagramAcceptanceSchema(schema) : schema);
    }

    private static String instagramAcceptanceSchema(String schema) {
        var acceptance = (ObjectNode) JSON.readTree(schema);
        // Recover valid photo rows even when the optional search hint cannot be read or verified.
        ((ObjectNode) acceptance.path("properties")).putObject(COLLECTION_LOOKUP_AREA);
        acceptance.putArray("required").add("places");
        return acceptance.toString();
    }

    private static String resource(String version, String suffix) {
        try (var input = ModelInferenceInstagramOcrBridge.class.getResourceAsStream(
                "/place-resolution/context/" + version + suffix)) {
            if (input == null) throw new IllegalStateException("missing OCR prompt resource");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        } catch (IOException failure) {
            throw new IllegalStateException("unreadable OCR prompt resource", failure);
        }
    }
}
