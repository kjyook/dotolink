package com.pinpop.savedplacecard.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SavedPlaceCardRequestDecoderTest {

	private static final String VALID_PROOF =
			"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";

	private static final String VALID_KEY =
			"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b";

	@Test
	void acceptsOnlyTheExactRequestAndPreservesSelectionOrder() {
		SavedPlaceCardRequestDecoder.Result result = SavedPlaceCardRequestDecoder.decode(
				json("{\"saveProof\":\"" + VALID_PROOF
						+ "\",\"selectedCandidateIds\":[\"second\",\"first\"],"
						+ "\"idempotencyKey\":\"" + VALID_KEY + "\"}"));

		assertThat(result).isInstanceOf(SavedPlaceCardRequestDecoder.Accepted.class);
		SavedPlaceCardRequestDecoder.Request request =
				((SavedPlaceCardRequestDecoder.Accepted) result).request();
		assertThat(request.saveProof()).isEqualTo(VALID_PROOF);
		assertThat(request.selectedCandidateIds()).containsExactly("second", "first");
		assertThat(request.idempotencyKey()).isEqualTo(VALID_KEY);
	}

	@Test
	void rejectsQueryMediaAndDecodedBodyOverflowWithExactCodes() {
		MockHttpServletRequest query = json(validBody());
		query.setQueryString("owner=forbidden");
		assertRejected(query, SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);

		MockHttpServletRequest missingMedia = new MockHttpServletRequest(
				"POST", "/api/v1/saved-place-cards/batch");
		missingMedia.setContent(validBody().getBytes(StandardCharsets.UTF_8));
		assertRejected(missingMedia,
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE);

		MockHttpServletRequest wrongMedia = json(validBody());
		wrongMedia.setContentType("application/problem+json");
		assertRejected(wrongMedia,
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE);

		MockHttpServletRequest atCap = json(" ".repeat(
				SavedPlaceCardRequestDecoder.BODY_CAP_BYTES));
		assertRejected(atCap, SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);

		MockHttpServletRequest overCap = json(" ".repeat(
				SavedPlaceCardRequestDecoder.BODY_CAP_BYTES + 1));
		assertRejected(overCap,
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);

		MockHttpServletRequest streamedOverCap = new MockHttpServletRequest(
				"POST", "/api/v1/saved-place-cards/batch") {
			@Override
			public int getContentLength() {
				return -1;
			}

			@Override
			public long getContentLengthLong() {
				return -1;
			}
		};
		streamedOverCap.setContentType("application/json");
		streamedOverCap.setContent(" ".repeat(
				SavedPlaceCardRequestDecoder.BODY_CAP_BYTES + 1)
				.getBytes(StandardCharsets.UTF_8));
		assertRejected(streamedOverCap,
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);
	}

	@Test
	void rejectsMalformedShapeDuplicateMembersAndNoncanonicalValues() {
		String[] invalidBodies = {
			"{}",
			"null",
			validBody().replace("}", ",\"userId\":\"forbidden\"}"),
			validBody().replace("\"saveProof\":", "\"saveProof\":\"duplicate\",\"saveProof\":"),
			validBody().replace("[\"candidate-1\"]", "[]"),
			validBody().replace("[\"candidate-1\"]",
					"[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\",\"8\",\"9\",\"10\",\"11\"]"),
			validBody().replace("[\"candidate-1\"]", "[\"same\",\"same\"]"),
			validBody().replace("[\"candidate-1\"]", "[\" \"]"),
			validBody().replace("[\"candidate-1\"]", "[1]"),
			validBody().replace(VALID_KEY, "01890F2E-B844-4E9F-A4D2-2F9A1A79C03B"),
			validBody().replace(VALID_KEY, "01890f2e-b844-5e9f-a4d2-2f9a1a79c03b"),
			validBody() + " {}"
		};

		for (String body : invalidBodies) {
			assertRejected(json(body),
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
		}

		MockHttpServletRequest malformedUtf8 = new MockHttpServletRequest(
				"POST", "/api/v1/saved-place-cards/batch");
		malformedUtf8.setContentType("application/json");
		malformedUtf8.setContent(new byte[] { (byte) 0xff });
		assertRejected(malformedUtf8,
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);

		byte[] canonical = validBody().getBytes(StandardCharsets.UTF_8);
		byte[] utf8Bom = new byte[canonical.length + 3];
		utf8Bom[0] = (byte) 0xEF;
		utf8Bom[1] = (byte) 0xBB;
		utf8Bom[2] = (byte) 0xBF;
		System.arraycopy(canonical, 0, utf8Bom, 3, canonical.length);
		assertRejected(json(utf8Bom),
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
		assertRejected(json(validBody().getBytes(StandardCharsets.UTF_16LE)),
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
	}

	@Test
	void appliesTheCrossRuntimeBlankPredicateToCandidateIds() {
		for (String blank : new String[] { "\u00A0", "\u001C", "\u0085", "\uFEFF" }) {
			assertRejected(json(validBody().replace("candidate-1", blank)),
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
		}

		SavedPlaceCardRequestDecoder.Result zeroWidthSpace =
				SavedPlaceCardRequestDecoder.decode(
						json(validBody().replace("candidate-1", "\u200B")));
		assertThat(zeroWidthSpace)
				.isInstanceOf(SavedPlaceCardRequestDecoder.Accepted.class);
	}

	@Test
	void mapsInvalidProofEnvelopeToTheSanitizedProofProblem() {
		String[] invalidProofs = {
			"",
			"ppsp2.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",
			"ppsp1.fixture.AAAAAAAAAAAAAAA!.AAAAAAAAAAAAAAAAAAAAAAA",
			"ppsp1.fixture.AAAAAAAAAAAAAAAA.A"
		};
		for (String proof : invalidProofs) {
			assertRejected(json(validBody().replace(VALID_PROOF, proof)),
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_PROOF_INVALID);
		}
	}

	private static String validBody() {
		return "{\"saveProof\":\"" + VALID_PROOF
				+ "\",\"selectedCandidateIds\":[\"candidate-1\"],"
				+ "\"idempotencyKey\":\"" + VALID_KEY + "\"}";
	}

	private static MockHttpServletRequest json(String body) {
		return json(body.getBytes(StandardCharsets.UTF_8));
	}

	private static MockHttpServletRequest json(byte[] body) {
		MockHttpServletRequest request = new MockHttpServletRequest(
				"POST", "/api/v1/saved-place-cards/batch");
		request.setContentType("application/json");
		request.setContent(body);
		return request;
	}

	private static void assertRejected(MockHttpServletRequest request,
			SavedPlaceCardProblemCode code) {
		assertThat(SavedPlaceCardRequestDecoder.decode(request))
				.isEqualTo(new SavedPlaceCardRequestDecoder.Rejected(code));
	}
}
