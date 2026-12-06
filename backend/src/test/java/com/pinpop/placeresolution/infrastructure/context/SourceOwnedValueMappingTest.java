package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import tools.jackson.databind.node.ObjectNode;

class SourceOwnedValueMappingTest {
	private final SourceContextMapperV2 mapper = new SourceContextMapperV2();
	private final SourceContextProfileV2 profile = new SourceContextProfileV2();

	@Test
	void preservesBranchInsideFullNameAndFullAddressFromOneBroadQuote() {
		String caption = "📍 본지르르 성수\n서울 성동구 아차산로7가길 27 3층\n성수역";
		var p = SourceContextV2Responses.place("본지르르 성수", caption);
		p.put("branchHint", SourceContextV2Responses.field("성수", caption));
		p.put("addressHint", SourceContextV2Responses.field("서울 성동구 아차산로7가길 27 3층", caption));
		p.put("regionHint", SourceContextV2Responses.field("성수역", caption));
		var r = map(List.of(p), caption);
		assertThat(r.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		var core = r.snapshot().placeContexts().getFirst().identityContext();
		assertThat(core.placeName().evidenceRef().startCodePoint()).isEqualTo(2);
		assertThat(core.branchHint().value()).isEqualTo("성수");
		assertThat(core.addressHint().value()).isEqualTo("서울 성동구 아차산로7가길 27 3층");
		assertThat(core.regionHint().value()).isEqualTo("성수역");
	}

	@Test
	void overlappingRawQuotesKeepDistinctMinimalNameAnchorsAndBeforeAfterRegions() {
		String caption = "2곳\n❶ 성수역 치르\n서울 성동구 아차산로7가길 27 3층\n❷ 푸른식탁 합정역\n서울 마포구 동교로 18 2층";
		var first = SourceContextV2Responses.place("치르", caption);
		first.put("regionHint", SourceContextV2Responses.field("성수역", caption));
		first.put("addressHint", SourceContextV2Responses.field("서울 성동구 아차산로7가길 27 3층", caption));
		var second = SourceContextV2Responses.place("푸른식탁", caption);
		second.put("regionHint", SourceContextV2Responses.field("합정역", caption));
		second.put("addressHint", SourceContextV2Responses.field("서울 마포구 동교로 18 2층", caption));
		var r = map(List.of(second, first), caption);
		assertThat(r.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(r.snapshot().placeContexts()).extracting(p -> p.identityContext().placeName().value()).containsExactly("치르", "푸른식탁");
		assertThat(r.snapshot().placeContexts()).allMatch(p -> p.identityContext().addressHint().isPresent() && p.identityContext().regionHint().isPresent());
	}

	@Test
	void isolatesMissingQuoteOutsideValueCrossEntryAndRoadOnlyBranch() {
		String caption = "2곳\n❶ 치르\n서울 성동구 성수로 27\n❷ 푸른식탁\n서울 마포구 동교로 18";
		for (var bad : List.of(SourceContextV2Responses.field("서울 마포구 동교로 18", caption),
				SourceContextV2Responses.field("서울 성동구 성수로 27", "존재하지 않는 quote"),
				SourceContextV2Responses.field("서울 성동구 성수로 27", "푸른식탁"))) {
			var first = SourceContextV2Responses.place("치르", "치르");
			first.put("addressHint", bad);
			first.put("branchHint", SourceContextV2Responses.field("성수", "성수로"));
			var r = map(List.of(first, SourceContextV2Responses.place("푸른식탁", "푸른식탁")), caption);
			assertThat(r.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
			assertThat(r.snapshot().placeContexts()).hasSize(2);
			assertThat(r.snapshot().placeContexts().getFirst().identityContext().addressHint().isPresent()).isFalse();
			assertThat(r.snapshot().placeContexts().getFirst().identityContext().branchHint().isPresent()).isFalse();
		}
	}

	@Test
	void persistedCountsGateWholeCaptionSingleWithoutUsingOptionalMismatchTotal() {
		String caption = "고소한 파이가 있어요.\n📍 달빛집\n달빛집";
		var first = described("달빛집");
		var duplicate = SourceContextV2Responses.place("달빛집", "달빛집");
		var accepted = map(List.of(first, duplicate), caption);
		assertThat(accepted.counts().rawPlaceItemCount()).isEqualTo(2);
		assertThat(accepted.counts().namedPlaceCount()).isEqualTo(2);
		assertThat(accepted.counts().duplicatePlaceCount()).isEqualTo(1);
		assertThat(accepted.snapshot().placeContexts().getFirst().placeContext().summary()).isNotNull();
		var dropped = map(List.of(first, SourceContextV2Responses.place(null, null)), caption);
		assertThat(dropped.counts().rawPlaceItemCount()).isEqualTo(2);
		assertThat(dropped.counts().namedPlaceCount()).isEqualTo(1);
		assertThat(dropped.counts().duplicatePlaceCount()).isZero();
		assertThat(dropped.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();
		first.put("branchHint", SourceContextV2Responses.field("없는점", "없는점"));
		var optional = map(List.of(first), caption);
		assertThat(optional.counts().evidenceMismatchFieldCount()).isPositive();
		assertThat(optional.snapshot().placeContexts().getFirst().placeContext().summary()).isNotNull();
		for (var r : List.of(accepted, dropped, optional))
			assertThat(new SourceContextCanonicalizer().digests(caption, r.snapshot()).canonicalOutputJson())
					.isEqualTo(r.digests().canonicalOutputJson());
	}

	@Test
	void oneReturnedRowCannotPromoteAMultiOrUnknownCaptionToSingle() {
		for (String caption : List.of("고소한 파이가 있어요.\n달빛집", "2곳\n고소한 파이가 있어요.\n📍 달빛집",
				"고소한 파이가 있어요.\n❶ 달빛집\n성수역\n❷ 푸른집\n합정역",
				"고소한 파이가 있어요.\n📍 달빛집\n📍 푸른집",
				"고소한 파이가 있어요.\n📍 달빛집\n3. 푸른집\n합정역\n4. 해집\n성수역")) {
			var r = map(List.of(described("달빛집")), caption);
			assertThat(r.snapshot().placeContexts().getFirst().placeContext().summary()).as(caption).isNull();
		}
	}

	@Test
	void nameSubstringAndContextHintDoNotEraseASeparateMenuOccurrence() {
		String caption = "📍 파이하우스\n파이가 고소해요.\n서울 마포구 동교로 18";
		var p = SourceContextV2Responses.place("파이하우스", "파이하우스");
		p.put("contextHint", SourceContextV2Responses.field("파이", "파이가 고소해요."));
		p.put("addressHint", SourceContextV2Responses.field("서울 마포구 동교로 18", "서울 마포구 동교로 18"));
		p.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		p.put("mentionedItems", List.of(SourceContextV2Responses.mentionedItem("MENU_ITEM", "파이", "파이가 고소해요."),
				SourceContextV2Responses.mentionedItem("OTHER", "파이하우스", "파이하우스"),
				SourceContextV2Responses.mentionedItem("OTHER", "서울 마포구 동교로 18", "서울 마포구 동교로 18")));
		var r = map(List.of(p), caption);
		assertThat(r.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(r.snapshot().placeContexts().getFirst().placeContext().mentionedItems()).extracting(SourceContextSnapshot.MentionedItem::text)
				.containsExactly("파이");
	}

	@ParameterizedTest
	@ValueSource(strings = { "영업", "운영", "숙성", "대기", "이동", "행사" })
	void hoursKeepWholeOwnedContextAndRejectNonOperatingDurations(String context) {
		String quote = context + " 12:00 - 20:00";
		String caption = "📍 달빛집\n" + quote;
		var p = SourceContextV2Responses.place("달빛집", "달빛집");
		p.put("businessHours", List.of(SourceContextV2Responses.textItem("12:00 - 20:00", quote)));
		var r = map(List.of(p), caption);
		var hours = r.snapshot().placeContexts().getFirst().placeContext().businessHours();
		if (List.of("영업", "운영").contains(context)) {
			assertThat(hours).hasSize(1);
			assertThat(hours.getFirst().evidenceRef().endCodePoint() - hours.getFirst().evidenceRef().startCodePoint())
					.isEqualTo(quote.codePointCount(0, quote.length()));
		} else assertThat(hours).isEmpty();
		assertThat(new SourceContextCanonicalizer().digests(caption, r.snapshot()).canonicalOutputJson()).isEqualTo(r.digests().canonicalOutputJson());
	}

	@Test
	void missingModelRowsRemainShortfallAndMalformedVariantsRemainTyped() {
		var fixture = SourceOwnedEvidenceCorpus.fixture("nine-numbered-regions");
		var shortened = (ObjectNode) fixture.get("narrow").deepCopy();
		((tools.jackson.databind.node.ArrayNode) shortened.get("places")).remove(8);
		var r = mapper.validate(shortened.toString(), fixture.get("caption").stringValue(), profile.extraction());
		assertThat(r.snapshot().placeContexts()).hasSize(8);
		assertThat(r.outcome().reasonCode()).isEqualTo("DECLARED_COUNT_SHORTFALL");
		assertThat(mapper.validate(shortened.toString().substring(0, 20), "달빛집", profile.extraction()).outcome().status())
				.isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
		var place = SourceContextV2Responses.place("달빛집", "달빛집");
		place.put("addressHint", SourceContextV2Responses.field("서울", null));
		assertThat(map(List.of(place), "달빛집").outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
	}

	@Test
	void generatedPostNameTitleAndTagUseOwnedEvidenceWithoutLiteralGeneratedValue() {
		String caption = "[광고]\n📍 달빛집\n담백한 파이가 고소해요.";
		var root = SourceContextV2Responses.root(List.of(SourceContextV2Responses.place("달빛집", "달빛집")));
		root.put("sourcePresentation", SourceContextV2Responses.presentation("AVAILABLE", "담백한 파이 한 접시",
				List.of("담백한 파이가 고소해요."), List.of(SourceContextV2Responses.tag("THEME", "담백한 파이", caption))));
		var mapped = mapper.validate(SourceContextV2Responses.json(root), caption, profile.extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(mapped.snapshot().sourcePresentation().title().value()).isEqualTo("담백한 파이 한 접시");
		assertThat(mapped.snapshot().sourcePresentation().tags()).hasSize(1);
	}

	@Test
	void paddedCopiedValuesCannotEscapeTheTypedMapperBoundary() {
		var badName = SourceContextV2Responses.place(" 달빛집", "📍 달빛집");
		assertThat(map(List.of(badName), "📍 달빛집").outcome().status()).isEqualTo(ContextExtractionStatus.INVALID_OUTPUT);
		var place = SourceContextV2Responses.place("달빛집", "달빛집");
		place.put("branchHint", SourceContextV2Responses.field(" 성수점", "달빛집 성수점"));
		var mapped = map(List.of(place), "📍 달빛집 성수점");
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(mapped.snapshot().placeContexts().getFirst().identityContext().branchHint().isPresent()).isFalse();
	}

	@Test
	void boundaryQuotesPreserveTheSameSnapshotAndDoNotCrossSourceHeaders() {
		for (var fixture : SourceOwnedEvidenceCorpus.fixture("ownership-boundaries")) {
			String caption = fixture.get("caption").stringValue();
			var narrow = mapper.validate(fixture.get("narrow").toString(), caption, profile.extraction());
			var broad = mapper.validate(fixture.get("broad").toString(), caption, profile.extraction());
			assertThat(narrow.outcome().status().name()).as(fixture.get("id").stringValue()).isEqualTo(fixture.get("status").stringValue());
			assertThat(broad.snapshot()).isEqualTo(narrow.snapshot());
			assertThat(broad.digests().canonicalOutputJson()).isEqualTo(narrow.digests().canonicalOutputJson());
			assertThat(broad.digests().extractionOutputSha256()).isEqualTo(narrow.digests().extractionOutputSha256());
			for (int i = 0; i < narrow.snapshot().placeContexts().size(); i++) {
				var identity = narrow.snapshot().placeContexts().get(i).identityContext();
				var wire = fixture.get("wire").get("places").get(i);
				assertThat(identity.placeName().evidenceRef().startCodePoint()).isEqualTo(wire.at("/placeName/evidence/startCodePoint").intValue());
				assertThat(identity.addressHint().value()).isEqualTo(wire.at("/addressHint/value").isNull() ? null : wire.at("/addressHint/value").stringValue());
				assertThat(identity.regionHint().value()).isEqualTo(wire.at("/regionHint/value").isNull() ? null : wire.at("/regionHint/value").stringValue());
			}
		}
	}

	@Test
	void duplicateSelectionIgnoresRawQuoteWidthAndKeepsPersistedCountMeaning() {
		String caption = "고소한 파이가 있어요.\n📍 달빛집\n달빛집";
		var first = described("달빛집");
		var duplicate = SourceContextV2Responses.place("달빛집", "달빛집");
		var narrow = map(List.of(first, duplicate), caption);
		duplicate.put("placeName", SourceContextV2Responses.field("달빛집", caption));
		var broad = map(List.of(first, duplicate), caption);
		assertThat(broad.snapshot()).isEqualTo(narrow.snapshot());
		assertThat(broad.digests().canonicalOutputJson()).isEqualTo(narrow.digests().canonicalOutputJson());
		assertThat(broad.digests().extractionOutputSha256()).isEqualTo(narrow.digests().extractionOutputSha256());
		assertThat(broad.counts().rawPlaceItemCount()).isEqualTo(2);
		assertThat(broad.counts().namedPlaceCount()).isEqualTo(2);
		assertThat(broad.counts().duplicatePlaceCount()).isEqualTo(1);
		assertThat(broad.snapshot().placeContexts().getFirst().placeContext().summary()).isNotNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "서울 중구 남산동1가 2", "서울 중구 남산동1가 2-1", "서울 성동구 성수동 2-1", "서울 마포구 동교로 18-1" })
	void lotAddressCannotBecomeAMenuEvenWithoutAnAddressHint(String address) {
		String caption = "📍 달빛집\n주소: " + address;
		var place = SourceContextV2Responses.place("달빛집", "달빛집");
		place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		place.put("mentionedItems", List.of(SourceContextV2Responses.mentionedItem("MENU_ITEM", address, address)));
		var result = map(List.of(place), caption);
		assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().mentionedItems()).isEmpty();
		assertThat(new SourceContextCanonicalizer().digests(caption, result.snapshot()).canonicalOutputJson()).isEqualTo(result.digests().canonicalOutputJson());
	}

	@Test
	void numericProseAndUnrelatedDuplicateKeepOwnedDescriptions() {
		for (var fixture : SourceOwnedEvidenceCorpus.fixture("bot-regressions")) {
			String caption = fixture.get("caption").stringValue();
			var mapped = mapper.validate(fixture.get("model").toString(), caption, profile.extraction());
			assertThat(mapped.outcome().status().name()).as(fixture.get("id").stringValue()).isEqualTo(fixture.get("status").stringValue());
			var detail = mapped.snapshot().placeContexts().get(fixture.get("index").intValue()).placeContext();
			assertThat(detail.summary() == null ? null : detail.summary().text()).isEqualTo(
					fixture.get("summary").isNull() ? null : fixture.get("summary").stringValue());
			assertThat(mapped.snapshot().sourcePresentation().title().value()).isEqualTo(
					fixture.get("title") == null || fixture.get("title").isNull() ? null : fixture.get("title").stringValue());
			assertThat(detail.keywords()).hasSize(fixture.get("keywordCount").intValue());
			assertThat(detail.mentionedItems()).hasSize(fixture.get("itemCount").intValue());
			assertThat(new SourceContextCanonicalizer().digests(caption, mapped.snapshot()).canonicalOutputJson()).isEqualTo(mapped.digests().canonicalOutputJson());
		}
	}

	@Test
	void resumedPlaceListKeepsItsFenceWhenTheModelOmitsTheLaterPlace() {
		String caption = "고소한 파이가 있어요.\n❶ 달빛집\n성수역\n메뉴\n1. 파이\n❷ 푸른집\n합정역\n서울 마포구 동교로 18\n커피가 맛있어요.";
		var first = described("달빛집");
		first.put("addressHint", SourceContextV2Responses.field("서울 마포구 동교로 18", caption));
		first.put("keywords", List.of(SourceContextV2Responses.textItem("커피", "커피가 맛있어요.")));
		for (var places : List.of(List.of(first), List.of(first, SourceContextV2Responses.place("푸른집", "푸른집")))) {
			var result = map(places, caption);
			assertThat(result.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
			assertThat(result.snapshot().placeContexts()).hasSize(places.size());
			assertThat(result.snapshot().placeContexts().getFirst().identityContext().addressHint().isPresent()).isFalse();
			assertThat(result.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();
			assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords()).isEmpty();
			assertThat(new SourceContextCanonicalizer().digests(caption, result.snapshot()).canonicalOutputJson()).isEqualTo(result.digests().canonicalOutputJson());
		}
	}

	@Test
	void aDeclaredHeaderCountStillVetoesWholeCaptionSingle() {
		var result = map(List.of(described("달빛집")), "2곳\n고소한 파이가 있어요.\n📍 달빛집\n주차는 2곳 가능해요.");
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();
	}

	private static Map<String, Object> described(String name) {
		var p = SourceContextV2Responses.place(name, name);
		p.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		p.put("summary", SourceContextV2Responses.summary("파이가 고소해요.", List.of("고소한 파이가 있어요.")));
		return p;
	}
	private SourceContextExtractionResult map(List<Map<String, Object>> places, String caption) {
		return mapper.validate(SourceContextV2Responses.json(SourceContextV2Responses.root(places)), caption, profile.extraction());
	}
}
