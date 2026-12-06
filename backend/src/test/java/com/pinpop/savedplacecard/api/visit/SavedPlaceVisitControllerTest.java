package com.pinpop.savedplacecard.api.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.savedplacecard.application.port.in.visit.CancelSavedPlaceVisitPlanUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.GetSavedPlaceVisitStateUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.MarkSavedPlaceVisitedUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;
import com.pinpop.savedplacecard.application.port.in.visit.UpsertSavedPlaceVisitPlanUseCase;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

class SavedPlaceVisitControllerTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final String CARD = "1a000000-0000-4000-8000-000000000190";

	private static final String KEY = "01900000-0000-4000-8000-000000000001";

	private static final UUID PLAN =
			UUID.fromString("20000000-0000-4000-8000-000000000190");

	@Test
	void mapsEverySuccessUsingOnlyTheVisitPrincipalOwner() {
		AtomicReference<UUID> observedOwner = new AtomicReference<>();
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("upsert", (UpsertSavedPlaceVisitPlanUseCase) command -> {
			observedOwner.set(command.ownerId());
			return new SavedPlaceVisitMutationResult.PlanSaved(
					PLAN, command.plannedForDate(), 1);
		});
		beans.registerSingleton("cancel", (CancelSavedPlaceVisitPlanUseCase) command -> {
			observedOwner.set(command.ownerId());
			return new SavedPlaceVisitMutationResult.PlanCancelled(
					PLAN, LocalDate.parse("2099-01-02"), 2);
		});
		beans.registerSingleton("visit", (MarkSavedPlaceVisitedUseCase) command -> {
			observedOwner.set(command.ownerId());
			return new SavedPlaceVisitMutationResult.VisitRecorded(
					UUID.fromString("30000000-0000-4000-8000-000000000190"),
					1, Instant.parse("2030-01-02T03:04:05.123456Z"), 3L);
		});
		beans.registerSingleton("state", (GetSavedPlaceVisitStateUseCase) command -> {
			observedOwner.set(command.ownerId());
			return new SavedPlaceVisitStateResult.Found(
					new SavedPlaceVisitStateResult.State(
							SavedPlaceVisitStateResult.ExecutionStatus.PENDING,
							0, null, null, null));
		});
		SavedPlaceVisitController controller = controller(beans, true);

		var upsert = controller.upsert(CARD, upsertRequest(), authentication());
		assertThat(upsert.getStatusCode().value()).isEqualTo(200);
		assertThat(text(upsert.getBody())).contains("\"status\":\"SCHEDULED\"");
		assertThat(observedOwner.get()).isEqualTo(OWNER);

		MockHttpServletRequest cancelRequest = empty("DELETE");
		cancelRequest.addHeader("Idempotency-Key", KEY);
		cancelRequest.addHeader("If-Match", "\"ppvp1." + PLAN + ".1\"");
		var cancel = controller.cancel(CARD, cancelRequest, authentication());
		assertThat(text(cancel.getBody())).contains("\"status\":\"CANCELLED\"");

		MockHttpServletRequest visitRequest = json(
				"POST", "{\"completionMethod\":\"USER_CONFIRMED\"}");
		visitRequest.addHeader("Idempotency-Key", KEY);
		var visit = controller.markVisited(CARD, visitRequest, authentication());
		assertThat(text(visit.getBody())).contains("\"executionStatus\":\"VISITED\"");

		var state = controller.state(CARD, empty("GET"), authentication());
		assertThat(text(state.getBody())).contains("\"executionStatus\":\"PENDING\"");
		assertThat(observedOwner.get()).isEqualTo(OWNER);
	}

    @Test
    void retainedNeutralVisitSuccessKeepsItsExactWrapperAndOriginalCommittedValues() {
        UUID epoch=UUID.randomUUID(),visitId=UUID.randomUUID();
        for(String contract:List.of("neutral-v1","neutral-v2")) {
            var beans=new DefaultListableBeanFactory();
            beans.registerSingleton("visit",(MarkSavedPlaceVisitedUseCase) command->{
                assertThat(command.placeContract()).isEqualTo(contract);
                return new SavedPlaceVisitMutationResult.Neutral(epoch,new SavedPlaceVisitMutationResult.VisitRecorded(
                        visitId,1,Instant.parse("2030-01-02T03:04:05.123456Z"),3L),contract);
            });
            var request=json("POST","{\"completionMethod\":\"USER_CONFIRMED\"}");
            request.addHeader("Idempotency-Key",KEY);request.addHeader("X-PinPop-Place-Contract",contract);
            var response=controller(beans,true).markVisited(CARD,request,authentication());
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(text(response.getBody())).contains(epoch.toString(),visitId.toString(),"2030-01-02T03:04:05.123456Z",
                    "saved-place-visit.neutral."+(contract.equals("neutral-v2")?"v2":"v1"));
        }
    }
	@Test
	void mapsTheEntireMutationFailureSetAndPreservesStaticBeforeAvailability() {
		for (var fixture : List.of(
				new FailureFixture(SavedPlaceVisitMutationResult.Reason.NOT_FOUND,
						SavedPlaceVisitProblemCode.VISIT_NOT_FOUND),
				new FailureFixture(SavedPlaceVisitMutationResult.Reason.PLAN_DATE_INVALID,
						SavedPlaceVisitProblemCode.VISIT_PLAN_DATE_INVALID),
				new FailureFixture(
						SavedPlaceVisitMutationResult.Reason.PLAN_PRECONDITION_REQUIRED,
						SavedPlaceVisitProblemCode.VISIT_PLAN_PRECONDITION_REQUIRED),
				new FailureFixture(SavedPlaceVisitMutationResult.Reason.PLAN_NOT_SCHEDULED,
						SavedPlaceVisitProblemCode.VISIT_PLAN_NOT_SCHEDULED),
				new FailureFixture(SavedPlaceVisitMutationResult.Reason.PLAN_REVISION_CONFLICT,
						SavedPlaceVisitProblemCode.VISIT_PLAN_REVISION_CONFLICT),
				new FailureFixture(SavedPlaceVisitMutationResult.Reason.IDEMPOTENCY_CONFLICT,
						SavedPlaceVisitProblemCode.VISIT_IDEMPOTENCY_CONFLICT),
				new FailureFixture(SavedPlaceVisitMutationResult.Reason.LIMIT_EXHAUSTED,
						SavedPlaceVisitProblemCode.VISIT_LIMIT_EXHAUSTED),
				new FailureFixture(
						SavedPlaceVisitMutationResult.Reason.TEMPORARILY_UNAVAILABLE,
						SavedPlaceVisitProblemCode.VISIT_TEMPORARILY_UNAVAILABLE),
				new FailureFixture(SavedPlaceVisitMutationResult.Reason.INTERNAL,
						SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR))) {
			DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
			beans.registerSingleton("upsert",
					(UpsertSavedPlaceVisitPlanUseCase) command ->
							new SavedPlaceVisitMutationResult.Failed(fixture.reason()));
			var response = controller(beans, true)
					.upsert(CARD, upsertRequest(), authentication());
			assertThat(response.getStatusCode().value()).isEqualTo(fixture.code().status());
			assertThat(text(response.getBody())).contains(
					"\"code\":\"" + fixture.code().name() + "\"");
		}

		var invalid = controller(new DefaultListableBeanFactory(), false)
				.upsert("not-a-uuid", upsertRequest(), authentication());
		assertThat(text(invalid.getBody())).contains("VISIT_REQUEST_INVALID");
		var unavailable = controller(new DefaultListableBeanFactory(), false)
				.upsert(CARD, upsertRequest(), authentication());
		assertThat(text(unavailable.getBody())).contains("VISIT_TEMPORARILY_UNAVAILABLE");
	}

	private static SavedPlaceVisitController controller(
			DefaultListableBeanFactory beans, boolean available) {
		SavedPlaceVisitAvailability availability = new SavedPlaceVisitAvailability() {
			@Override
			public boolean available() {
				return available;
			}

			@Override
			public ReadinessReason reason() {
				return available ? ReadinessReason.READY : ReadinessReason.DISABLED;
			}
		};
		return new SavedPlaceVisitController(
				beans.getBeanProvider(UpsertSavedPlaceVisitPlanUseCase.class),
				beans.getBeanProvider(CancelSavedPlaceVisitPlanUseCase.class),
				beans.getBeanProvider(MarkSavedPlaceVisitedUseCase.class),
				beans.getBeanProvider(GetSavedPlaceVisitStateUseCase.class),
				availability, (operation, outcome, reason, duration) -> { });
	}

	private static MockHttpServletRequest upsertRequest() {
		MockHttpServletRequest request = json(
				"PUT", "{\"plannedForDate\":\"2099-01-02\"}");
		request.addHeader("Idempotency-Key", KEY);
		return request;
	}

	private static MockHttpServletRequest json(String method, String body) {
		MockHttpServletRequest request = empty(method);
		request.addHeader("Content-Type", "application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static MockHttpServletRequest empty(String method) {
		String route = switch (method) {
			case "PUT", "DELETE" -> "/visit-plan";
			case "POST" -> "/visits";
			case "GET" -> "/visit-state";
			default -> throw new IllegalArgumentException("unsupported visit method");
		};
		return new MockHttpServletRequest(method,
				"/api/v1/saved-place-cards/" + CARD + route);
	}

	private static Authentication authentication() {
		return UsernamePasswordAuthenticationToken.authenticated(
				new VisitRequestPrincipal(OWNER), null, List.of());
	}

	private static String text(byte[] body) {
		return new String(body, StandardCharsets.UTF_8);
	}

	private record FailureFixture(
			SavedPlaceVisitMutationResult.Reason reason,
			SavedPlaceVisitProblemCode code) {
	}
}
