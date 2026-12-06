package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SourceContextMapperV2Test {

	private static final SourceContextSnapshot.Extraction EXTRACTION =
			new SourceContextSnapshot.Extraction(
					"gemini-3.5-flash-lite",
					"gemini-place-collection-context-v2",
					"caption-source-presentation-and-place-context-v2",
					"1".repeat(64),
					"2".repeat(64),
					"place-context-mapper-v2");

	private final SourceContextMapperV2 mapper = new SourceContextMapperV2();

	@Test
	void assignsRepeatedNamesToTheirOwnNonBmpCaptionOccurrencesAndKeepsDistinctBranches() {
		String caption = "😀 성수\n모모\n성수점\n서울 성동구 성수로 1\n합정\n모모\n합정점\n서울 마포구 합정로 2";
		var first = SourceContextV2Responses.place("모모", "모모");
		first.put("branchHint", SourceContextV2Responses.field("성수점", "성수점"));
		first.put("addressHint", SourceContextV2Responses.field("서울 성동구 성수로 1", "서울 성동구 성수로 1"));
		var second = SourceContextV2Responses.place("모모", "모모");
		second.put("branchHint", SourceContextV2Responses.field("합정점", "합정점"));
		second.put("addressHint", SourceContextV2Responses.field("서울 마포구 합정로 2", "서울 마포구 합정로 2"));
		var result = validate(SourceContextV2Responses.root(List.of(second, first)), caption);
		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(result.snapshot().placeContexts()).extracting(p -> p.identityContext().branchHint().value())
				.containsExactly("성수점", "합정점");
		var names = result.snapshot().placeContexts().stream()
				.map(p -> p.identityContext().placeName().evidenceRef()).toList();
		assertThat(names.getFirst().startCodePoint()).isEqualTo(5);
		assertThat(names.getLast().startCodePoint()).isEqualTo(caption.codePointCount(0, caption.lastIndexOf("모모")));
		assertThat(result.digests()).isNotNull();
	}

	@Test
	void deduplicatesSameIdentityButDoesNotMergeDistinctIdentityAfterHintRejection() {
		var same = SourceContextV2Responses.place("모모", "모모");
		same.put("branchHint", SourceContextV2Responses.field("성수점", "성수점"));
		var duplicate = validate(SourceContextV2Responses.root(List.of(same, same)), "모모 성수점\n모모 성수점");
		assertThat(duplicate.snapshot().placeContexts()).hasSize(1);
		assertThat(duplicate.counts().duplicatePlaceCount()).isEqualTo(1);
		var first = SourceContextV2Responses.place("모모", "모모");
		first.put("branchHint", SourceContextV2Responses.field("성수점", "원문에 없는 성수점"));
		var second = SourceContextV2Responses.place("모모", "모모");
		second.put("branchHint", SourceContextV2Responses.field("합정점", "원문에 없는 합정점"));
		var distinct = validate(SourceContextV2Responses.root(List.of(first, second)), "모모 성수점\n모모 합정점");
		assertThat(distinct.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(distinct.snapshot().placeContexts()).hasSize(2);
		assertThat(distinct.counts().duplicatePlaceCount()).isZero();
		assertThat(distinct.snapshot().placeContexts()).allMatch(p -> !p.identityContext().branchHint().isPresent());
	}

	@Test
	void resolvesSameRangeConflictsDeterministicallyButRejectsFinalOverlappingNameRanges() {
		var plain = SourceContextV2Responses.place("모모", "모모");
		var specific = SourceContextV2Responses.place("모모", "모모");
		specific.put("branchHint", SourceContextV2Responses.field("성수점", "성수점"));
		for (var proposals : List.of(List.of(plain, specific), List.of(specific, plain))) {
			var winner = validate(SourceContextV2Responses.root(proposals), "모모 성수점");
			assertThat(winner.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
			assertThat(winner.counts().evidenceMismatchFieldCount()).isEqualTo(1);
			assertThat(winner.snapshot().placeContexts()).hasSize(1);
			assertThat(winner.snapshot().placeContexts().getFirst().identityContext().branchHint().value())
					.isEqualTo("성수점");
		}
		var invalid = validate(SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("서울카페", "서울카페"),
				SourceContextV2Responses.place("카페", "카페"))), "서울카페");
		assertThat(invalid.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
		assertThat(invalid.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
		assertThat(invalid.snapshot()).isNull();
		assertThat(invalid.digests()).isNull();
	}

	@ParameterizedTest
	@ValueSource(ints = { 3, 4, 10 })
	void validatesAllTitleQuotesBeforeStoringTheFirstThreeLocators(int count) {
		List<String> quotes = IntStream.range(0, count)
				.mapToObj(index -> "근거" + index).toList();
		String caption = "😀 " + String.join(" ", quotes) + "\nA카페";
		Map<String, Object> root = SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("A카페", "A카페")));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", "주말 카페 안내", quotes.reversed(), List.of()));

		SourceContextExtractionResult result = validate(root, caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(result.counts().evidenceMismatchFieldCount()).isZero();
		assertThat(result.snapshot().sourcePresentation().title().value()).isEqualTo("주말 카페 안내");
		assertThat(result.snapshot().sourcePresentation().title().evidenceRefs())
				.containsExactly(new CaptionEvidenceRef(EvidenceChannel.CAPTION, 2, 5),
						new CaptionEvidenceRef(EvidenceChannel.CAPTION, 6, 9),
						new CaptionEvidenceRef(EvidenceChannel.CAPTION, 10, 13));
	}

	@Test
	void sortsTitleTiesByEndLocatorBeforeTruncation() {
		Map<String, Object> root = SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("A카페", "A카페")));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", "주말 카페 안내", List.of("가나다라", "가나다", "가나", "가"), List.of()));

		var title = validate(root, "가나다라\nA카페").snapshot().sourcePresentation().title();

		assertThat(title.evidenceRefs()).containsExactly(
				new CaptionEvidenceRef(EvidenceChannel.CAPTION, 0, 1),
				new CaptionEvidenceRef(EvidenceChannel.CAPTION, 0, 2),
				new CaptionEvidenceRef(EvidenceChannel.CAPTION, 0, 3));
	}

	@Test
	void doesNotHideAnInvalidOrDuplicateTrailingTitleQuote() {
		for (String tail : List.of("없는 근거", "근거0", " ", "가".repeat(342))) {
			Map<String, Object> root = SourceContextV2Responses.root(List.of(
					SourceContextV2Responses.place("A카페", "A카페")));
			root.put("sourcePresentation", SourceContextV2Responses.presentation(
					"AVAILABLE", "주말 카페 안내", List.of("근거0", "근거1", "근거2", tail), List.of()));

			SourceContextExtractionResult result = validate(root, "근거0 근거1 근거2\nA카페");

			assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
			assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
			assertThat(result.snapshot().sourcePresentation().title().value()).isNull();
			assertThat(result.snapshot().placeContexts()).hasSize(1);
		}
	}

	@Test
	void retainsTitleNullPairingAndContentLimitsWithExtraQuotes() {
		for (String title : Arrays.asList(null, "가".repeat(81), "저장하세요", "저희가 고른 카페")) {
			Map<String, Object> root = SourceContextV2Responses.root(List.of(
					SourceContextV2Responses.place("A카페", "A카페")));
			root.put("sourcePresentation", SourceContextV2Responses.presentation(
					"AVAILABLE", title, List.of("가", "나", "다", "라"), List.of()));
			SourceContextExtractionResult result = validate(root, "가 나 다 라\nA카페");
			if (title == null) {
				assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
			}
			else {
				assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
				assertThat(result.snapshot().sourcePresentation().title().value()).isNull();
			}
		}
		Map<String, Object> root = SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("A카페", "A카페")));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", "주말 카페 안내", Arrays.asList("가", "나", "다", null), List.of()));
		assertThat(validate(root, "가 나 다\nA카페").outcome().status())
				.isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
	}

	@ParameterizedTest
	@CsvSource({
			"tags,4", "claims,3", "places,10", "ambiguity,3", "summary,3",
			"keywords,5", "items,8", "hours,4" })
	void preservesEveryOtherHardCapAndTypedMaxPlusOneRejection(String field, int cap) {
		for (int count : List.of(cap, cap + 1)) {
			Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
			Map<String, Object> root = SourceContextV2Responses.root(List.of(place));
			switch (field) {
				case "tags" -> root.put("sourcePresentation", SourceContextV2Responses.presentation(
						"AVAILABLE", null, List.of(), Collections.nCopies(count,
								SourceContextV2Responses.tag("THEME", "포토존", "포토존"))));
				case "claims" -> root.put("sharedPlaceClaims", Collections.nCopies(count,
						SourceContextV2Responses.claim("AMENITY", "포토존", "포토존")));
				case "places" -> root.put("places", Collections.nCopies(count, place));
				case "ambiguity" -> place.put("attribution", SourceContextV2Responses.attribution(
						"AMBIGUOUS_ATTRIBUTION", Collections.nCopies(count, "어느 가게인지")));
				case "summary" -> place.put("summary", SourceContextV2Responses.summary(
						"포토존이 있어요.", Collections.nCopies(count, "포토존이 있어요.")));
				case "keywords" -> place.put("keywords", Collections.nCopies(count,
						SourceContextV2Responses.textItem("포토존", "포토존")));
				case "items" -> place.put("mentionedItems", Collections.nCopies(count,
						SourceContextV2Responses.mentionedItem("AMENITY", "포토존", "포토존")));
				case "hours" -> place.put("businessHours", Collections.nCopies(count,
						SourceContextV2Responses.textItem("24시간 영업", "24시간 영업")));
				default -> throw new AssertionError(field);
			}
			SourceContextExtractionResult result = validate(root,
					"포토존\nA카페\n포토존이 있어요. 어느 가게인지 24시간 영업");
			if (count == cap) {
				assertThat(result.outcome().status()).isNotEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
				assertThat(result.snapshot()).isNotNull();
			}
			else {
				assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
				assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.GEMINI_SCHEMA_MISMATCH);
				assertThat(result.snapshot()).isNull();
			}
		}
	}

	@Test
	void keepsOnlyEvidenceBackedHeaderAndPlaceLocalValuesAsLocators() {
		String caption = """
				성수 신상 소품숍 모음
				오브젝트 성수
				오브젝트 성수는 신상 라인을 최초 공개하고 포토존을 소개해요. 한정 굿즈는 조기 품절될 수 있다고 안내해요.
				⏰ 매일 12:00 - 20:00""";
		Map<String, Object> place = SourceContextV2Responses.place("오브젝트 성수", "오브젝트 성수");
		place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		place.put("summary", SourceContextV2Responses.summary(
				"신상 라인 최초 공개와 포토존을 소개하며, 한정 굿즈는 조기 품절될 수 있다고 안내해요.",
				List.of(
						"오브젝트 성수는 신상 라인을 최초 공개하고 포토존을 소개해요.",
						"한정 굿즈는 조기 품절될 수 있다고 안내해요.")));
		place.put("keywords", List.of(
				SourceContextV2Responses.textItem("신상 라인", "신상 라인"),
				SourceContextV2Responses.textItem("포토존", "포토존"),
				SourceContextV2Responses.textItem("한정 굿즈", "한정 굿즈"),
				SourceContextV2Responses.textItem("조기 품절", "조기 품절")));
		place.put("mentionedItems", List.of(
				SourceContextV2Responses.mentionedItem(
						"PRODUCT", "한정 굿즈", "한정 굿즈")));
		place.put("businessHours", List.of(
				SourceContextV2Responses.textItem(
						"매일 12:00 - 20:00", "매일 12:00 - 20:00")));
		Map<String, Object> root = SourceContextV2Responses.root(List.of(place));
		root.put("collectionContext", SourceContextV2Responses.collection(
				"성수", "성수", null, null));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE",
				"성수 신상 소품숍 모음",
				List.of("성수 신상 소품숍 모음"),
				List.of(
						SourceContextV2Responses.tag("REGION", "성수", "성수"),
						SourceContextV2Responses.tag("CATEGORY", "소품숍", "소품숍"))));

		SourceContextExtractionResult result = validate(root, caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(result.snapshot().sourcePresentation().title().value())
			.isEqualTo("성수 신상 소품숍 모음");
		assertThat(result.snapshot().sourcePresentation().tags())
			.extracting(SourceContextSnapshot.Tag::text)
			.containsExactly("성수", "소품숍");
		SourceContextSnapshot.PlaceContextDetails context =
				result.snapshot().placeContexts().getFirst().placeContext();
		assertThat(context.status()).isEqualTo(SourceContextSnapshot.PlaceContextStatus.AVAILABLE);
		assertThat(context.summary().text()).contains("조기 품절될 수 있다고");
		assertThat(context.keywords()).extracting(SourceContextSnapshot.Keyword::text)
			.containsExactly("신상 라인", "포토존", "한정 굿즈", "조기 품절");
		assertThat(context.businessHours()).extracting(SourceContextSnapshot.BusinessHour::text)
			.containsExactly("매일 12:00 - 20:00");
		assertThat(result.digests().canonicalOutputJson())
			.doesNotContain("오브젝트 성수는 신상 라인을");
	}

	@Test
	void nameAddressAndHoursOnlyKeepsHoursWithoutInventingDescription() {
		String caption = "퍼머넌트해비탯\n서울 성동구 서울숲길 9 4층\n매일 11:00 - 19:30";
		Map<String, Object> place = SourceContextV2Responses.place(
				"퍼머넌트해비탯", "퍼머넌트해비탯");
		place.put("addressHint", SourceContextV2Responses.field(
				"서울 성동구 서울숲길 9 4층", "서울 성동구 서울숲길 9 4층"));
		place.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"매일 11:00 - 19:30", "매일 11:00 - 19:30")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		SourceContextSnapshot.PlaceContextDetails context =
				result.snapshot().placeContexts().getFirst().placeContext();
		assertThat(context.status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE);
		assertThat(context.summary()).isNull();
		assertThat(context.keywords()).isEmpty();
		assertThat(context.mentionedItems()).isEmpty();
		assertThat(context.businessHours()).hasSize(1);
	}

	@Test
	void dropsCrossPlaceValuesAndRecomputesWrongAdvisoryStatus() {
		String caption = "A카페\n조용한 분위기\nB카페\n말차라떼\n매일 10:00 - 20:00";
		Map<String, Object> first = SourceContextV2Responses.place("A카페", "A카페");
		first.put("attribution", SourceContextV2Responses.attribution(
				"AMBIGUOUS_ATTRIBUTION", List.of("말차라떼")));
		first.put("keywords", List.of(
				SourceContextV2Responses.textItem("말차라떼", "말차라떼")));
		first.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"매일 10:00 - 20:00", "매일 10:00 - 20:00")));
		Map<String, Object> second = SourceContextV2Responses.place("B카페", "B카페");
		second.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		second.put("keywords", List.of(
				SourceContextV2Responses.textItem("말차라떼", "말차라떼")));
		second.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"매일 10:00 - 20:00", "매일 10:00 - 20:00")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(first, second)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
		assertThat(result.snapshot().placeContexts().get(0).placeContext().status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE);
		assertThat(result.snapshot().placeContexts().get(0).placeContext().businessHours()).isEmpty();
		assertThat(result.snapshot().placeContexts().get(1).placeContext().keywords())
			.extracting(SourceContextSnapshot.Keyword::text).containsExactly("말차라떼");
		assertThat(result.snapshot().placeContexts().get(1).placeContext().businessHours())
			.extracting(SourceContextSnapshot.BusinessHour::text)
			.containsExactly("매일 10:00 - 20:00");
	}

	@Test
	void dropsHallucinatedHeaderTitleAndTagWithoutDamagingThePlace() {
		Map<String, Object> root = SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("A카페", "A카페")));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", "성수 신상 카페", List.of("성수 신상 카페"),
				List.of(SourceContextV2Responses.tag("CATEGORY", "베이커리", "베이커리"))));

		SourceContextExtractionResult result = validate(root, "A카페");

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().sourcePresentation().status())
			.isEqualTo(SourceContextSnapshot.SourcePresentationStatus.NOT_STATED);
		assertThat(result.snapshot().sourcePresentation().title().value()).isNull();
		assertThat(result.snapshot().sourcePresentation().tags()).isEmpty();
		assertThat(result.snapshot().placeContexts()).hasSize(1);
	}

	@Test
	void keepsSameNamedBranchesAndRepeatedQuotesAtTheirOwnOccurrences() {
		String caption = "모노 성수점\n포토존이 있어요\n모노 홍대점\n포토존이 있어요";
		Map<String, Object> first = SourceContextV2Responses.place("모노", "모노");
		first.put("branchHint", SourceContextV2Responses.field("성수점", "성수점"));
		first.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		first.put("keywords", List.of(
				SourceContextV2Responses.textItem("포토존", "포토존이 있어요")));
		Map<String, Object> second = SourceContextV2Responses.place("모노", "모노");
		second.put("branchHint", SourceContextV2Responses.field("홍대점", "홍대점"));
		second.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		second.put("keywords", List.of(
				SourceContextV2Responses.textItem("포토존", "포토존이 있어요")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(second, first)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(result.snapshot().placeContexts())
			.extracting(item -> item.identityContext().branchHint().value())
			.containsExactly("성수점", "홍대점");
		assertThat(result.snapshot().placeContexts())
			.extracting(item -> item.placeContext().keywords().getFirst()
					.evidenceRef().startCodePoint())
			.containsExactly(7, 23);
	}

	@Test
	void keepsDuplicateNameAsAWindowBoundaryBeforeRemovingTheDuplicate() {
		String caption = "A카페\n첫 설명\nA카페\n두 번째만의 포토존\nB카페";
		Map<String, Object> first = SourceContextV2Responses.place("A카페", "A카페");
		first.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		first.put("keywords", List.of(SourceContextV2Responses.textItem(
				"포토존", "두 번째만의 포토존")));
		Map<String, Object> duplicate = SourceContextV2Responses.place("A카페", "A카페");
		Map<String, Object> second = SourceContextV2Responses.place("B카페", "B카페");

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(first, duplicate, second)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts()).hasSize(2);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords()).isEmpty();
	}

	@Test
	void prefersTheMoreSpecificPlaceNameAtOneCaptionOffset() {
		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(
						SourceContextV2Responses.place("A", "A"),
						SourceContextV2Responses.place("A카페", "A카페"))),
				"A카페");

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts()).hasSize(1);
		assertThat(result.snapshot().placeContexts().getFirst().identityContext().placeName().value())
			.isEqualTo("A카페");
	}

	@Test
	void rejectsIdentityFragmentsAndRecommendationOrVisitLanguage() {
		String caption = "오브젝트 성수\n서울 성동구 연무장길 1\n이곳을 추천해요. 방문해 보세요.";
		Map<String, Object> place = SourceContextV2Responses.place("오브젝트 성수", "오브젝트 성수");
		place.put("addressHint", SourceContextV2Responses.field(
				"서울 성동구 연무장길 1", "서울 성동구 연무장길 1"));
		place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		place.put("summary", SourceContextV2Responses.summary(
				"이곳을 추천해요.", List.of("이곳을 추천해요.")));
		place.put("keywords", List.of(
				SourceContextV2Responses.textItem("오브젝트", "오브젝트 성수"),
				SourceContextV2Responses.textItem("서울", "서울 성동구 연무장길 1"),
				SourceContextV2Responses.textItem("추천해요", "이곳을 추천해요."),
				SourceContextV2Responses.textItem("방문", "방문해 보세요.")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		SourceContextSnapshot.PlaceContextDetails context =
				result.snapshot().placeContexts().getFirst().placeContext();
		assertThat(context.status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE);
		assertThat(context.summary()).isNull();
		assertThat(context.keywords()).isEmpty();
	}

	@Test
	void rejectsKoreanFirstPersonWithParticlesAndPunctuationInTitleAndSummary() {
		String caption = "저희가 고른 성수 카페\nA카페\n저희가 먹어 본 말차라떼예요.\n(제가 먹기엔) 진해요.";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		place.put("summary", SourceContextV2Responses.summary(
				"저희가 먹어 본 말차라떼예요.",
				List.of("저희가 먹어 본 말차라떼예요.")));
		Map<String, Object> root = SourceContextV2Responses.root(List.of(place));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", "저희가 고른 성수 카페",
				List.of("저희가 고른 성수 카페"), List.of()));

		SourceContextExtractionResult particle = validate(root, caption);

		assertThat(particle.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(particle.snapshot().sourcePresentation().title().value()).isNull();
		assertThat(particle.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();

		place.put("summary", SourceContextV2Responses.summary(
				"(제가 먹기엔) 진해요.", List.of("(제가 먹기엔) 진해요.")));
		root = SourceContextV2Responses.root(List.of(place));
		SourceContextExtractionResult punctuation = validate(root, caption);

		assertThat(punctuation.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(punctuation.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();

		for (String contracted : List.of(
				"난 직접 먹어봤어요.",
				"전 말차라떼가 좋았어요.",
				"우린 포토존을 봤어요.",
				"저흰 한정 굿즈를 골랐어요.",
				"우리끼리 쉬기 좋았어요.")) {
			String contractedCaption = "A카페\n" + contracted;
			Map<String, Object> contractedPlace =
					SourceContextV2Responses.place("A카페", "A카페");
			contractedPlace.put(
					"attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
			contractedPlace.put(
					"summary", SourceContextV2Responses.summary(contracted, List.of(contracted)));

			SourceContextExtractionResult contractedResult = validate(
					SourceContextV2Responses.root(List.of(contractedPlace)), contractedCaption);
			assertThat(contractedResult.outcome().status()).as(contracted)
				.isEqualTo(ContextExtractionStatus.PARTIAL);
			assertThat(contractedResult.snapshot().placeContexts().getFirst()
					.placeContext().summary()).as(contracted).isNull();
		}
	}

	@Test
	void recomputesWrongSourceStatusEvenWhenThereIsNoCandidate() {
		Map<String, Object> root = SourceContextV2Responses.root(List.of());
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", null, List.of(), List.of()));

		SourceContextExtractionResult result = validate(root, "장소가 없어요");

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.outcome().reasonCode()).isEqualTo(ContextReasonCodes.EVIDENCE_MISMATCH);
		assertThat(result.counts().evidenceMismatchFieldCount()).isZero();
		assertThat(result.snapshot().sourcePresentation().status())
			.isEqualTo(SourceContextSnapshot.SourcePresentationStatus.NOT_STATED);
		assertThat(result.snapshot().placeContexts()).isEmpty();

		SourceContextExtractionResult clean = validate(
				SourceContextV2Responses.root(List.of()), "장소가 없어요");
		assertThat(clean.outcome().status()).isEqualTo(ContextExtractionStatus.NO_CANDIDATE);
		assertThat(clean.snapshot()).isNotNull();
		assertThat(clean.snapshot().sourcePresentation().status())
			.isEqualTo(SourceContextSnapshot.SourcePresentationStatus.NOT_STATED);
	}

	@Test
	void rejectsStructuralHeaderTextAsSharedClaimsButKeepsAnAllPlaceValue() {
		String header = "성수에서 조용히 공부하기 좋은 카페 두 곳 (2곳)";
		String caption = header + "\nA카페\nB카페";
		Map<String, Object> root = SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("A카페", "A카페"),
				SourceContextV2Responses.place("B카페", "B카페")));
		root.put("collectionContext", SourceContextV2Responses.collection(
				"성수", "성수", 2, "2곳"));
		root.put("sharedPlaceClaims", List.of(
				SourceContextV2Responses.claim("ATMOSPHERE", "성수에서", "성수에서"),
				SourceContextV2Responses.claim("USE_CASE", "두 곳", "두 곳"),
				SourceContextV2Responses.claim(
						"USE_CASE", "조용히 공부하기 좋은", header)));

		SourceContextExtractionResult result = validate(root, caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().sharedPlaceClaims())
			.extracting(SourceContextSnapshot.SharedPlaceClaim::text)
			.containsExactly("조용히 공부하기 좋은");
	}

	@Test
	void rejectsRegionWithKoreanParticleAsSharedClaim() {
		String header = "성수는 조용한 카페 2곳";
		String caption = header + "\nA카페\nB카페";
		Map<String, Object> root = SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("A카페", "A카페"),
				SourceContextV2Responses.place("B카페", "B카페")));
		root.put("collectionContext", SourceContextV2Responses.collection(
				"성수", "성수", 2, "2곳"));
		root.put("sharedPlaceClaims", List.of(
				SourceContextV2Responses.claim("ATMOSPHERE", "성수는", "성수는")));

		SourceContextExtractionResult result = validate(root, caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().sharedPlaceClaims()).isEmpty();
	}

	@Test
	void rejectsUniquelyAttributablePlaceTextAsAmbiguityEvidence() {
		String caption = "A카페\n영업 여부는 확실하지 않지만 포토존이 있어요";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("attribution", SourceContextV2Responses.attribution(
				"AMBIGUOUS_ATTRIBUTION",
				List.of("영업 여부는 확실하지 않지만 포토존이 있어요")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE);
	}

	@Test
	void acceptsExplicitlyUnassignedPlaceReferenceAsAmbiguityEvidence() {
		String caption = "A카페\n한 곳은 루프탑이 있어요";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("attribution", SourceContextV2Responses.attribution(
				"AMBIGUOUS_ATTRIBUTION", List.of("한 곳은 루프탑이 있어요")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.snapshot().placeContexts().getFirst().placeContext().status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.AMBIGUOUS_ATTRIBUTION);
	}

	@Test
	void rejectsIncidentalDurationAsBusinessHours() {
		String caption = "A카페\n24시간 숙성한 커피가 있어요";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"24시간 숙성한 커피", "24시간 숙성한 커피가 있어요")));
		place.put("keywords", List.of(SourceContextV2Responses.textItem(
				"24시간 숙성", "24시간 숙성한 커피가 있어요")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().businessHours())
			.isEmpty();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords())
			.extracting(SourceContextSnapshot.Keyword::text)
			.containsExactly("24시간 숙성");
	}

	@Test
	void rejectsStandaloneTimeAsDescriptiveContext() {
		String caption = "A카페\n오픈 10:00";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("keywords", List.of(SourceContextV2Responses.textItem(
				"10:00", "오픈 10:00")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords())
			.isEmpty();
	}

	@Test
	void keepsBusinessHoursWithoutPromotingThemToDescriptiveContext() {
		String caption = "A카페\n24시간 영업";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"24시간 영업", "24시간 영업")));
		place.put("keywords", List.of(SourceContextV2Responses.textItem(
				"24시간 영업", "24시간 영업")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords())
			.isEmpty();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().businessHours())
			.extracting(SourceContextSnapshot.BusinessHour::text)
			.containsExactly("24시간 영업");
	}

	@Test
	void keepsEventTimeAsDescriptionButNotAsBusinessHours() {
		String caption = "A카페\n19:00-21:00 촬영, 19:00에 재즈 공연이 열려요";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"19:00-21:00", "19:00-21:00 촬영, 19:00에 재즈 공연이 열려요")));
		place.put("keywords", List.of(SourceContextV2Responses.textItem(
				"19:00에 재즈 공연", "19:00-21:00 촬영, 19:00에 재즈 공연이 열려요")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.snapshot().placeContexts().getFirst().placeContext().businessHours())
			.isEmpty();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords())
			.extracting(SourceContextSnapshot.Keyword::text)
			.containsExactly("19:00에 재즈 공연");
	}

	@Test
	void rejectsEscapedNullAcrossIdentityAndNewContextValues() {
		String caption = "포토\u0000존 성수 2곳\nA카페\n포토\u0000존\n10:00\u0000- 20:00\nB카페";
		Map<String, Object> first = SourceContextV2Responses.place("A카페", "A카페");
		first.put("contextHint", SourceContextV2Responses.field(
				"포토\u0000존", "포토\u0000존"));
		first.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		first.put("keywords", List.of(SourceContextV2Responses.textItem(
				"포토\u0000존", "포토\u0000존")));
		first.put("mentionedItems", List.of(SourceContextV2Responses.mentionedItem(
				"AMENITY", "포토\u0000존", "포토\u0000존")));
		first.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"10:00\u0000- 20:00", "10:00\u0000- 20:00")));
		Map<String, Object> root = SourceContextV2Responses.root(List.of(
				first, SourceContextV2Responses.place("B카페", "B카페")));
		root.put("collectionContext", SourceContextV2Responses.collection(
				"성수", "성수", 2, "2곳"));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", null, List.of(), List.of(
						SourceContextV2Responses.tag("THEME", "포토\u0000존", "포토\u0000존"))));
		root.put("sharedPlaceClaims", List.of(SourceContextV2Responses.claim(
				"AMENITY", "포토\u0000존", "포토\u0000존")));

		SourceContextExtractionResult result = validate(root, caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().sourcePresentation().tags()).isEmpty();
		assertThat(result.snapshot().sharedPlaceClaims()).isEmpty();
		SourceContextSnapshot.Place firstPlace = result.snapshot().placeContexts().getFirst();
		assertThat(firstPlace.identityContext().contextHint().isPresent()).isFalse();
		assertThat(firstPlace.placeContext().keywords()).isEmpty();
		assertThat(firstPlace.placeContext().mentionedItems()).isEmpty();
		assertThat(firstPlace.placeContext().businessHours()).isEmpty();
	}

	@Test
	void acceptsOneAndTwoPoliteSentencesButRejectsBrokenStyleAndHallucinatedHours() {
		String caption = "A카페\n포토존이 있어요. 한정 굿즈는 조기 품절될 수 있어요.";
		Map<String, Object> one = SourceContextV2Responses.place("A카페", "A카페");
		one.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		one.put("summary", SourceContextV2Responses.summary(
				"포토존이 있어요.", List.of("포토존이 있어요.")));
		SourceContextExtractionResult oneResult = validate(
				SourceContextV2Responses.root(List.of(one)), caption);

		Map<String, Object> two = SourceContextV2Responses.place("A카페", "A카페");
		two.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		two.put("summary", SourceContextV2Responses.summary(
				"포토존이 있어요. 한정 굿즈는 조기 품절될 수 있어요.",
				List.of("포토존이 있어요.", "한정 굿즈는 조기 품절될 수 있어요.")));
		SourceContextExtractionResult twoResult = validate(
				SourceContextV2Responses.root(List.of(two)), caption);

		Map<String, Object> hostile = SourceContextV2Responses.place("A카페", "A카페");
		hostile.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		hostile.put("summary", SourceContextV2Responses.summary(
				"포토존이 있어요. 한정 굿즈는 있습니다.",
				List.of("포토존이 있어요.", "한정 굿즈는 조기 품절될 수 있어요.")));
		hostile.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"매일 10:00 - 20:00", "매일 10:00 - 20:00")));
		SourceContextExtractionResult hostileResult = validate(
				SourceContextV2Responses.root(List.of(hostile)), caption);

		assertThat(oneResult.snapshot().placeContexts().getFirst().placeContext().summary())
			.isNotNull();
		assertThat(twoResult.snapshot().placeContexts().getFirst().placeContext().summary())
			.isNotNull();
		assertThat(hostileResult.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(hostileResult.snapshot().placeContexts().getFirst().placeContext().summary())
			.isNull();
		assertThat(hostileResult.snapshot().placeContexts().getFirst().placeContext().businessHours())
			.isEmpty();
	}

	@Test
	void rejectsProviderPredicateThatTheCaptionNeverMade() {
		String caption = "하나카페\n말차라떼가 정말 맛있었어요";
		Map<String, Object> place = SourceContextV2Responses.place("하나카페", "하나카페");
		place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		place.put("summary", SourceContextV2Responses.summary(
				"말차라떼를 판매해요.", List.of("말차라떼가 정말 맛있었어요")));

		SourceContextExtractionResult result = validate(
				SourceContextV2Responses.root(List.of(place)), caption);

		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().status())
			.isEqualTo(SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE);
	}

	@Test
	void rejectsUnknownRootKeysAndOversizeOutput() {
		Map<String, Object> root = SourceContextV2Responses.root(List.of());
		root.put("confidence", 1);

		SourceContextExtractionResult unknown = validate(root, "장소 없음");
		SourceContextExtractionResult oversize = this.mapper.validate(
				" ".repeat(SourceContextProtocolV2.MAX_OUTPUT_BYTES + 1),
				"장소 없음",
				EXTRACTION);

		assertThat(unknown.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
		assertThat(oversize.outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
	}

	@Test
	void redactsNestedSnapshotDebugStrings() {
		String caption = "A카페\n포토존이 있어요\n매일 10:00 - 20:00";
		Map<String, Object> place = SourceContextV2Responses.place("A카페", "A카페");
		place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		place.put("summary", SourceContextV2Responses.summary(
				"포토존이 있어요.", List.of("포토존이 있어요")));
		place.put("keywords", List.of(SourceContextV2Responses.textItem(
				"포토존", "포토존이 있어요")));
		place.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"매일 10:00 - 20:00", "매일 10:00 - 20:00")));

		SourceContextSnapshot snapshot = validate(
				SourceContextV2Responses.root(List.of(place)), caption).snapshot();
		CaptionEvidenceRef ref = new CaptionEvidenceRef(EvidenceChannel.CAPTION, 0, 1);
		String nested = List.of(
				snapshot.extraction().toString(),
				snapshot.sourcePresentation().toString(),
				snapshot.placeContexts().getFirst().toString(),
				snapshot.placeContexts().getFirst().identityContext().toString(),
				snapshot.placeContexts().getFirst().placeContext().toString(),
				snapshot.placeContexts().getFirst().placeContext().summary().toString(),
				snapshot.placeContexts().getFirst().placeContext().keywords().getFirst().toString(),
				snapshot.placeContexts().getFirst().placeContext().businessHours().getFirst()
					.toString(),
				new SourceContextSnapshot.Title("비밀 제목", List.of(ref)).toString(),
				new SourceContextSnapshot.Tag(
						SourceContextSnapshot.TagType.THEME, "비밀 태그", ref).toString(),
				new SourceContextSnapshot.SharedPlaceClaim(
						SourceContextSnapshot.SharedAttributeType.AMENITY,
						"비밀 공통 설명", ref).toString(),
				new SourceContextSnapshot.MentionedItem(
						SourceContextSnapshot.MentionedItemType.PRODUCT,
						"비밀 상품", ref).toString()).toString();

		assertThat(nested)
			.doesNotContain(
					"포토존", "매일 10:00", "비밀", "1".repeat(64), "2".repeat(64));
	}

	private SourceContextExtractionResult validate(Map<String, Object> root, String caption) {
		return this.mapper.validate(SourceContextV2Responses.json(root), caption, EXTRACTION);
	}
}
