package com.pinpop.placeresolution.infrastructure.context;

import static com.pinpop.placeresolution.infrastructure.context.ContextModelResponses.context;
import static com.pinpop.placeresolution.infrastructure.context.ContextModelResponses.countContext;
import static com.pinpop.placeresolution.infrastructure.context.ContextModelResponses.emptyContext;
import static com.pinpop.placeresolution.infrastructure.context.ContextModelResponses.place;
import static com.pinpop.placeresolution.infrastructure.context.ContextModelResponses.response;
import static com.pinpop.placeresolution.infrastructure.context.ContextModelResponses.with;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;

import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import com.pinpop.placeresolution.application.port.out.context.PlaceContext;
import org.junit.jupiter.api.Test;

class CollectionContextMapperTest {

	private final CollectionContextMapper mapper = new CollectionContextMapper();

	/**
	 * A model may return the places in any order and every substring check would still pass, so
	 * the published order comes from where the names sit in the caption instead.
	 */
	@Test
	void ordersPlacesByWhereTheirNamesAppearInTheCaption() {
		String caption = "첫째 어니언 다음 대림창고";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(place("대림창고", "대림창고"), place("어니언", "어니언"))),
				caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(result.outcome().reasonCode()).isNull();
		assertThat(result.places())
			.extracting(PlaceContext::placeContextId)
			.containsExactly("pc-1", "pc-2");
		assertThat(result.places())
			.extracting(item -> item.placeName().value())
			.containsExactly("어니언", "대림창고");
	}

	@Test
	void derivesMultiPlaceIntentFromTheCountTheCaptionSupports() {
		String caption = "대구 중구 맛집 8곳";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(context("대구 중구", caption, 8, caption), List.of()), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.NO_CANDIDATE);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.NO_SUPPORTED_PLACE);
		assertThat(result.collectionContext()).isNotNull();
		assertThat(result.collectionContext().regionText().value()).isEqualTo("대구 중구");
		assertThat(result.collectionContext().declaredPlaceCount().value()).isEqualTo(8);
		assertThat(result.collectionContext().multiPlaceIntent().value()).isTrue();
		assertThat(result.collectionContext().multiPlaceIntent().evidence())
			.isEqualTo(result.collectionContext().declaredPlaceCount().evidence());
		assertThat(result.places()).isEmpty();
	}

	@Test
	void leavesMultiPlaceIntentUnansweredWhenNoCountIsSupported() {
		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(place("어니언", "어니언"))), "성수 어니언");

		assertThat(result.collectionContext().multiPlaceIntent().value()).isNull();
		assertThat(result.collectionContext().multiPlaceIntent().evidence()).isNull();
	}

	/** A commonly used area name is published as written; expanding it would invent evidence. */
	@Test
	void reportsAShortfallAndKeepsTheColloquialRegionTextAsQuoted() {
		String caption = "성수 카페 5곳 어니언 대림창고";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(
						context("성수", "성수 카페 5곳", 5, "성수 카페 5곳"),
						List.of(place("어니언", "어니언"), place("대림창고", "대림창고"))),
				caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.DECLARED_COUNT_SHORTFALL);
		assertThat(result.collectionContext().regionText().value()).isEqualTo("성수");
		assertThat(result.places()).hasSize(2);
	}

	@Test
	void reportsAConflictWhenMorePlacesWereExtractedThanDeclared() {
		String caption = "성수 카페 1곳 어니언 대림창고";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(
						countContext(1, "성수 카페 1곳"),
						List.of(place("어니언", "어니언"), place("대림창고", "대림창고"))),
				caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.DECLARED_COUNT_CONFLICT);
	}

	/**
	 * A name the caption does not support is this feature's own verdict about the output, not the
	 * provider's, so it is reported as invalid output and keeps no collection context.
	 */
	@Test
	void rejectsTheWholeOutputWhenEveryNamedPlaceIsUnsupported() {
		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(place("없는가게", "없는가게"))), "성수 카페 투어");

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
		assertThat(result.collectionContext()).isNull();
		assertThat(result.places()).isEmpty();
		assertThat(result.counts().evidenceMismatchFieldCount()).isEqualTo(1);
	}

	/**
	 * An item the model never named is dropped without any verdict about the caption, and its
	 * remaining fields are never even looked at — so they cannot turn a silent model into a
	 * misbehaving one.
	 */
	@Test
	void reportsNoSupportedPlaceWhenTheModelNamedNothing() {
		Map<String, Object> unnamed =
				with(place(null, null), "contextHint", "없는설명", "없는설명");

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(unnamed)), "성수 카페 투어");

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.NO_CANDIDATE);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.NO_SUPPORTED_PLACE);
		assertThat(result.collectionContext()).isNotNull();
		assertThat(result.counts().evidenceMismatchFieldCount()).isZero();
		assertThat(result.counts().droppedPlaceItemCount()).isEqualTo(1);
	}

	/**
	 * The stage contract keys this branch off the raw place-name value. A stray quote beside a null
	 * value is still an unnamed item, so it cannot turn an all-null response into INVALID_OUTPUT.
	 */
	@Test
	void reportsNoSupportedPlaceWhenEveryPlaceNameValueIsNullDespiteAStrayQuote() {
		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(place(null, "성수 카페"))), "성수 카페 투어");

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.NO_CANDIDATE);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.NO_SUPPORTED_PLACE);
		assertThat(result.collectionContext()).isNotNull();
		assertThat(result.places()).isEmpty();
	}

	/** A public place name is nonblank; caption padding cannot itself become a lookup target. */
	@Test
	void rejectsAWhitespaceOnlyPlaceNameAsUnsupportedEvidence() {
		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(place(" ", "성수 카페"))), "성수 카페 투어");

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
		assertThat(result.collectionContext()).isNull();
		assertThat(result.places()).isEmpty();
	}

	/** A region written before the next place describes that place, not the previous one. */
	@Test
	void acceptsARegionHintOnlyFromBeforeItsOwnName() {
		String caption = "서울 어니언, 부산 대림창고";

		CollectionContextExtractionResult borrowed = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("어니언", "어니언"), "regionHint", "부산", "부산"),
						place("대림창고", "대림창고"))),
				caption);
		CollectionContextExtractionResult own = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("어니언", "어니언"), "regionHint", "서울", "서울"),
						place("대림창고", "대림창고"))),
				caption);

		assertThat(hint(borrowed, "pc-1", PlaceContext::regionHint).warningCodes())
			.containsExactly("EVIDENCE_MISMATCH");
		assertThat(borrowed.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
		assertThat(hint(own, "pc-1", PlaceContext::regionHint).value()).isEqualTo("서울");
		assertThat(own.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
	}

	/** A branch written after a name belongs to that name, and to no later one. */
	@Test
	void acceptsABranchHintOnlyFromAfterItsOwnName() {
		String caption = "어니언 강남점, 대림창고";
		String branch = "강남점";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("어니언", "어니언"), "branchHint", branch, branch),
						with(place("대림창고", "대림창고"), "branchHint", branch, branch))),
				caption);

		assertThat(hint(result, "pc-1", PlaceContext::branchHint).value()).isEqualTo(branch);
		assertThat(hint(result, "pc-2", PlaceContext::branchHint).warningCodes())
			.containsExactly("EVIDENCE_MISMATCH");
	}

	@Test
	void bindsARepeatedRegionQuoteToTheOccurrenceInsideItsOwnSpan() {
		String caption = "서울 어니언, 서울 대림창고";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("어니언", "어니언"), "regionHint", "서울", "서울"),
						with(place("대림창고", "대림창고"), "regionHint", "서울", "서울"))),
				caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(hint(result, "pc-1", PlaceContext::regionHint).evidence().startCodePoint())
			.isZero();
		assertThat(hint(result, "pc-2", PlaceContext::regionHint).evidence().startCodePoint())
			.isEqualTo(8);
	}

	/**
	 * The pin-and-address shape Korean captions use most. The emoji is one code point, so the
	 * offsets here also prove the contract counts code points rather than UTF-16 units.
	 */
	@Test
	void capturesAnAddressWrittenUnderTheNameWithCodePointOffsets() {
		String caption = "📍연남키친\n서울 마포구 백범로 12";
		String address = "서울 마포구 백범로 12";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("연남키친", "연남키친"), "addressHint", address, address))),
				caption);

		ContextField addressHint = hint(result, "pc-1", PlaceContext::addressHint);
		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(addressHint.value()).isEqualTo(address);
		assertThat(addressHint.warningCodes()).isEmpty();
		assertThat(addressHint.evidence().startCodePoint()).isEqualTo(6);
		assertThat(addressHint.evidence().endCodePoint()).isEqualTo(19);
	}

	@Test
	void rejectsAnAddressHintTakenFromAnotherPlacesSpan() {
		String caption = "연남키친 맛있음, 대림창고 서울 마포구 백범로 12";
		String address = "서울 마포구 백범로 12";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("연남키친", "연남키친"), "addressHint", address, address),
						with(place("대림창고", "대림창고"), "addressHint", address, address))),
				caption);

		assertThat(hint(result, "pc-1", PlaceContext::addressHint).warningCodes())
			.containsExactly("EVIDENCE_MISMATCH");
		assertThat(hint(result, "pc-2", PlaceContext::addressHint).value()).isEqualTo(address);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
	}

	/** A region that happens to follow the name is not an address, however well placed it is. */
	@Test
	void rejectsARegionOfferedAsAnAddress() {
		String caption = "연남키친 서울 마포구";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("연남키친", "연남키친"), "addressHint", "서울 마포구", "서울 마포구"))),
				caption);

		assertThat(hint(result, "pc-1", PlaceContext::addressHint).value()).isNull();
		assertThat(hint(result, "pc-1", PlaceContext::addressHint).warningCodes())
			.containsExactly("EVIDENCE_MISMATCH");
		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
	}

	@Test
	void keepsSameNamedPlacesApartWhenTheirAddressesDiffer() {
		String caption = "연남키친 A점 서울 마포구 백범로 12 그리고 연남키친 B점 서울 강남구 테헤란로 5";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("연남키친", "연남키친 A점"),
								"addressHint", "서울 마포구 백범로 12", "서울 마포구 백범로 12"),
						with(place("연남키친", "연남키친 B점"),
								"addressHint", "서울 강남구 테헤란로 5", "서울 강남구 테헤란로 5"))),
				caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(result.places()).hasSize(2);
		assertThat(result.counts().duplicatePlaceCount()).isZero();
	}

	@Test
	void collapsesPlacesCarryingTheSameIdentifyingTuple() {
		String caption = "연남키친 방문";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(),
						List.of(place("연남키친", "연남키친"), place("연남키친", "연남키친"))),
				caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.DUPLICATE_PLACE_CONTEXT);
		assertThat(result.places()).hasSize(1);
		assertThat(result.counts().duplicatePlaceCount()).isEqualTo(1);
	}

	@Test
	void acceptsOnlyTheApprovedPlaceCountToken() {
		assertCountValue("성수 카페 8곳", 8, "성수 카페 8곳", 8);
		assertCountValue("성수 카페 8 곳", 8, "성수 카페 8 곳", 8);
		assertCountValue("성수 카페 12군데", 12, "성수 카페 12군데", 12);
		assertCountValue("성수 카페 8개", 8, "성수 카페 8개", null);
		assertCountValue("성수 카페 0곳", 0, "성수 카페 0곳", null);
		assertCountValue("성수 카페 08곳", 8, "성수 카페 08곳", null);
		assertCountValue("성수 8곳 강남 3군데", 8, "성수 8곳 강남 3군데", null);
		assertCountValue("성수 카페 5곳", 8, "성수 카페 5곳", null);
		assertCountValue("성수 카페 여덟 곳", 8, "성수 카페 여덟 곳", null);
	}

	/**
	 * JSON Schema integers are arbitrary precision. Values outside the public 1..999 grammar are a
	 * field-level evidence mismatch, not a schema-shape failure caused by a Java integer overflow.
	 */
	@Test
	void classifiesAnArbitraryPrecisionCountAsEvidenceMismatchInsteadOfSchemaMismatch() {
		String quote = "999999999999999999999곳";
		Map<String, Object> rawContext = countContext(null, null);
		rawContext.put("declaredPlaceCount", ContextModelResponses.field(
				new BigInteger("999999999999999999999"), quote));

		CollectionContextExtractionResult result = this.mapper.validate(
				response(rawContext, List.of(place("어니언", "어니언"))), "어니언 카페 " + quote);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
		assertThat(result.collectionContext().declaredPlaceCount().value()).isNull();
		assertThat(result.collectionContext().declaredPlaceCount().warningCodes())
			.containsExactly("EVIDENCE_MISMATCH");
	}

	@Test
	void nullsAValueTheQuoteDoesNotContain() {
		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), List.of(
						with(place("어니언", "어니언"), "contextHint", "브런치", "성수 카페"))),
				"어니언 성수 카페");

		assertThat(hint(result, "pc-1", PlaceContext::contextHint).warningCodes())
			.containsExactly("EVIDENCE_MISMATCH");
	}

	@Test
	void reportsTheProfileCeilingThroughTheNamedPlaceCount() {
		List<String> names = IntStream.rangeClosed(1, 10).mapToObj(index -> "가게" + index).toList();
		String caption = String.join(" ", names);

		CollectionContextExtractionResult result = this.mapper.validate(
				response(emptyContext(), names.stream().map(name -> place(name, name)).toList()),
				caption);

		assertThat(result.places()).hasSize(10);
		assertThat(result.counts().namedPlaceLimitReached()).isTrue();
	}

	@Test
	void refusesModelOutputThatIsNotExactlyOneWellFormedDocument() {
		String trailing = response(emptyContext(), List.of()) + " {}";
		String duplicateRootKey = response(emptyContext(), List.of())
			.replace("\"places\":[]", "\"places\":[],\"places\":[]");

		assertThat(this.mapper.validate(trailing, "성수 카페").outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.GEMINI_INVALID_JSON);
		assertThat(this.mapper.validate("{", "성수 카페").outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.GEMINI_INVALID_JSON);
		assertThat(this.mapper.validate(duplicateRootKey, "성수 카페").outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.GEMINI_INVALID_JSON);
	}

	@Test
	void refusesModelOutputThatDoesNotReadIntoTheApprovedShape() {
		Map<String, Object> extraKey = new LinkedHashMap<>(place("어니언", "어니언"));
		extraKey.put("placeId", "p-1");
		List<Map<String, Object>> elevenPlaces = IntStream.rangeClosed(1, 11)
			.mapToObj(index -> place("가게" + index, "가게" + index))
			.toList();

		assertThat(this.mapper.validate(
				response(emptyContext(), List.of(extraKey)), "어니언").outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
		assertThat(this.mapper.validate(
				response(emptyContext(), elevenPlaces), "어니언").outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
		assertThat(this.mapper.validate(
				response(stringCountContext(), List.of()), "성수 카페 8곳").outcome().reasonCode())
			.isEqualTo(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
	}

	/** R17 keeps caption text out of every log, including the ones a stack trace writes. */
	@Test
	void neverRendersCaptionTextInItsOwnDescription() {
		String caption = "성수 카페 5곳 어니언";

		CollectionContextExtractionResult result = this.mapper.validate(
				response(context("성수", "성수 카페 5곳", 5, "성수 카페 5곳"),
						List.of(place("어니언", "어니언"))),
				caption);

		assertThat(result.toString())
			.doesNotContain("성수")
			.doesNotContain("어니언")
			.contains("<redacted");
		assertThat(result.places().get(0).placeName().toString()).doesNotContain("어니언");
		assertThat(result.places().get(0).placeName().evidence().toString()).doesNotContain("어니언");
	}

	private static Map<String, Object> stringCountContext() {
		Map<String, Object> context = new LinkedHashMap<>();
		context.put("collectionRegionText", ContextModelResponses.field(null, null));
		context.put("declaredPlaceCount", ContextModelResponses.field("8", "성수 카페 8곳"));
		return context;
	}

	private void assertCountValue(
			String caption, int modelValue, String evidenceQuote, Integer expected) {
		CollectionContextExtractionResult result = this.mapper.validate(
				response(countContext(modelValue, evidenceQuote), List.of()), caption);

		assertThat(result.collectionContext().declaredPlaceCount().value())
			.as("count from %s", evidenceQuote)
			.isEqualTo(expected);
	}

	private static ContextField hint(
			CollectionContextExtractionResult result,
			String placeContextId,
			Function<PlaceContext, ContextField> field) {
		return result.places().stream()
			.filter(place -> place.placeContextId().equals(placeContextId))
			.map(field)
			.findFirst()
			.orElseThrow();
	}
}
