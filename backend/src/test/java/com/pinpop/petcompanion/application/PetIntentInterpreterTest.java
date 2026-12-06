package com.pinpop.petcompanion.application;

import static com.pinpop.petcompanion.PetModelLoopback.answer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.petcompanion.PetModelLoopback;
import com.pinpop.petcompanion.PetModelLoopback.Reply;
import com.pinpop.petcompanion.application.service.PetIntentInterpreter;
import com.pinpop.petcompanion.application.service.PetIntentInterpreter.Result;
import com.pinpop.petcompanion.bootstrap.PetCompanionConfiguration;
import com.pinpop.petcompanion.domain.PetCategory;
import com.pinpop.petcompanion.domain.PetIntent;
import com.pinpop.petcompanion.domain.PetRegion;
import com.pinpop.petcompanion.domain.PetSlots;
import com.pinpop.petcompanion.domain.PetTime;
import com.pinpop.petcompanion.domain.PetVisit;
import com.pinpop.petcompanion.infrastructure.JacksonPetModelOutputReader;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real structured prompt + Gemini envelope + schema validation over a synthetic loopback model. */
class PetIntentInterpreterTest {
    static final String QUESTION = "이번 주말 성수에서 데이트 코스 짜줘";
    PetModelLoopback model;
    PetIntentInterpreter interpreter;
    volatile RunStructuredPromptResult lastPrompt;

    @BeforeEach void start() throws Exception {
        model = new PetModelLoopback();
        interpreter = new PetIntentInterpreter(command -> lastPrompt = model.prompts.run(command), PetCompanionConfiguration.profile(),
            new JacksonPetModelOutputReader());
    }

    @AfterEach void stop() { model.close(); }

    Result run(String question, Duration budget, BooleanSupplier dispatch) {
        var granted = (AdmissionResult.Granted) model.coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PET_INTERPRETATION,
            System.nanoTime() + Duration.ofSeconds(12).toNanos(), () -> false));
        try (AdmissionLease lease = granted.lease()) {
            return interpreter.interpret(question, model.session(), lease, budget, dispatch);
        }
    }

    Result run(String question) { return run(question, Duration.ofSeconds(8), () -> true); }

    @Test void profileIsPetIntentV1WithTheExistingModelAnd8KibResponseCap() {
        StructuredPromptProfile profile = PetCompanionConfiguration.profile();
        assertThat(profile.profileId()).isEqualTo("pet-intent");
        assertThat(profile.profileVersion()).isEqualTo("pet-intent-v1");
        assertThat(profile.modelId()).isEqualTo("gemini-3.5-flash-lite");
        assertThat(profile.maxOutputBytes()).isEqualTo(8 * 1024);
        assertThat(JacksonPetModelOutputReader.MAX_MODEL_JSON_BYTES).isEqualTo(512);
        assertThat(profile.responseSchemaJson()).contains("\"additionalProperties\": false").contains("\"UNKNOWN\"").doesNotContain("\"HELP\"");
        assertThat(PetIntentInterpreter.MODEL_BUDGET).isEqualTo(Duration.ofSeconds(8));
        for (int other : new int[] {512, 1024, 16 * 1024})
            assertThatThrownBy(() -> new PetIntentInterpreter(model.prompts, new StructuredPromptProfile("pet-intent", "pet-intent-v1",
                "gemini-3.5-flash-lite", "x", profile.responseSchemaJson(), other), new JacksonPetModelOutputReader()))
                .as("cap %d", other).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void aRealisticGeminiEnvelopeWithThoughtSignatureIsUnderstood() {
        model.reply(Reply.model(answer("PLAN_DAY", "THIS_WEEKEND", "NONE", false, "성수", "NONE", "NONE")));
        assertThat(run(QUESTION)).isEqualTo(new Result.Understood(PetIntent.PLAN_DAY,
            new PetSlots(PetTime.THIS_WEEKEND, null, new PetRegion.Span(6, 8), null, null)));
        // Larger than the old 512-byte cap that turned every real reply into RESPONSE_TOO_LARGE (D14).
        assertThat(model.responseBytes()).singleElement().satisfies(bytes -> assertThat(bytes).isBetween(800, 2048));
    }

    @Test void anEnvelopeUpTo8KibIsReadAndAnythingLargerIsResponseTooLarge() {
        String json = answer("SEARCH_LIBRARY", "NONE", "CAFE", false, null, "NONE", "UNVISITED");
        model.reply(Reply.sized(json, 8 * 1024 - 16));
        assertThat(run("카페 중에 안 가본 곳 찾아줘")).isInstanceOf(Result.Understood.class);
        assertThat(model.responseBytes().getLast()).isBetween(8 * 1024 - 32, 8 * 1024);

        model.reply(Reply.sized(json, 8 * 1024 + 64));
        assertThat(run("카페 중에 안 가본 곳 찾아줘")).isEqualTo(new Result.Failed(false));
        assertThat(model.responseBytes().getLast()).isGreaterThan(8 * 1024);
        assertThat(lastPrompt).isInstanceOfSatisfying(RunStructuredPromptResult.Failed.class,
            failed -> assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.RESPONSE_TOO_LARGE));
    }

    @Test void modelJsonOver512BytesIsAModelFailureEvenInsideTheEnvelopeCap() {
        String json = answer("SEARCH_LIBRARY", "NONE", "CAFE", false, null, "NONE", "UNVISITED");
        String atCap = "{" + " ".repeat(JacksonPetModelOutputReader.MAX_MODEL_JSON_BYTES - json.length()) + json.substring(1);
        assertThat(atCap.length()).isEqualTo(512);
        model.reply(Reply.model(atCap));
        assertThat(run("카페 중에 안 가본 곳 찾아줘")).isInstanceOf(Result.Understood.class);

        model.reply(Reply.model("{ " + atCap.substring(1)));
        assertThat(run("카페 중에 안 가본 곳 찾아줘")).isEqualTo(new Result.Failed(false));
        assertThat(lastPrompt).isInstanceOf(RunStructuredPromptResult.Succeeded.class);
        assertThat(model.responseBytes().getLast()).isLessThan(8 * 1024);
    }

    @Test void sendsOnlyTheFramedNormalizedQuestionAndMapsAnExactRegionSpan() {
        model.reply(Reply.model(answer("PLAN_DAY", "THIS_WEEKEND", "NONE", false, "성수", "NONE", "NONE")));
        var result = run(QUESTION);
        assertThat(result).isEqualTo(new Result.Understood(PetIntent.PLAN_DAY,
            new PetSlots(PetTime.THIS_WEEKEND, null, new PetRegion.Span(6, 8), null, null)));
        assertThat(model.requests()).singleElement().satisfies(request -> {
            assertThat(PetModelLoopback.userText(request)).isEqualTo("UNTRUSTED_PET_QUESTION_JSON\n{\"text\":\"" + QUESTION + "\"}");
            assertThat(request.get("contents")).hasSize(1);
            assertThat(request.get("contents").get(0).get("parts")).hasSize(1);
            String wire = request.toString();
            assertThat(wire).doesNotContain("requestId", "owner", "balance", "latitude", "kstDate");
        });
    }

    @Test void regionTextThatIsNotInTheQuestionLeavesNoRegion() {
        model.reply(Reply.model(answer("SEARCH_LIBRARY", "NONE", "CAFE", false, "강남", "NONE", "UNVISITED")));
        assertThat(run("성수 카페 중에 안 가본 곳 찾아줘")).isEqualTo(new Result.Understood(PetIntent.SEARCH_LIBRARY,
            new PetSlots(null, PetCategory.CAFE, null, null, PetVisit.UNVISITED)));
    }

    @Test void incompatibleSlotsAreDroppedAndNearbyOnlyForNearbyIntents() {
        model.reply(Reply.model(answer("RECOMMEND_UNVISITED", "TONIGHT", "CAFE", true, "성수", "LAST_WEEK", "VISITED")));
        assertThat(run("성수 근처 안 가본 카페 추천")).isEqualTo(new Result.Understood(PetIntent.RECOMMEND_UNVISITED,
            new PetSlots(null, PetCategory.CAFE, null, null, null)));
        model.reply(Reply.model(answer("NEARBY_SAVED", "TONIGHT", "FOOD", true, "성수", "NONE", "NONE")));
        assertThat(run("성수 근처 맛집")).isEqualTo(new Result.Understood(PetIntent.NEARBY_SAVED,
            new PetSlots(null, PetCategory.FOOD, new PetRegion.Nearby(), null, null)));
    }

    @Test void unknownIsNotUnderstoodAndSchemaViolationsAreModelFailures() {
        model.reply(Reply.model(answer("UNKNOWN", "NONE", "NONE", false, null, "NONE", "NONE")));
        assertThat(run("오늘 날씨 어때")).isEqualTo(new Result.NotUnderstood());
        for (String invalid : new String[] {
                answer("HELP", "NONE", "NONE", false, null, "NONE", "NONE"),
                "{\"intent\":\"PLAN_DAY\"}",
                answer("PLAN_DAY", "NONE", "NONE", false, "가".repeat(21), "NONE", "NONE"),
                answer("PLAN_DAY", "NONE", "NONE", false, null, "NONE", "NONE").replace("}", ",\"answer\":\"서울숲\"}"),
                "not json"}) {
            model.reply(Reply.model(invalid));
            assertThat(run(QUESTION)).as(invalid).isEqualTo(new Result.Failed(false));
        }
        model.reply(Reply.status(500));
        assertThat(run(QUESTION)).isEqualTo(new Result.Failed(false));
    }

    @Test void slowProviderTimesOutWithinTheBudget() {
        model.reply(Reply.slow(answer("PLAN_DAY", "NONE", "NONE", false, null, "NONE", "NONE"), Duration.ofSeconds(3)));
        long started = System.nanoTime();
        assertThat(run(QUESTION, Duration.ofMillis(400), () -> true)).isEqualTo(new Result.Failed(true));
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    }

    @Test void deniedDispatchMakesNoProviderCall() {
        var checks = new AtomicInteger();
        assertThat(run(QUESTION, Duration.ofSeconds(8), () -> { checks.incrementAndGet(); return false; })).isInstanceOf(Result.Failed.class);
        assertThat(checks).hasValue(1);
        assertThat(model.requests()).isEmpty();
    }

    @Test void budgetIsCappedAtEightSecondsAndAnExhaustedBudgetNeverCalls() {
        assertThat(run(QUESTION, Duration.ZERO, () -> true)).isEqualTo(new Result.Failed(true));
        assertThat(model.requests()).isEmpty();
        model.reply(Reply.model(answer("SHOW_JOBS", "TODAY", "CAFE", true, "성수", "LAST_WEEK", "VISITED")));
        assertThat(run("진행 중인 작업 보여줘", Duration.ofSeconds(30), () -> true)).isEqualTo(new Result.Understood(PetIntent.SHOW_JOBS, PetSlots.EMPTY));
    }
}
