package com.pinpop.petcompanion.application;

import static com.pinpop.petcompanion.PetModelLoopback.answer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import com.pinpop.opsobservability.bootstrap.ProductionMetricsTestRegistry;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.petcompanion.FakePetAcorns;
import com.pinpop.petcompanion.PetModelLoopback;
import com.pinpop.petcompanion.PetModelLoopback.Reply;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase.Code;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase.Rejected;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase.Request;
import com.pinpop.petcompanion.application.port.out.PetInterpretationMetrics;
import com.pinpop.petcompanion.application.service.PetIntentInterpreter;
import com.pinpop.petcompanion.application.service.PetInterpretationService;
import com.pinpop.petcompanion.bootstrap.PetCompanionConfiguration;
import com.pinpop.petcompanion.infrastructure.JacksonPetModelOutputReader;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PetInterpretationServiceTest {
    static final UUID OWNER = UUID.fromString("11111111-2222-4333-8444-555555555555");
    static final String QUESTION = "이번 주말 성수에서 데이트 코스 짜줘";
    static final PetInterpretationService.Settings ON = new PetInterpretationService.Settings(true, true, true);

    PetModelLoopback model;
    FakePetAcorns acorns;
    AtomicInteger budgetCalls;
    volatile boolean budgetAccepts;
    List<String> metrics;

    @BeforeEach void start() throws Exception {
        model = new PetModelLoopback();
        acorns = new FakePetAcorns();
        budgetCalls = new AtomicInteger();
        budgetAccepts = true;
        metrics = new ArrayList<>();
    }

    @AfterEach void stop() { model.close(); }

    PetInterpretationService service(PetInterpretationService.Settings settings, Supplier<PetAcornUseCase> ledger,
            Supplier<CheckModelInferenceReadinessUseCase> readiness, PetInterpretationMetrics sink) {
        PaidProviderBudgetReservation budget = operation -> {
            budgetCalls.incrementAndGet();
            assertThat(operation).isEqualTo(PaidExtractionOperation.PET_INTERPRETATION);
            return new PaidProviderBudgetReservation.Reservation(budgetAccepts, 60);
        };
        return new PetInterpretationService(settings, ledger, readiness, model::coordinator, () -> budget,
            new PetIntentInterpreter(model.prompts, PetCompanionConfiguration.profile(), new JacksonPetModelOutputReader()), sink, System::nanoTime);
    }

    PetInterpretationService service() {
        return service(ON, () -> acorns, () -> model.readiness, (outcome, reason, nanos) -> metrics.add(outcome + ":" + reason));
    }

    static Request request(String text) { return new Request(UUID.randomUUID(), text); }

    static String body(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }

    @Test void everyClosedGateConditionAnswers503WithoutTouchingTheLedgerOrModel() {
        CheckModelInferenceReadinessUseCase notReady = () -> new ModelInferenceReadiness.NotReady(ModelInferenceReadiness.NotReady.Reason.DISABLED);
        var closed = List.of(
            service(new PetInterpretationService.Settings(false, true, true), () -> acorns, () -> model.readiness, PetInterpretationMetrics.NONE),
            service(new PetInterpretationService.Settings(true, false, true), () -> acorns, () -> model.readiness, PetInterpretationMetrics.NONE),
            service(new PetInterpretationService.Settings(true, true, false), () -> acorns, () -> model.readiness, PetInterpretationMetrics.NONE),
            service(ON, () -> acorns, () -> notReady, PetInterpretationMetrics.NONE),
            service(ON, () -> acorns, () -> null, PetInterpretationMetrics.NONE));
        for (var service : closed) {
            assertThatThrownBy(() -> service.interpret(OWNER, () -> request(QUESTION))).isInstanceOfSatisfying(Rejected.class,
                rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
            assertThatThrownBy(() -> service.quota(OWNER, () -> { })).isInstanceOfSatisfying(Rejected.class,
                rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
        }
        assertThat(acorns.calls).isEmpty();
        assertThat(acorns.readyChecks).hasValue(0);
        // The gate answers before the request is decoded or prechecked.
        for (var service : closed) {
            assertThatThrownBy(() -> service.interpret(OWNER, () -> { throw new AssertionError("decoded while closed"); }))
                .isInstanceOfSatisfying(Rejected.class, rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
            assertThatThrownBy(() -> service.quota(OWNER, () -> { throw new AssertionError("prechecked while closed"); }))
                .isInstanceOfSatisfying(Rejected.class, rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
        }
        // No ledger bean (the state of this work): 503 before any database-backed call.
        var absent = service(ON, () -> null, () -> model.readiness, PetInterpretationMetrics.NONE);
        assertThatThrownBy(() -> absent.interpret(OWNER, () -> request(QUESTION))).isInstanceOfSatisfying(Rejected.class,
            rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
        acorns.ready = false;
        assertThatThrownBy(() -> service().interpret(OWNER, () -> request(QUESTION))).isInstanceOf(Rejected.class);
        assertThat(acorns.calls).isEmpty();
        assertThat(model.requests()).isEmpty();
        assertThat(budgetCalls).hasValue(0);
    }

    @Test void understoodQuestionIsChargedThroughTheExactOrder() {
        model.reply(Reply.model(answer("PLAN_DAY", "THIS_WEEKEND", "NONE", false, "성수", "NONE", "NONE")));
        var id = UUID.randomUUID();
        String json = body(service().interpret(OWNER, () -> new Request(id, "  이번 주말\t성수에서   데이트 코스 짜줘 ")));
        assertThat(acorns.calls).containsExactly("reserve", "dispatch", "settle:ANSWERED");
        assertThat(budgetCalls).hasValue(1);
        assertThat(json).isEqualTo("{\"schemaVersion\":\"pet-interpretation.v1\",\"policyVersion\":\"pet-intent-v1\",\"requestId\":\"" + id
            + "\",\"kstDate\":\"2026-11-20\",\"outcome\":\"UNDERSTOOD\",\"intent\":\"PLAN_DAY\",\"slots\":{\"time\":\"THIS_WEEKEND\",\"category\":null,"
            + "\"region\":{\"kind\":\"SPAN\",\"start\":6,\"end\":8},\"period\":null,\"visit\":null},\"charge\":{\"status\":\"CHARGED\",\"amount\":10},"
            + "\"balance\":118,\"used\":1,\"dailyLimit\":10}");
        assertThat(PetModelLoopback.userText(model.requests().getFirst())).isEqualTo("UNTRUSTED_PET_QUESTION_JSON\n{\"text\":\"" + QUESTION + "\"}");
        assertThat(json).doesNotContain(OWNER.toString(), "성수");
        assertThat(metrics).containsExactly("CHARGED:NONE");
    }

    @Test void everyPostChargeFailureIsA200RefundWithTheClosedReason() {
        model.reply(Reply.model(answer("UNKNOWN", "NONE", "NONE", false, null, "NONE", "NONE")));
        assertThat(body(service().interpret(OWNER, () -> request(QUESTION)))).contains("\"outcome\":\"NOT_UNDERSTOOD\"", "\"intent\":null", "\"slots\":null",
            "{\"status\":\"REFUNDED\",\"amount\":0,\"reason\":\"NOT_UNDERSTOOD\",\"refundBlocked\":null}", "\"balance\":128", "\"used\":1");
        model.reply(Reply.model("{\"intent\":\"PLAN_DAY\"}"));
        assertThat(body(service().interpret(OWNER, () -> request(QUESTION)))).contains("\"outcome\":\"FAILED\"", "\"reason\":\"MODEL_FAILED\"");
        model.reply(Reply.status(503));
        assertThat(body(service().interpret(OWNER, () -> request(QUESTION)))).contains("\"reason\":\"MODEL_FAILED\"");
        assertThat(acorns.used).isEqualTo(3);
        acorns.dispatchAllowed = false;
        int before = model.requests().size();
        assertThat(body(service().interpret(OWNER, () -> request(QUESTION)))).contains("\"reason\":\"UNAVAILABLE\"", "\"used\":3");
        assertThat(model.requests()).hasSize(before);
        acorns.dispatchAllowed = true;
        budgetAccepts = false;
        assertThat(body(service().interpret(OWNER, () -> request(QUESTION)))).contains("\"reason\":\"UNAVAILABLE\"");
        assertThat(acorns.calls.subList(acorns.calls.size() - 2, acorns.calls.size())).containsExactly("reserve", "settle:REFUNDED:UNAVAILABLE");
        assertThat(model.requests()).hasSize(before);
        assertThat(acorns.balance).isEqualTo(128);
        assertThat(metrics).containsExactly("REFUNDED:NOT_UNDERSTOOD", "REFUNDED:MODEL_FAILED", "REFUNDED:MODEL_FAILED",
            "REFUNDED:UNAVAILABLE", "REFUNDED:UNAVAILABLE");
    }

    @Test void slowModelIsRefundedAsTimeoutWithinTheServerDeadline() {
        model.reply(Reply.slow(answer("PLAN_DAY", "NONE", "NONE", false, null, "NONE", "NONE"), Duration.ofSeconds(11)));
        long started = System.nanoTime();
        assertThat(body(service().interpret(OWNER, () -> request(QUESTION)))).contains("\"reason\":\"MODEL_TIMEOUT\"");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(PetInterpretationService.DEADLINE);
    }

    @Test void ledgerRejectionsMapToTheClosedErrorUnionWithoutModelOrBudget() {
        var service = service();
        acorns.balance = 7;
        assertThatThrownBy(() -> service.interpret(OWNER, () -> request(QUESTION))).isInstanceOfSatisfying(Rejected.class, rejected -> {
            assertThat(rejected.code()).isEqualTo(Code.INSUFFICIENT_ACORNS);
            assertThat(rejected.balance()).isEqualTo(7);
        });
        acorns.balance = 128;
        acorns.used = 10;
        assertThatThrownBy(() -> service.interpret(OWNER, () -> request(QUESTION))).isInstanceOfSatisfying(Rejected.class, rejected -> {
            assertThat(rejected.code()).isEqualTo(Code.PET_DAILY_LIMIT);
            assertThat(rejected.resetsAt()).isEqualTo(FakePetAcorns.RESETS);
        });
        acorns.used = 0;
        for (var code : PetAcornUseCase.Code.values()) {
            if (code == PetAcornUseCase.Code.INSUFFICIENT_ACORNS || code == PetAcornUseCase.Code.PET_DAILY_LIMIT) continue;
            acorns.reserveFailure = new PetAcornUseCase.Rejected(code);
            Code expected = code == PetAcornUseCase.Code.ACCOUNT_INACTIVE ? Code.PET_UNAVAILABLE : Code.valueOf(code.name());
            assertThatThrownBy(() -> service.interpret(OWNER, () -> request(QUESTION))).isInstanceOfSatisfying(Rejected.class,
                rejected -> assertThat(rejected.code()).isEqualTo(expected));
        }
        acorns.reserveFailure = new PetAcornUseCase.Rejected(PetAcornUseCase.Code.PET_DAILY_LIMIT, -1, java.time.Instant.parse("2026-11-20T14:59:59Z"));
        assertThatThrownBy(() -> service.interpret(OWNER, () -> request(QUESTION))).isInstanceOfSatisfying(Rejected.class,
            rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
        acorns.reserveFailure = new PetAcornUseCase.Unavailable();
        assertThatThrownBy(() -> service.interpret(OWNER, () -> request(QUESTION))).isInstanceOfSatisfying(Rejected.class,
            rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
        assertThat(model.requests()).isEmpty();
        assertThat(budgetCalls).hasValue(0);
        assertThat(metrics).startsWith("REJECTED:INSUFFICIENT_ACORNS", "REJECTED:PET_DAILY_LIMIT");
    }

    @Test void invalidQuestionsAreRejectedBeforeAnyMoneyAndReplayReturnsTheStoredBody() {
        for (String text : new String[] {"", "   ", "카페​", "가".repeat(201)}) {
            assertThatThrownBy(() -> service().interpret(OWNER, () -> request(text))).isInstanceOfSatisfying(Rejected.class,
                rejected -> assertThat(rejected.code()).isEqualTo(Code.INVALID_REQUEST));
        }
        assertThat(acorns.calls).isEmpty();
        model.reply(Reply.model(answer("SHOW_JOBS", "NONE", "NONE", false, null, "NONE", "NONE")));
        var id = UUID.randomUUID();
        byte[] first = service().interpret(OWNER, () -> new Request(id, "진행 중인 작업 보여줘"));
        byte[] replay = service().interpret(OWNER, () -> new Request(id, "  진행 중인   작업 보여줘"));
        assertThat(replay).isEqualTo(first);
        assertThat(model.requests()).hasSize(1);
        assertThatThrownBy(() -> service().interpret(OWNER, () -> new Request(id, "다른 질문"))).isInstanceOfSatisfying(Rejected.class,
            rejected -> assertThat(rejected.code()).isEqualTo(Code.IDEMPOTENCY_KEY_REUSED));
    }

    @Test void settlementFailureIsUnavailableAndLeavesTheReservationToExpire() {
        acorns.settleFailure = new PetAcornUseCase.Unavailable();
        model.reply(Reply.model(answer("SHOW_JOBS", "NONE", "NONE", false, null, "NONE", "NONE")));
        assertThatThrownBy(() -> service().interpret(OWNER, () -> request("진행 중인 작업"))).isInstanceOfSatisfying(Rejected.class,
            rejected -> assertThat(rejected.code()).isEqualTo(Code.PET_UNAVAILABLE));
        assertThat(acorns.calls).containsExactly("reserve", "dispatch", "settle:ANSWERED");
    }

    @Test void quotaIsTheExactWireAndExpiredReservationsRenderAsRefundedFailures() {
        assertThat(body(service().quota(OWNER, () -> { }))).isEqualTo("{\"schemaVersion\":\"pet-quota.v1\",\"kstDate\":\"2026-11-20\",\"price\":10,"
            + "\"dailyLimit\":10,\"used\":0,\"inFlight\":false,\"balance\":128,\"resetsAt\":\"2026-11-20T15:00:00Z\"}");
        var captured = new java.util.concurrent.atomic.AtomicReference<PetAcornUseCase.TerminalRenderer>();
        acorns.reserveFailure = null;
        var spy = new FakePetAcorns() {
            @Override public synchronized Reservation reserve(Reserve command) { captured.set(command.renderer()); return super.reserve(command); }
        };
        model.reply(Reply.model(answer("SHOW_JOBS", "NONE", "NONE", false, null, "NONE", "NONE")));
        service(ON, () -> spy, () -> model.readiness, PetInterpretationMetrics.NONE).interpret(OWNER, () -> request("진행 중인 작업"));
        var stale = UUID.randomUUID();
        assertThat(body(captured.get().render(new PetAcornUseCase.Settled(stale, FakePetAcorns.DAY, PetAcornUseCase.Outcome.REFUNDED,
            PetAcornUseCase.RefundReason.EXPIRED, true, 2147483640L, 3)))).contains("\"requestId\":\"" + stale + "\"", "\"outcome\":\"FAILED\"",
            "\"reason\":\"EXPIRED\",\"refundBlocked\":\"BALANCE_LIMIT\"");
    }

    @Test void everyRejectionCodeHasAClosedMetricReason() {
        for (Code code : Code.values()) assertThat(PetInterpretationMetrics.Reason.valueOf(code.name())).isNotNull();
    }

    @Test void metricsCarryOnlyClosedOutcomeAndReasonTagsThroughTheProductionFilter() {
        var registry = ProductionMetricsTestRegistry.filtered(new SimpleMeterRegistry());
        var bootstrapMetrics = new com.pinpop.petcompanion.bootstrap.PetCompanionMetricsProbe(registry);
        model.reply(Reply.model(answer("UNKNOWN", "NONE", "NONE", false, null, "NONE", "NONE")));
        service(ON, () -> acorns, () -> model.readiness, bootstrapMetrics.metrics()).interpret(OWNER, () -> request(QUESTION));
        acorns.balance = 3;
        assertThatThrownBy(() -> service(ON, () -> acorns, () -> model.readiness, bootstrapMetrics.metrics()).interpret(OWNER, () -> request(QUESTION)))
            .isInstanceOf(Rejected.class);
        assertThat(registry.get("pinpop.pet.interpretation").tags("outcome", "refunded", "reason", "NOT_UNDERSTOOD").counter().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.pet.interpretation").tags("outcome", "rejected", "reason", "INSUFFICIENT_ACORNS").counter().count()).isEqualTo(1);
        assertThat(registry.get("pinpop.pet.interpretation.duration").tags("outcome", "refunded").timer().count()).isEqualTo(1);
        for (Meter meter : registry.getMeters()) {
            if (!meter.getId().getName().startsWith("pinpop.pet.")) continue;
            assertThat(meter.getId().getTags()).extracting(Tag::getKey).isSubsetOf("outcome", "reason");
            assertThat(meter.getId().getTags()).extracting(Tag::getValue).noneMatch(value -> value.contains(OWNER.toString()) || value.contains("성수"));
        }
    }
}
