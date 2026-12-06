package com.pinpop.savedplacecard.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class SavedPlaceCardContractFixtureTest {

	@Test
	void backendAcceptsTheCanonicalRequestFixture() {
		MockHttpServletRequest request = new MockHttpServletRequest(
				"POST", "/api/v1/saved-place-cards/batch");
		request.setContentType("application/json");
		request.setContent(fixtureBytes("request-valid.json"));

		SavedPlaceCardRequestDecoder.Result decoded =
				SavedPlaceCardRequestDecoder.decode(request);

		assertThat(decoded).isInstanceOf(SavedPlaceCardRequestDecoder.Accepted.class);
		SavedPlaceCardRequestDecoder.Request value =
				((SavedPlaceCardRequestDecoder.Accepted) decoded).request();
		assertThat(value.selectedCandidateIds()).containsExactly("kc-1-1", "kc-2-1");
	}

	@Test
	void backendEmitsTheCanonicalResponseAndProblemFixturesByteForByte() {
		ResponseEntity<byte[]> success = SavedPlaceCardHttpResponses.success(
				new SavePlaceCardBatchResult.Saved(List.of(
						new SavePlaceCardBatchResult.Item(0,
								UUID.fromString("10000000-0000-4000-8000-000000000148"),
								SavePlaceCardBatchResult.Outcome.CREATED, 1),
						new SavePlaceCardBatchResult.Item(1,
								UUID.fromString("20000000-0000-4000-8000-000000000148"),
								SavePlaceCardBatchResult.Outcome.SOURCE_ATTACHED,
								9_007_199_254_740_991L))));
		assertThat(json(success)).isEqualTo(fixture("response-valid.json"));

		assertThat(json(SavedPlaceCardHttpResponses.problem(
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_PROOF_INVALID)))
				.isEqualTo(fixture("problem-proof-invalid.json"));
		assertThat(json(SavedPlaceCardHttpResponses.problem(
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE)))
				.isEqualTo(fixture("problem-unavailable.json"));
	}

	@Test
	void canonicalResponseFixtureContainsNoPrivatePayload() {
		assertThat(new String(fixtureBytes("response-valid.json"), StandardCharsets.UTF_8))
				.doesNotContain("userId", "sourceId", "providerPlaceId", "requestId");
	}

	private static String json(ResponseEntity<byte[]> response) {
		return new String(response.getBody(), StandardCharsets.UTF_8);
	}

	private static String fixture(String name) {
		return new String(fixtureBytes(name), StandardCharsets.UTF_8).stripTrailing();
	}

	private static byte[] fixtureBytes(String name) {
		try {
			return SavedPlaceCardContractFixtureTest.class.getClassLoader()
					.getResourceAsStream("saved-place-card/contract/" + name).readAllBytes();
		}
		catch (Exception exception) {
			throw new IllegalStateException(exception);
		}
	}
}
