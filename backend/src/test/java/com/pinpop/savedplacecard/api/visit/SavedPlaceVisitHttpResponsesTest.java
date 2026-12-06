package com.pinpop.savedplacecard.api.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class SavedPlaceVisitHttpResponsesTest {

	private static final UUID PLAN =
			UUID.fromString("20000000-0000-4000-8000-000000000190");

	@Test
	void encodesPlanVisitAndStateWithExactOrderHeadersAndMicroseconds() {
		var plan = SavedPlaceVisitHttpResponses.plan(
				new SavedPlaceVisitMutationResult.PlanSaved(
						PLAN, LocalDate.parse("2030-01-02"), 3));
		assertThat(text(plan.getBody())).isEqualTo(
				"{\"schemaVersion\":\"pinpop-saved-place-visit-plan.v1\",\"plan\":{"
						+ "\"planId\":\"20000000-0000-4000-8000-000000000190\","
						+ "\"status\":\"SCHEDULED\",\"plannedForDate\":\"2030-01-02\","
						+ "\"revision\":3}}");
		assertThat(plan.getHeaders().get(HttpHeaders.ETAG))
				.containsExactly("\"ppvp1.20000000-0000-4000-8000-000000000190.3\"");
		assertSecurityHeaders(plan.getHeaders(), plan.getBody().length);

		var visit = SavedPlaceVisitHttpResponses.visit(
				new SavedPlaceVisitMutationResult.VisitRecorded(
						UUID.fromString("30000000-0000-4000-8000-000000000190"),
						2, Instant.parse("2030-01-02T03:04:05.123456Z"), 4L));
		assertThat(text(visit.getBody())).isEqualTo(
				"{\"schemaVersion\":\"pinpop-saved-place-visit-record.v1\",\"visit\":{"
						+ "\"visitId\":\"30000000-0000-4000-8000-000000000190\","
						+ "\"visitCount\":2,\"lastVisitedAt\":\"2030-01-02T03:04:05.123456Z\","
						+ "\"executionStatus\":\"VISITED\",\"completedPlanRevision\":4}}");
		assertThat(visit.getHeaders().get(HttpHeaders.ETAG)).isNull();

		var state = SavedPlaceVisitHttpResponses.state(new SavedPlaceVisitStateResult.Found(
				new SavedPlaceVisitStateResult.State(
						SavedPlaceVisitStateResult.ExecutionStatus.THIS_WEEK, 0, null,
						LocalDate.parse("2030-01-02"),
						new SavedPlaceVisitStateResult.ActivePlan(
								PLAN, LocalDate.parse("2030-01-02"), 3))));
		assertThat(text(state.getBody())).isEqualTo(
				"{\"schemaVersion\":\"pinpop-saved-place-visit-state.v1\","
						+ "\"executionStatus\":\"THIS_WEEK\",\"visitCount\":0,"
						+ "\"lastVisitedAt\":null,\"nextPlannedForDate\":\"2030-01-02\","
						+ "\"activePlan\":{\"planId\":\"20000000-0000-4000-8000-000000000190\","
						+ "\"status\":\"SCHEDULED\",\"plannedForDate\":\"2030-01-02\","
						+ "\"revision\":3}}");
	}

	@Test
	void everyProblemUsesTheClosedMatrixAndNeverAddsEtagOrLocation() {
		for (SavedPlaceVisitProblemCode code : SavedPlaceVisitProblemCode.values()) {
			var response = SavedPlaceVisitHttpResponses.problem(code);
			assertThat(response.getStatusCode().value()).isEqualTo(code.status());
			assertThat(text(response.getBody())).isEqualTo(
					"{\"type\":\"https://pinpop.example/problems/saved-place-visit\","
							+ "\"title\":\"Saved place visit request failed\","
							+ "\"status\":" + code.status() + ",\"code\":\"" + code.name()
							+ "\",\"retryable\":" + code.retryable() + "}");
			assertThat(response.getHeaders().get(HttpHeaders.ETAG)).isNull();
			assertThat(response.getHeaders().get(HttpHeaders.LOCATION)).isNull();
			assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE))
					.isEqualTo("application/problem+json");
			assertSecurityHeaders(response.getHeaders(), response.getBody().length);
		}
	}

	@Test
	void everyClosedSuccessVariantIsTotalCanonicalAndBelowTheResponseCap() {
		var cancelled = SavedPlaceVisitHttpResponses.plan(
				new SavedPlaceVisitMutationResult.PlanCancelled(
						PLAN, LocalDate.parse("9999-12-31"),
						SavedPlaceVisitMutationResult.JS_SAFE_MAX));
		var withoutPlan = SavedPlaceVisitHttpResponses.visit(
				new SavedPlaceVisitMutationResult.VisitRecorded(
						UUID.fromString("ffffffff-ffff-4fff-bfff-ffffffffffff"),
						SavedPlaceVisitMutationResult.JS_SAFE_MAX,
						Instant.parse("9999-12-31T23:59:59.999999Z"), null));
		var pending = SavedPlaceVisitHttpResponses.state(
				new SavedPlaceVisitStateResult.Found(
						new SavedPlaceVisitStateResult.State(
								SavedPlaceVisitStateResult.ExecutionStatus.PENDING,
								0, null, null, null)));
		var visited = SavedPlaceVisitHttpResponses.state(
				new SavedPlaceVisitStateResult.Found(
						new SavedPlaceVisitStateResult.State(
								SavedPlaceVisitStateResult.ExecutionStatus.VISITED,
								SavedPlaceVisitMutationResult.JS_SAFE_MAX,
								Instant.parse("9999-12-31T23:59:59.999999Z"),
								null, null)));

		for (var response : java.util.List.of(cancelled, withoutPlan, pending, visited)) {
			assertThat(response.getBody()).hasSizeLessThan(4_096);
			assertSecurityHeaders(response.getHeaders(), response.getBody().length);
		}
		assertThat(text(cancelled.getBody())).contains(
				"\"status\":\"CANCELLED\"",
				"\"revision\":9007199254740991");
		assertThat(text(withoutPlan.getBody()))
				.endsWith("\"completedPlanRevision\":null}}");
		assertThat(text(pending.getBody())).isEqualTo(
				"{\"schemaVersion\":\"pinpop-saved-place-visit-state.v1\","
						+ "\"executionStatus\":\"PENDING\",\"visitCount\":0,"
						+ "\"lastVisitedAt\":null,\"nextPlannedForDate\":null,"
						+ "\"activePlan\":null}");
		assertThat(text(visited.getBody())).contains(
				"\"executionStatus\":\"VISITED\"",
				"\"visitCount\":9007199254740991");
	}

	private static void assertSecurityHeaders(HttpHeaders headers, int length) {
		assertThat(headers.getFirst(HttpHeaders.CACHE_CONTROL))
				.isEqualTo("private, no-store, max-age=0");
		assertThat(headers.getFirst(HttpHeaders.PRAGMA)).isEqualTo("no-cache");
		assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
		assertThat(headers.getContentLength()).isEqualTo(length);
	}

	private static String text(byte[] body) {
		return new String(body, StandardCharsets.UTF_8);
	}
}
