package com.pinpop.savedplacecard.api.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SavedPlaceVisitRequestDecoderTest {

	private static final String CARD = "1a000000-0000-4000-8000-000000000190";

	private static final String KEY = "01890f2e-b844-4e9f-a4d2-2f9a1a79c03b";

	private static final String PLAN = "2a000000-0000-4000-8000-000000000190";

	@Test
	void acceptsOnlyCanonicalUpsertAndStrongOptionalEtag() {
		MockHttpServletRequest request = json("PUT", "{\"plannedForDate\":\"2030-01-02\"}");
		request.addHeader("Idempotency-Key", KEY);
		request.addHeader("If-Match", "\"ppvp1." + PLAN + ".3\"");

		var decoded = SavedPlaceVisitRequestDecoder.upsert(request, CARD);

		assertThat(decoded).isInstanceOf(SavedPlaceVisitRequestDecoder.Accepted.class);
		var value = ((SavedPlaceVisitRequestDecoder.Accepted<
				SavedPlaceVisitRequestDecoder.UpsertRequest>) decoded).request();
		assertThat(value.cardId().toString()).isEqualTo(CARD);
		assertThat(value.idempotencyKey().toString()).isEqualTo(KEY);
		assertThat(value.plannedForDate().toString()).isEqualTo("2030-01-02");
		assertThat(value.version().planId().toString()).isEqualTo(PLAN);
		assertThat(value.version().revision()).isEqualTo(3);
	}

	@Test
	void rejectsHeaderMultiplicityListsWeakTagsAndNoncanonicalIds() {
		MockHttpServletRequest duplicateKey = json(
				"PUT", "{\"plannedForDate\":\"2030-01-02\"}");
		duplicateKey.addHeader("Idempotency-Key", KEY);
		duplicateKey.addHeader("Idempotency-Key", KEY);
		assertRejected(SavedPlaceVisitRequestDecoder.upsert(duplicateKey, CARD),
				SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);

		for (String etag : new String[] {
				"W/\"ppvp1." + PLAN + ".3\"",
				"\"ppvp1." + PLAN.toUpperCase() + ".3\"",
				"\"ppvp1." + PLAN + ".03\"",
				"\"ppvp1." + PLAN + ".3\", \"ppvp1." + PLAN + ".4\""
		}) {
			MockHttpServletRequest request = json(
					"PUT", "{\"plannedForDate\":\"2030-01-02\"}");
			request.addHeader("Idempotency-Key", KEY);
			request.addHeader("If-Match", etag);
			assertRejected(SavedPlaceVisitRequestDecoder.upsert(request, CARD),
					SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}

		MockHttpServletRequest uppercaseKey = json(
				"PUT", "{\"plannedForDate\":\"2030-01-02\"}");
		uppercaseKey.addHeader("Idempotency-Key", KEY.toUpperCase());
		assertRejected(SavedPlaceVisitRequestDecoder.upsert(uppercaseKey, CARD),
				SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		assertRejected(SavedPlaceVisitRequestDecoder.upsert(
				requestWithKey("PUT", "{\"plannedForDate\":\"2030-01-02\"}"),
				CARD.toUpperCase()), SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
	}

	@Test
	void preservesClosedMediaBodyAndSemanticValidationPrecedence() {
		MockHttpServletRequest unsupported = requestWithKey(
				"PUT", "{\"plannedForDate\":\"2030-01-02\"}");
		unsupported.removeHeader("Content-Type");
		unsupported.addHeader("Content-Type", "application/json; charset=\"UTF-8\"");
		assertRejected(SavedPlaceVisitRequestDecoder.upsert(unsupported, CARD),
				SavedPlaceVisitProblemCode.VISIT_UNSUPPORTED_MEDIA_TYPE);

		MockHttpServletRequest encoded = requestWithKey(
				"PUT", "{\"plannedForDate\":\"2030-01-02\"}");
		encoded.addHeader("Content-Encoding", "gzip");
		assertRejected(SavedPlaceVisitRequestDecoder.upsert(encoded, CARD),
				SavedPlaceVisitProblemCode.VISIT_UNSUPPORTED_MEDIA_TYPE);

		MockHttpServletRequest tooLarge = requestWithKey("PUT", "x".repeat(257));
		assertRejected(SavedPlaceVisitRequestDecoder.upsert(tooLarge, CARD),
				SavedPlaceVisitProblemCode.VISIT_REQUEST_TOO_LARGE);

		for (String invalid : new String[] {
				"", " ", "{\"plannedForDate\":\"2030-01-02\"}{}",
				"{\"plannedForDate\":\"2030-01-02\",\"planned\\u0046orDate\":\"2030-01-03\"}",
				"{\"plannedForDate\":3}", "{\"unknown\":\"2030-01-02\"}"
		}) {
			assertRejected(SavedPlaceVisitRequestDecoder.upsert(
					requestWithKey("PUT", invalid), CARD),
					SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}

		MockHttpServletRequest badDate = requestWithKey(
				"PUT", "{\"plannedForDate\":\"2030-02-30\"}");
		assertRejected(SavedPlaceVisitRequestDecoder.upsert(badDate, CARD),
				SavedPlaceVisitProblemCode.VISIT_PLAN_DATE_INVALID);
	}

	@Test
	void separatesCancelVisitAndStateEnvelopeRules() {
		MockHttpServletRequest cancel = new MockHttpServletRequest("DELETE",
				"/api/v1/saved-place-cards/" + CARD + "/visit-plan");
		cancel.addHeader("Idempotency-Key", KEY);
		var acceptedCancel = SavedPlaceVisitRequestDecoder.cancel(cancel, CARD);
		assertThat(acceptedCancel).isInstanceOf(SavedPlaceVisitRequestDecoder.Accepted.class);
		assertThat(((SavedPlaceVisitRequestDecoder.Accepted<
				SavedPlaceVisitRequestDecoder.CancelRequest>) acceptedCancel)
				.request().version()).isNull();

		MockHttpServletRequest visit = requestWithKey(
				"POST", "{\"completionMethod\":\"LOCATION\"}");
		assertRejected(SavedPlaceVisitRequestDecoder.markVisited(visit, CARD),
				SavedPlaceVisitProblemCode.VISIT_COMPLETION_METHOD_INVALID);
		visit = requestWithKey("POST", "{\"completionMethod\":\"USER_CONFIRMED\"}");
		visit.addHeader("If-Match", "\"ppvp1." + PLAN + ".1\"");
		assertRejected(SavedPlaceVisitRequestDecoder.markVisited(visit, CARD),
				SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);

		MockHttpServletRequest state = new MockHttpServletRequest("GET",
				"/api/v1/saved-place-cards/" + CARD + "/visit-state");
		state.setQueryString("");
		assertRejected(SavedPlaceVisitRequestDecoder.state(state, CARD),
				SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		state = new MockHttpServletRequest("GET",
				"/api/v1/saved-place-cards/" + CARD + "/visit-state");
		state.addHeader("Content-Type", "application/json");
		assertRejected(SavedPlaceVisitRequestDecoder.state(state, CARD),
				SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
	}

	private static MockHttpServletRequest requestWithKey(String method, String body) {
		MockHttpServletRequest request = json(method, body);
		request.addHeader("Idempotency-Key", KEY);
		return request;
	}

	private static MockHttpServletRequest json(String method, String body) {
		String route = "POST".equals(method) ? "/visits" : "/visit-plan";
		MockHttpServletRequest request = new MockHttpServletRequest(method,
				"/api/v1/saved-place-cards/" + CARD + route);
		request.addHeader("Content-Type", "application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static void assertRejected(
			SavedPlaceVisitRequestDecoder.Result<?> result,
			SavedPlaceVisitProblemCode code) {
		assertThat(result).isEqualTo(new SavedPlaceVisitRequestDecoder.Rejected<>(code));
	}
}
