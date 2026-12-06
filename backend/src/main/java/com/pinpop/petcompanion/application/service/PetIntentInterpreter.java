package com.pinpop.petcompanion.application.service;

import com.pinpop.modelinference.application.port.in.ModelDispatchObserver;
import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.ModelOutputObserver;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.petcompanion.application.port.out.PetModelOutputReader;
import com.pinpop.petcompanion.domain.PetIntent;
import com.pinpop.petcompanion.domain.PetModelIntent;
import com.pinpop.petcompanion.domain.PetRegion;
import com.pinpop.petcompanion.domain.PetSlotCompatibility;
import com.pinpop.petcompanion.domain.PetSlots;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import java.time.Duration;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * One structured prompt that classifies a normalized pet question into the closed {@code {intent, slots}}. The model
 * receives only {@code UNTRUSTED_PET_QUESTION_JSON\n{"text":…}}: no owner, request id, balance, place, coordinate,
 * history, device or time. It never answers, searches or calls tools.
 */
public final class PetIntentInterpreter {
    public static final String PROFILE_ID = "pet-intent";
    public static final String PROFILE_VERSION = "pet-intent-v1";
    /**
     * Profile {@code maxOutputBytes}: model inference caps the whole Gemini HTTP response body with it (envelope,
     * {@code thoughtSignature}, {@code usageMetadata} included), not the model JSON. A real envelope is about 0.8–2 KiB;
     * the model JSON itself is capped separately at {@code JacksonPetModelOutputReader.MAX_MODEL_JSON_BYTES} (D14).
     */
    public static final int MAX_OUTPUT_BYTES = 8 * 1024;
    public static final Duration MODEL_BUDGET = Duration.ofSeconds(8);
    static final String INPUT_FRAME = "UNTRUSTED_PET_QUESTION_JSON\n";
    /** A constant label: the request id never leaves the server boundary. */
    static final String INVOCATION_LABEL = "pet-interpretation";

    public sealed interface Result {
        record Understood(PetIntent intent, PetSlots slots) implements Result {
            public Understood { Objects.requireNonNull(intent, "intent"); Objects.requireNonNull(slots, "slots"); }
        }
        record NotUnderstood() implements Result { }
        /** Schema/provider failure or timeout after the dispatch attempt, or no dispatch at all. */
        record Failed(boolean timedOut) implements Result { }
    }

    private final RunStructuredPromptUseCase prompts;
    private final StructuredPromptProfile profile;
    private final PetModelOutputReader reader;

    public PetIntentInterpreter(RunStructuredPromptUseCase prompts, StructuredPromptProfile profile, PetModelOutputReader reader) {
        this.prompts = Objects.requireNonNull(prompts, "prompts");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.reader = Objects.requireNonNull(reader, "reader");
        if (!PROFILE_ID.equals(profile.profileId()) || !PROFILE_VERSION.equals(profile.profileVersion())
                || profile.maxOutputBytes() != MAX_OUTPUT_BYTES)
            throw new IllegalArgumentException("pet interpretation requires the pet-intent-v1 profile with an 8 KiB response cap");
    }

    /**
     * @param normalized the {@code PetQuestionText}-normalized question
     * @param dispatchAllowed consulted right before the single physical dispatch; false means no provider call
     */
    public Result interpret(String normalized, ModelInferenceSession session, AdmissionLease lease, Duration budget,
            BooleanSupplier dispatchAllowed) {
        Objects.requireNonNull(normalized, "normalized");
        Objects.requireNonNull(dispatchAllowed, "dispatchAllowed");
        if (lease.route() != ProviderRoute.PET_INTERPRETATION) throw new IllegalArgumentException("pet route lease required");
        Duration bounded = budget.compareTo(MODEL_BUDGET) > 0 ? MODEL_BUDGET : budget;
        if (bounded.isZero() || bounded.isNegative()) return new Result.Failed(true);
        RunStructuredPromptResult result = prompts.run(new RunStructuredPromptCommand(INVOCATION_LABEL, session, profile,
            new StructuredPromptInput(input(normalized)), bounded, () -> Thread.currentThread().isInterrupted() || lease.isCancellationRequested(),
            lease, ModelOutputObserver.NONE, null, RunStructuredPromptCommand.RecoveryPolicy.NONE, null,
            ModelDispatchObserver.NONE, dispatchAllowed));
        if (result instanceof RunStructuredPromptResult.Failed failed) {
            return new Result.Failed(failed.reason() == ModelInferenceFailureReason.TIMED_OUT
                || failed.reason() == ModelInferenceFailureReason.CANCELLED);
        }
        PetModelOutputReader.Answer answer;
        try {
            answer = reader.read(((RunStructuredPromptResult.Succeeded) result).json());
        } catch (RuntimeException malformed) {
            return new Result.Failed(false);
        }
        if (answer.intent() == PetModelIntent.UNKNOWN) return new Result.NotUnderstood();
        PetIntent intent = answer.intent().understood();
        var rule = PetSlotCompatibility.rule(intent);
        PetRegion region = null;
        if (rule.region().contains(PetRegion.Kind.SPAN)) region = span(normalized, answer.regionText());
        if (region == null && rule.region().contains(PetRegion.Kind.NEARBY) && answer.nearby()) region = new PetRegion.Nearby();
        return new Result.Understood(intent, PetSlotCompatibility.sanitize(intent,
            new PetSlots(answer.time(), answer.category(), region, answer.period(), answer.visit())));
    }

    /** The first exact occurrence of the model's region text in the normalized question, else no region. */
    static PetRegion span(String normalized, String regionText) {
        if (regionText == null || regionText.isEmpty()) return null;
        int start = normalized.indexOf(regionText);
        return start < 0 ? null : new PetRegion.Span(start, start + regionText.length());
    }

    static String input(String normalized) {
        return INPUT_FRAME + "{\"text\":" + PetWire.string(normalized) + "}";
    }
}
