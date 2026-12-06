package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.Duration;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription.*;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import com.pinpop.modelinference.application.port.in.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** A single optional writing call through the public model boundary; never re-extracts facts. */
final class MapFirstDescriptionAdapter {
    static final String PROFILE = "place-map-first-description";
    static final String PROMPT_VERSION = "place-description-prompt.v1";
    static final String SCHEMA_VERSION = "place-description-schema.v1";
    static final String ROUTE_POLICY = "place-description-route.v1";
    static final String MODEL_POLICY = "gemini-3.5-flash-lite.description.v1";
    private static final ObjectMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final RunStructuredPromptUseCase model;
    private final ModelInferenceSession session;
    private final MapFirstJobControl control;
    MapFirstDescriptionAdapter(RunStructuredPromptUseCase model, ModelInferenceSession session, MapFirstJobControl control) {
        this.model = model; this.session = session; this.control = control;
    }
    MapFirstDescription generate(MapFirstSnapshot snapshot, MapFirstSourceSelection.TargetProfile target) {
        var materials = snapshot.descriptionMaterials();
        report(MapFirstDiagnosticEvent.Outcome.STARTED, MapFirstDiagnosticEvent.Reason.NONE);
        if (control.descriptionStopped()) return absent(Reason.PRIOR_STAGE_STOPPED);
        if (materials.isEmpty()) return absent(Reason.NO_MATERIAL);
        if (control.descriptionBudget().isZero()) return absent(Reason.INSUFFICIENT_BUDGET);
        var schema = JSON.readTree(MapFirstModelAdapter.resource("place-enrichment/map-first-description-v1/output-schema-v1.json"));
        MapFirstModelAdapter.stripWireBounds(schema);
        var profile = new StructuredPromptProfile(PROFILE, MapFirstDescription.POLICY, "gemini-3.5-flash-lite",
                MapFirstModelAdapter.resource("place-enrichment/map-first-description-v1/system-v1.txt"),
                JSON.writeValueAsString(schema), MapFirstTypes.RESPONSE_BYTE_CAP);
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("name", target.target().name()); identity.put("branchName", target.branchName());
        identity.put("roadAddress", target.target().roadAddress()); identity.put("lotAddress", target.target().lotAddress());
        var input = new StructuredPromptInput("UNTRUSTED_FINAL_ITEMS_JSON\n" + JSON.writeValueAsString(Map.of(
                "target", identity, "items", materials.entrySet().stream().map(e -> Map.of(
                        "ref", e.getKey().toString(), "field", e.getValue().field(), "value", e.getValue().value(),
                        "citationIds", e.getValue().citationIds())).toList(),
                "warningCodes", snapshot.warnings().stream().map(MapFirstSnapshot.Warning::code).distinct().toList())));
        if (MapFirstTypes.bytes(input.text()) > MapFirstTypes.INPUT_BYTE_CAP
                || StructuredPromptRequestSizer.bytes(profile, input, JSON) > MapFirstTypes.REQUEST_BYTE_CAP)
            return absent(Reason.INVALID_SCHEMA);
        long started = System.nanoTime();
        try (var call = control.reserveDescription()) {
            if (call == null) return absent(Reason.SLOT_CONSUMED);
            Duration budget = control.descriptionBudget();
            if (budget.isZero()) {
                call.complete(new MapFirstCallObservation(MapFirstCallObservation.Stage.MODEL_DESCRIPTION,
                        MapFirstCallObservation.Outcome.CANCELLED, 0, 0, null, null, null, null, null));
                return absent(Reason.INSUFFICIENT_BUDGET);
            }
            RunStructuredPromptResult result;
            try {
                result = model.run(new RunStructuredPromptCommand("map-first-description", session, profile, input, budget,
                        () -> Thread.currentThread().isInterrupted() || control.admission().isCancellationRequested(), control.admission()));
            } catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException
                    | com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.DatabaseAccessFailure failure) {
                throw failure;
            } catch (RuntimeException unavailable) {
                // The pre-dispatch reservation remains UNKNOWN; never retry the optional call.
                control.check();
                return absent(Reason.UNAVAILABLE);
            }
            if (result == null || result.observation() == null) { control.check(); return absent(Reason.UNAVAILABLE); }
            var observed = result.observation();
            call.complete(new MapFirstCallObservation(MapFirstCallObservation.Stage.MODEL_DESCRIPTION,
                    MapFirstCallObservation.Outcome.valueOf(observed.outcome().name()),
                    Math.min(240000, Duration.ofNanos(System.nanoTime() - started).toMillis()), observed.callCount(), null,
                    observed.promptTokenCount(), observed.candidatesTokenCount(), observed.totalTokenCount(), observed.thoughtsTokenCount()));
            control.check(); // Actual cancellation, DB/fence loss and deadline still outrank prose.
            MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.MODEL, MapFirstDiagnosticEvent.Branch.MODEL_NATIVE_RESULT,
                    MapFirstDiagnosticEvent.Outcome.RETURNED, switch (observed.outcome()) {
                        case SUCCEEDED -> MapFirstDiagnosticEvent.Reason.NATIVE_SUCCEEDED;
                        case TIMED_OUT -> MapFirstDiagnosticEvent.Reason.NATIVE_TIMED_OUT;
                        case RATE_LIMITED -> MapFirstDiagnosticEvent.Reason.NATIVE_RATE_LIMITED;
                        case CANCELLED -> MapFirstDiagnosticEvent.Reason.NATIVE_CANCELLED;
                        default -> MapFirstDiagnosticEvent.Reason.NATIVE_FAILED;
                    });
            if (observed.promptTokenCount() == null || observed.totalTokenCount() == null)
                report(MapFirstDiagnosticEvent.Outcome.UNKNOWN, MapFirstDiagnosticEvent.Reason.NATIVE_USAGE_UNKNOWN);
            if (result instanceof RunStructuredPromptResult.Failed failed) return absent(switch (failed.reason()) {
                case TIMED_OUT -> Reason.TIMED_OUT;
                case RATE_LIMITED -> Reason.RATE_LIMITED;
                case SAFETY_BLOCKED -> Reason.SAFETY_REJECTED;
                case INVALID_OUTPUT -> "GEMINI_INVALID_JSON".equals(failed.providerReasonCode()) ? Reason.INVALID_JSON : Reason.INVALID_SCHEMA;
                case RESPONSE_TOO_LARGE -> Reason.INVALID_SCHEMA;
                default -> Reason.UNAVAILABLE;
            });
            var generated = parse(((RunStructuredPromptResult.Succeeded) result).json(), materials);
            report(generated.status() == Status.GENERATED ? MapFirstDiagnosticEvent.Outcome.PASSED
                    : generated.status() == Status.SKIPPED ? MapFirstDiagnosticEvent.Outcome.SKIPPED : MapFirstDiagnosticEvent.Outcome.REJECTED,
                    diagnosticReason(generated.reason()));
            return generated;
        }
    }
    static MapFirstDescription parse(String output, Map<UUID, Material> materials) {
        JsonNode root;
        try { root = JSON.readTree(output); }
        catch (RuntimeException invalidJson) { return MapFirstDescription.absent(Reason.INVALID_JSON); }
        try {
            exact(root, "sentences"); var rows = root.get("sentences");
            if (!rows.isArray() || rows.size() > 2) return MapFirstDescription.absent(Reason.INVALID_SCHEMA);
            if (rows.isEmpty()) return MapFirstDescription.absent(Reason.EMPTY_OUTPUT);
            List<String> sentences = new ArrayList<>(); Set<UUID> used = new LinkedHashSet<>();
            for (var row : rows) {
                exact(row, "text", "itemRefs");
                if (!row.get("text").isTextual()) return MapFirstDescription.absent(Reason.INVALID_SCHEMA);
                String text = row.get("text").stringValue(); MapFirstDescription.requireText(text);
                var refs = row.get("itemRefs");
                if (!refs.isArray() || refs.isEmpty() || refs.size() > 48) return MapFirstDescription.absent(Reason.INVALID_REFERENCES);
                Set<UUID> sentenceRefs = new HashSet<>();
                for (var ref : refs) {
                    if (!ref.isTextual()) return MapFirstDescription.absent(Reason.INVALID_REFERENCES);
                    UUID id;
                    try { id = UUID.fromString(ref.stringValue()); }
                    catch (IllegalArgumentException invalidRef) { return MapFirstDescription.absent(Reason.INVALID_REFERENCES); }
                    if (!id.toString().equals(ref.stringValue()) || !materials.containsKey(id) || !sentenceRefs.add(id))
                        return MapFirstDescription.absent(Reason.INVALID_REFERENCES);
                    used.add(id);
                }
                sentences.add(text);
            }
            String text = String.join(" ", sentences); MapFirstDescription.requireText(text);
            Set<UUID> citations = new LinkedHashSet<>(); used.forEach(id -> citations.addAll(materials.get(id).citationIds()));
            return new MapFirstDescription(MapFirstDescription.POLICY, Status.GENERATED, Reason.GENERATED,
                    text, List.copyOf(used), List.copyOf(citations));
        } catch (RuntimeException invalidSchema) { return MapFirstDescription.absent(Reason.INVALID_SCHEMA); }
    }
    private MapFirstDescription absent(Reason reason) {
        var value = MapFirstDescription.absent(reason);
        report(value.status() == Status.SKIPPED ? MapFirstDiagnosticEvent.Outcome.SKIPPED : MapFirstDiagnosticEvent.Outcome.REJECTED,
                diagnosticReason(reason));
        return value;
    }
    private static MapFirstDiagnosticEvent.Reason diagnosticReason(Reason reason) {
        return switch (reason) {
            case GENERATED -> MapFirstDiagnosticEvent.Reason.FEATURE_PARSE_PASSED;
            case NO_MATERIAL -> MapFirstDiagnosticEvent.Reason.CANDIDATE_EMPTY;
            case INSUFFICIENT_BUDGET -> MapFirstDiagnosticEvent.Reason.DEADLINE;
            case EMPTY_OUTPUT -> MapFirstDiagnosticEvent.Reason.EMPTY;
            case SLOT_CONSUMED -> MapFirstDiagnosticEvent.Reason.CALL_LIMIT;
            case PRIOR_STAGE_STOPPED -> MapFirstDiagnosticEvent.Reason.HARD_STOP;
            case TIMED_OUT -> MapFirstDiagnosticEvent.Reason.TIMEOUT;
            case RATE_LIMITED -> MapFirstDiagnosticEvent.Reason.RATE_LIMITED;
            case UNAVAILABLE -> MapFirstDiagnosticEvent.Reason.PROVIDER_NOT_READY;
            case SAFETY_REJECTED -> MapFirstDiagnosticEvent.Reason.SAFETY_BLOCKED;
            case INVALID_JSON -> MapFirstDiagnosticEvent.Reason.GENERIC_JSON_REJECTED;
            case INVALID_SCHEMA -> MapFirstDiagnosticEvent.Reason.GENERIC_SCHEMA_REJECTED;
            case INVALID_REFERENCES -> MapFirstDiagnosticEvent.Reason.FEATURE_CITATION_REJECTED;
        };
    }
    private static void report(MapFirstDiagnosticEvent.Outcome outcome, MapFirstDiagnosticEvent.Reason reason) {
        MapFirstDiagnosticContext.report(MapFirstDiagnosticEvent.Stage.MODEL,
                MapFirstDiagnosticEvent.Branch.DESCRIPTION_GENERATION, outcome, reason);
    }
    private static void exact(JsonNode value, String... keys) {
        if (value == null || !value.isObject() || value.size() != keys.length || Arrays.stream(keys).anyMatch(k -> !value.has(k)))
            throw new IllegalArgumentException("invalid description shape");
    }
}
