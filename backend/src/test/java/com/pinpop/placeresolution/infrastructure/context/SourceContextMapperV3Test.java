package com.pinpop.placeresolution.infrastructure.context;

import java.util.List;
import java.util.Map;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SourceContextMapperV3Test {
	private static Map<String, Object> place(String name, String address, String description) {
		var place = SourceContextV2Responses.place(name, name);
		place.put("addressHint", SourceContextV2Responses.field(address, address));
		place.put("entryEvidenceQuote", null);
		if (description != null) {
			place.put("attribution", Map.of("status", "AVAILABLE", "ambiguousEvidenceQuotes", List.of()));
			place.put("summary", Map.of("value", "게시글에는 " + description + "라고 적혀 있어요.", "evidenceQuotes", List.of(description)));
			place.put("keywords", List.of(Map.of("text", description, "evidenceQuote", description)));
		}
		return place;
	}
	private static com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult run(
			String caption, List<Map<String, Object>> places, List<Map<String, Object>> mentions) {
		var root = SourceContextV2Responses.root(places);
		root.put("nonCandidateMentions", mentions);
		return new SourceContextMapperV3().validate(CollectionContextJson.canonicalMapper().writeValueAsString(root),
				caption, new SourceContextProfileV3().extraction());
	}

	@Test void coffeeAndBrailleSeparatorsKeepFollowingDescriptionsWithRepeatedNames() {
		String caption = "대구 삼덕동 카페 ⠀ ☕️찰리탱고에디션 @charlie 📍대구 중구 달구벌대로443길 39 찰리탱고에디션은 크림커피 맛집 ⠀ ☕️이얼즈 킷사 @years.daegu 📍대구 중구 달구벌대로447길 43 1층 이얼즈 킷사는 콘센트 제공 ⠀ ☕️에이지트 커피 @agitcoffee_ 📍대구 중구 동덕로 123-19 1층 에이지트 커피 라떼가 맛있는 공간";
		var result = run(caption, List.of(place("찰리탱고에디션", "대구 중구 달구벌대로443길 39", "크림커피 맛집"),
				place("이얼즈 킷사", "대구 중구 달구벌대로447길 43 1층", "콘센트 제공"),
				place("에이지트 커피", "대구 중구 동덕로 123-19 1층", "라떼가 맛있는 공간")), List.of());
		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().schemaVersion()).isEqualTo(SourceContextSnapshot.QUALITY_SCHEMA_VERSION);
		assertThat(result.snapshot().placeContexts()).hasSize(3).allSatisfy(p -> {
			assertThat(p.placeContext().summary()).isNotNull();
			assertThat(p.placeContext().keywords()).hasSize(1);
		});
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
		var canonicalizer = new SourceContextCanonicalizer();
		var restored = canonicalizer.readSnapshot(CollectionContextJson.canonicalMapper().readTree(result.digests().canonicalOutputJson()), CollectionContextJson.canonicalMapper());
		assertThat(canonicalizer.digests(caption, restored).canonicalOutputJson()).isEqualTo(result.digests().canonicalOutputJson());
	}

	@Test void repeatedBusinessAliasIsRemovedOnlyWhenItTrailsACompleteAddress() {
		String repeatedCaption = "#찰리탱고에디션 📍대구 중구 달구벌대로443길 39 찰리탱고에디션(CTE)";
		var repeated = run(repeatedCaption,
				List.of(place("찰리탱고에디션", "대구 중구 달구벌대로443길 39 찰리탱고에디션(CTE)", null)), List.of());
		assertThat(repeated.snapshot()).as(repeated.outcome().toString()).isNotNull();
		assertThat(repeated.snapshot().placeContexts().getFirst().identityContext().addressHint().value())
				.isEqualTo("대구 중구 달구벌대로443길 39");

		String buildingCaption = "#카페명 📍대구 중구 길로 39 카페명 건물 2층";
		var building = run(buildingCaption,
				List.of(place("카페명", "대구 중구 길로 39 카페명 건물 2층", null)), List.of());
		assertThat(building.snapshot()).as(building.outcome().toString()).isNotNull();
		assertThat(building.snapshot().placeContexts().getFirst().identityContext().addressHint().value())
				.isEqualTo("대구 중구 길로 39 카페명 건물 2층");
	}

	@Test void trailingSingleIdentityAcceptsPrecedingDescription() {
		String caption = "막창 주문하면 팥빙수 제공 #낭만에대하여 @about.romance 📍 대구 중구 국채보상로125길 19 2층";
		var result = run(caption, List.of(place("낭만에대하여", "대구 중구 국채보상로125길 19 2층", "막창 주문하면 팥빙수 제공")), List.of());
		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().summary()).isNotNull();
	}

	@Test void plainClockLineDoesNotBecomeAnUnresolvedNumberedPlaceHeading() {
		String caption = "모던한 인테리어와 다양한 좌석이 있어 편하게 머물기 좋아요\n\n"
				+ "키츠네\n대구 중구 달구벌대로 2109-17\n\n11:00-22:00";
		var result = run(caption,
				List.of(place("키츠네", "대구 중구 달구벌대로 2109-17",
						"모던한 인테리어와 다양한 좌석이 있어 편하게 머물기 좋아요")),
				List.of());

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().summary()).isNotNull();
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void selfIdentifyingDescriptionsBeforeNumberedEntriesStayWithTheirNamedPlaces() {
		String highDescription = "향신료 가득한 짜이의 따스함을 품은 높은산,";
		String fishDescription = "젤라또와 커피가 어우러진 차분한 무드의 북극의열대어,";
		String caption = highDescription + "\n" + fishDescription + "\n\n"
				+ "1. #높은산\n-위치_서울 성동구 성수이로 18-1\n\n"
				+ "2. #북극의열대어\n-위치_서울 성동구 광나루로4가길 12-7 2층";
		var high = place("높은산", "서울 성동구 성수이로 18-1", highDescription);
		high.put("placeName", SourceContextV2Responses.field("높은산", "#높은산"));
		var fish = place("북극의열대어", "서울 성동구 광나루로4가길 12-7 2층", fishDescription);
		fish.put("placeName", SourceContextV2Responses.field("북극의열대어", "#북극의열대어"));
		fish.put("keywords", List.of(Map.of("text", "젤라또", "evidenceQuote", "젤라또")));

		var result = run(caption, List.of(high, fish), List.of());

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts()).hasSize(2).allSatisfy(place ->
				assertThat(place.placeContext().summary()).isNotNull());
		assertThat(result.snapshot().placeContexts().get(1).placeContext().keywords())
				.extracting(SourceContextSnapshot.Keyword::text).containsExactly("젤라또");
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void oneCharacterMenuNameSurvivesMentionedItemValidation() {
		String caption = "카페 & 바 에어드랍 커피 성수\n넓은 공간에 작업하기 좋은 테이블이 있고 티도 팔아요\n📍서울 성동구 성수이로 82 2층";
		var raw = place("에어드랍 커피 성수", "서울 성동구 성수이로 82 2층",
				"넓은 공간에 작업하기 좋은 테이블이 있고 티도 팔아요");
		raw.put("keywords", List.of(
				Map.of("text", "작업하기 좋은", "evidenceQuote", "작업하기 좋은")));
		raw.put("mentionedItems", List.of(
				Map.of("type", "SERVICE", "text", "바", "evidenceQuote", "바"),
				Map.of("type", "MENU_ITEM", "text", "티", "evidenceQuote", "티도 팔아요")));

		var result = run(caption, List.of(raw), List.of());

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords()).isEmpty();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().mentionedItems())
				.extracting(SourceContextSnapshot.MentionedItem::text).containsExactly("바", "티");
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void accountOnlyCoffeeSignatureDoesNotFenceSinglePlaceDescription() {
		String caption = "(저장•공유) #대구카페추천 나두 대구 가서 옥톡케 먹고 왔어요\n\n"
				+ "#이지지커피 @olzlzl_coffee\n\n"
				+ "사장님 정말 친절하시고 내부도 너무 아기자기 예쁨\n\n"
				+ "옥톡케 정말 부드럽고 은은한 옥수수 향과 톡톡한 식감까지 완벽했어요\n\n"
				+ "☕ @cnanniiee 팔로우 후 같이 예뿌고 맛있는 곳 다닙시다요\n\n"
				+ "꩜ 대구 중구 동덕로 84-7\n꩜ 12:00 - 21:00 | 화 off";
		var raw = place("이지지커피", "대구 중구 동덕로 84-7", null);
		raw.put("attribution", Map.of("status", "AVAILABLE", "ambiguousEvidenceQuotes", List.of()));
		raw.put("summary", Map.of("value", "사장님이 친절하시고 내부가 아기자기하며 예쁘다고 소개해요. 옥톡케는 부드럽고 은은한 옥수수 향과 톡톡한 식감이 완벽하다고 해요.",
				"evidenceQuotes", List.of("사장님 정말 친절하시고 내부도 너무 아기자기 예쁨",
						"옥톡케 정말 부드럽고 은은한 옥수수 향과 톡톡한 식감까지 완벽했어요")));
		raw.put("keywords", List.of(
				Map.of("text", "아기자기", "evidenceQuote", "아기자기"),
				Map.of("text", "친절하시고", "evidenceQuote", "친절하시고")));
		raw.put("mentionedItems", List.of(Map.of("type", "MENU_ITEM", "text", "옥톡케", "evidenceQuote", "옥톡케")));
		raw.put("businessHours", List.of(Map.of("text", "12:00 - 21:00", "evidenceQuote", "12:00 - 21:00")));

		var result = run(caption, List.of(raw), List.of());

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		var accepted = result.snapshot().placeContexts().getFirst();
		assertThat(accepted.identityContext().addressHint().value()).isEqualTo("대구 중구 동덕로 84-7");
		assertThat(accepted.placeContext().summary()).isNotNull();
		assertThat(accepted.placeContext().keywords()).extracting(SourceContextSnapshot.Keyword::text)
				.containsExactly("아기자기");
		assertThat(accepted.placeContext().mentionedItems()).extracting(SourceContextSnapshot.MentionedItem::text)
				.containsExactly("옥톡케");
		assertThat(accepted.placeContext().businessHours()).extracting(SourceContextSnapshot.BusinessHour::text)
				.containsExactly("12:00 - 21:00");
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void summaryKeepsGroundedInflectionsWhileKeywordDropsPredicateClause() {
		String caption = "예쁜 가구로 가득한 대구 봉산동 카페\n"
				+ "일반 라떼 없이 오트 라떼만 파는 독특한 곳 ! #알디씨커피\n"
				+ "일단 햇살이 정말 잘 들어와서 너무 예쁨 !!\n"
				+ "가구가 정말 예뻐서 자꾸 사진 찍게 되\n"
				+ "오트 라떼 꼬숩하이 맛있어서 꼬옥 한 번 드셔보셔요\n"
				+ "📍대구 중구 봉산동 135-14";
		var raw = place("알디씨커피", "대구 중구 봉산동 135-14", null);
		raw.put("attribution", Map.of("status", "AVAILABLE", "ambiguousEvidenceQuotes", List.of()));
		raw.put("summary", Map.of("value", "햇살이 잘 들어오고 예쁜 가구가 가득하며, 일반 라떼 없이 오트 라떼만 판매하는 독특한 곳이라고 소개해요. 오트 라떼가 꼬숩고 맛있어 추천해요.",
				"evidenceQuotes", List.of(
						"일반 라떼 없이 오트 라떼만 파는 독특한 곳 ! #알디씨커피",
						"일단 햇살이 정말 잘 들어와서 너무 예쁨 !!",
						"오트 라떼 꼬숩하이 맛있어서 꼬옥 한 번 드셔보셔요")));
		raw.put("keywords", List.of(
				Map.of("text", "예쁜 가구", "evidenceQuote", "예쁜 가구"),
				Map.of("text", "햇살이 정말 잘 들어와서", "evidenceQuote", "햇살이 정말 잘 들어와서")));
		raw.put("mentionedItems", List.of(Map.of("type", "MENU_ITEM", "text", "오트 라떼", "evidenceQuote", "오트 라떼")));

		var result = run(caption, List.of(raw), List.of());

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		var details = result.snapshot().placeContexts().getFirst().placeContext();
		assertThat(details.summary()).isNotNull();
		assertThat(details.summary().text()).contains("판매하는", "추천해요");
		assertThat(details.keywords()).extracting(SourceContextSnapshot.Keyword::text)
				.containsExactly("예쁜 가구");
		assertThat(details.mentionedItems()).extracting(SourceContextSnapshot.MentionedItem::text)
				.containsExactly("오트 라떼");
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void koreanHourRangesAndClosingConditionsSurviveAsBusinessHours() {
		String caption = "#알디씨커피 📍대구 중구 봉산동 135-14\n"
				+ "영업시간 : 8시 ~ 18시 (라스트오더 : 17시 30분)\n"
				+ "- 수요일 정기 휴무";
		var raw = place("알디씨커피", "대구 중구 봉산동 135-14", null);
		raw.put("businessHours", List.of(
				Map.of("text", "8시 ~ 18시 (라스트오더 : 17시 30분)",
						"evidenceQuote", "8시 ~ 18시 (라스트오더 : 17시 30분)"),
				Map.of("text", "수요일 정기 휴무", "evidenceQuote", "수요일 정기 휴무")));

		var result = run(caption, List.of(raw), List.of());

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().businessHours())
				.extracting(SourceContextSnapshot.BusinessHour::text)
				.containsExactly("8시 ~ 18시 (라스트오더 : 17시 30분)", "수요일 정기 휴무");
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void optionalArrayOverflowKeepsTheGroundedPlaceAndBoundedDetails() {
		String caption = "봉산동카페 감성인테리어 대구카페 반월당카페\n"
				+ "#알디씨커피 📍대구 중구 봉산동 135-14\n"
				+ "햇살이 정말 잘 들어와서 예쁜 가구 오트 라떼 햇살 가득 공간 "
				+ "아기자기 인테리어 친절한 사장님 조용한 좌석 넓은 테이블";
		var raw = place("알디씨커피", "대구 중구 봉산동 135-14", null);
		raw.put("attribution", Map.of("status", "AVAILABLE", "ambiguousEvidenceQuotes", List.of()));
		raw.put("summary", Map.of("value", "햇살이 잘 들고 예쁜 가구가 있는 공간이라고 소개해요.",
				"evidenceQuotes", List.of("햇살이 정말 잘 들어와서", "예쁜 가구")));
		raw.put("keywords", List.of(
				Map.of("text", "햇살이 정말 잘 들어와서", "evidenceQuote", "햇살이 정말 잘 들어와서"),
				Map.of("text", "예쁜 가구", "evidenceQuote", "예쁜 가구"),
				Map.of("text", "예쁜 가구", "evidenceQuote", "예쁜 가구"),
				Map.of("text", "오트 라떼", "evidenceQuote", "오트 라떼"),
				Map.of("text", "햇살 가득 공간", "evidenceQuote", "햇살 가득 공간"),
				Map.of("text", "아기자기 인테리어", "evidenceQuote", "아기자기 인테리어"),
				Map.of("text", "친절한 사장님", "evidenceQuote", "친절한 사장님"),
				Map.of("text", "조용한 좌석", "evidenceQuote", "조용한 좌석"),
				Map.of("text", "넓은 테이블", "evidenceQuote", "넓은 테이블")));

		var root = SourceContextV2Responses.root(List.of(raw));
		root.put("nonCandidateMentions", List.of());
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", null, List.of(), List.of(
						SourceContextV2Responses.tag("REGION", "대구 중구 봉산동", "대구 중구 봉산동"),
						SourceContextV2Responses.tag("CATEGORY", "봉산동카페", "봉산동카페"),
						SourceContextV2Responses.tag("THEME", "감성인테리어", "감성인테리어"),
						SourceContextV2Responses.tag("CATEGORY", "대구카페", "대구카페"),
						SourceContextV2Responses.tag("CATEGORY", "반월당카페", "반월당카페"))));
		List<com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Decision> decisions =
				new java.util.ArrayList<>();
		var result = new SourceContextMapperV3().validate(
				CollectionContextJson.canonicalMapper().writeValueAsString(root), caption,
				new SourceContextProfileV3().extraction(), decisions::add);

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().sourcePresentation().tags()).hasSize(4);
		assertThat(result.snapshot().placeContexts()).singleElement().satisfies(place -> {
			assertThat(place.placeContext().summary()).isNotNull();
			assertThat(place.placeContext().keywords()).extracting(SourceContextSnapshot.Keyword::text)
					.containsExactly("예쁜 가구", "오트 라떼", "햇살 가득 공간", "아기자기 인테리어", "친절한 사장님");
		});
		assertThat(decisions).anySatisfy(decision -> {
			assertThat(decision.fieldPath()).isEqualTo("/places/0/keywords/7");
			assertThat(decision.reason().name()).isEqualTo("CAP_EXCEEDED");
		});
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void ambiguousMultiPlaceProseDoesNotBorrowNextPlacesDescription() {
		String caption = "작업하기 좋은 공간 첫카페 대구 중구 길로 1 달콤한 파이 둘카페 대구 남구 길로 2";
		var result = run(caption, List.of(place("첫카페", "대구 중구 길로 1", "달콤한 파이"),
				place("둘카페", "대구 남구 길로 2", null)), List.of());
		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords()).isEmpty();
	}

	@Test void sharedCoffeeHeadingCannotGiveTwoPlacesTheSameDescriptionWindow() {
		String caption = "☕ 첫카페 @first\n📍대구 중구 길로 1\n작업하기 좋은 공간\n달콤한 파이 둘카페 @second\n📍대구 남구 길로 2";
		var result = run(caption, List.of(place("첫카페", "대구 중구 길로 1", "달콤한 파이"),
				place("둘카페", "대구 남구 길로 2", null)), List.of());
		assertThat(result.snapshot()).isNotNull();
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().summary()).isNull();
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	private static Map<String,Object> mention(String kind, String name, String related, String role, String scope) {
		return Map.of("kind", kind, "placeName", SourceContextV2Responses.field(name, name),
				"relatedPlaceName", SourceContextV2Responses.field(related, related), "roleEvidenceQuote", role, "scopeEvidenceQuote", scope);
	}
	@Test void jointRenovationDoesNotProveFormerName() {
		String role = "알파카페와 베타카페는 리뉴얼했어요.";
		String caption = role + "\n알파카페 📍대구 중구 길로 1\n베타카페 📍대구 남구 길로 2";
		var result = run(caption, List.of(place("알파카페", "대구 중구 길로 1", null), place("베타카페", "대구 남구 길로 2", null)),
				List.of(mention("FORMER_NAME", "알파카페", "베타카페", role, caption)));
		assertThat(result.snapshot()).isNotNull();
		assertThat(result.snapshot().placeContexts()).hasSize(2);
		assertThat(result.snapshot().contextExtraction().nonCandidateMentions()).isEmpty();
	}
	@Test void explicitRenameAndFutureAsideKeepOnePrimaryWithItsResumedDescription() {
		String rename = "북카페반월이 새로운 이름 페이지커피로 리뉴얼 오픈했어요";
		String future = "또 하나, 페이지커피 아카이브도 오픈 예정";
		String caption = rename + "\n" + future + "\n페이지커피는 콘센트 제공\n📍대구 중구 길로 1";
		var result = run(caption, List.of(place("북카페반월", null, null), place("페이지커피", "대구 중구 길로 1", "콘센트 제공"),
				place("페이지커피 아카이브", null, null)), List.of(
				mention("FORMER_NAME", "북카페반월", "페이지커피", rename, rename),
				mention("INCIDENTAL_FUTURE_PLACE", "페이지커피 아카이브", null, future, caption)));
		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts()).hasSize(1);
		assertThat(result.snapshot().placeContexts().getFirst().identityContext().placeName().value()).isEqualTo("페이지커피");
		assertThat(result.snapshot().placeContexts().getFirst().placeContext().keywords()).hasSize(1);
		assertThat(result.snapshot().contextExtraction().nonCandidateMentions()).hasSize(2);
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void explicitRenameIsGroundedFromCaptionWhenModelRewritesOneParticle() {
		String exactRename = "우리에게 익숙했던 공간인 #북카페반월 이 새로운 이름 #페이지커피\n로 리뉴얼 오픈했어요";
		String rewrittenRole = "우리에게 익숙했던 공간인 #북카페반월 은 새로운 이름 #페이지커피\n로 리뉴얼 오픈했어요";
		String caption = exactRename + "\n\n페이지커피는 책을 읽고 작업하기 좋은 공간이에요";
		var result = run(caption, List.of(place("페이지커피", null, "책을 읽고 작업하기 좋은 공간")),
				List.of(mention("FORMER_NAME", "북카페반월", "페이지커피", rewrittenRole, rewrittenRole)));

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts()).hasSize(1);
		assertThat(result.snapshot().contextExtraction().nonCandidateMentions()).singleElement()
				.satisfies(mention -> {
					assertThat(mention.kind()).isEqualTo(SourceContextSnapshot.MentionKind.FORMER_NAME);
					assertThat(mention.placeName().value()).isEqualTo("북카페반월");
					assertThat(mention.relatedPlaceContextId()).isEqualTo("pc-1");
				});
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void rebornFromFormerNameKeepsOnlyTheCurrentPrimary() {
		String rename = "(구)노더블에서 #번드시더파크 로 재탄생한 공간!";
		String caption = rename + "\n근처 카페 ‘번드시’에만 판매하던 아이스 샌드를 여기에서도 만날 수 있어요\n"
				+ "📍대구 중구 공평로 55 2층";
		var result = run(caption,
				List.of(place("번드시더파크", "대구 중구 공평로 55 2층", "아이스 샌드")),
				List.of(mention("FORMER_NAME", "노더블", "번드시더파크", rename, rename)));

		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts()).singleElement()
				.satisfies(place -> assertThat(place.identityContext().placeName().value())
						.isEqualTo("번드시더파크"));
		assertThat(result.snapshot().contextExtraction().nonCandidateMentions()).singleElement()
				.satisfies(mention -> {
					assertThat(mention.kind()).isEqualTo(SourceContextSnapshot.MentionKind.FORMER_NAME);
					assertThat(mention.placeName().value()).isEqualTo("노더블");
					assertThat(mention.relatedPlaceContextId()).isEqualTo("pc-1");
				});
		new SourceContextSnapshotValidatorV3().validate(caption, result.snapshot());
	}

	@Test void numberedAddressOnlyDoesNotInventName() {
		var raw = place(null, "국채보상로125길 19", null);
		String caption = "① 국채보상로125길 19";
		var result = run(caption, List.of(raw), List.of());
		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		var entry = result.snapshot().placeContexts().getFirst();
		assertThat(entry.identityContext().placeName().value()).isNull();
		assertThat(entry.identityKind()).isEqualTo(SourceContextSnapshot.IdentityKind.ADDRESS_ONLY);
	}
    @Test void fiveNumberedNewCafesKeepAddressesAndPlannedPrimaryOpening() {
        List<String> names=List.of("페이지커피하우스","올리브테이블","오븐마인드","퍼키하우스","리스페이스아이디");
        List<String> addresses=List.of("대구 중구 경상감영길 210 2층","대구 중구 봉산문화2길 40 1층","대구 남구 현충로 267 1층","대구 중구 국채보상로 696-7 1층 마당있는 집","대구 서구 달구벌대로 1769-7 판매시설 1004호");
        StringBuilder caption=new StringBuilder("무더운 여름, 7월에 오픈한 대구 신상 카페 5곳\n");
        List<Map<String,Object>> places=new java.util.ArrayList<>();
        for(int i=0;i<names.size();i++) {
            caption.append("①②③④⑤".charAt(i)).append(" ").append(names.get(i));
            if(i==0)caption.append(" (8월 1일 가오픈 시작)");
            caption.append(" @synthetic").append(i).append("\n- ").append(addresses.get(i)).append("\n\n");
            places.add(place(names.get(i),addresses.get(i),null));
        }
        var mapped=run(caption.toString(),places,List.of());
        assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
        assertThat(mapped.snapshot().placeContexts()).hasSize(5);
        for(int i=0;i<5;i++)assertThat(mapped.snapshot().placeContexts().get(i).identityContext().addressHint().value()).isEqualTo(addresses.get(i));
        assertThat(com.pinpop.placeresolution.application.service.KakaoQueryPolicyV2.compose(mapped.snapshot().placeContexts().get(0),"대구").query()).isEqualTo("대구 페이지커피하우스");
        assertThat(com.pinpop.placeresolution.application.service.KakaoQueryPolicyV2.compose(mapped.snapshot().placeContexts().get(2),"대구").query()).isEqualTo("대구 오븐마인드");
        new SourceContextSnapshotValidatorV3().validate(caption.toString(),mapped.snapshot());
    }
    @Test void separateBeforeNameParagraphsKeepOwnDescriptionAcrossCrLfAndEmojiOffsets() {
        String caption="😀 콘센트 제공\r\n첫카페 @first 📍대구 중구 길로 1\r\n\r\n달콤한 파이\r\n둘카페 @second 📍대구 남구 길로 2";
        var mapped=run(caption,List.of(place("첫카페","대구 중구 길로 1","콘센트 제공"),place("둘카페","대구 남구 길로 2","달콤한 파이")),List.of());
        assertThat(mapped.snapshot()).isNotNull();
        assertThat(mapped.snapshot().placeContexts()).allSatisfy(p->assertThat(p.placeContext().summary()).isNotNull());
        new SourceContextSnapshotValidatorV3().validate(caption,mapped.snapshot());
    }

    @Test void incidentalDropDiagnosticUsesOriginalModelArrayIndexAfterEarlierRejectedItem() {
        String future="또 하나, 페이지커피 아카이브도 독립 서점으로 오픈 예정";
        String caption="페이지커피 📍대구 중구 길로 1\n"+future+"\n페이지커피는 콘센트 제공";
        var primary=place("페이지커피","대구 중구 길로 1",null);
        primary.put("keywords",List.of(Map.of("text","없는 정보","evidenceQuote","없는 정보"),Map.of("text","독립 서점","evidenceQuote",future),Map.of("text","콘센트 제공","evidenceQuote","콘센트 제공")));
        var root=SourceContextV2Responses.root(List.of(primary,place("페이지커피 아카이브",null,null)));
        root.put("nonCandidateMentions",List.of(mention("INCIDENTAL_FUTURE_PLACE","페이지커피 아카이브",null,future,future)));
        List<com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Decision> decisions=new java.util.ArrayList<>();
        var mapped=new SourceContextMapperV3().validate(CollectionContextJson.canonicalMapper().writeValueAsString(root),caption,new SourceContextProfileV3().extraction(),decisions::add);
        assertThat(mapped.snapshot()).isNotNull();
        assertThat(mapped.snapshot().placeContexts().getFirst().placeContext().keywords()).extracting(k->k.text()).containsExactly("콘센트 제공");
        assertThat(decisions).anySatisfy(d->{assertThat(d.fieldPath()).isEqualTo("/places/0/keywords/1");assertThat(d.outcome().name()).isEqualTo("DROPPED");assertThat(d.reason().name()).isEqualTo("OUTSIDE_ENTRY");});
    }

    @Test void sameNameBranchesNeverShareOneDescriptionBlock() {
        String caption="☕ 같은카페 @first\n📍대구 중구 길로 1\n작업하기 좋은 공간\n달콤한 파이 같은카페 @second\n📍대구 남구 길로 2";
        var mapped=run(caption,List.of(place("같은카페","대구 중구 길로 1","달콤한 파이"),place("같은카페","대구 남구 길로 2",null)),List.of());
        assertThat(mapped.snapshot()).isNotNull();
        assertThat(mapped.snapshot().placeContexts()).hasSize(2).allSatisfy(p->assertThat(p.placeContext().summary()).isNull());
        assertThat(mapped.snapshot().placeContexts()).extracting(p->p.identityContext().addressHint().value()).containsExactly("대구 중구 길로 1","대구 남구 길로 2");
    }


    @Test void exactHashtagCityKeepsTheOriginalOwnerAndCodePointEvidenceBeforeQuerying() {
        for(String tag:List.of("#대구카페","#대구신상카페")) {
            String caption="😀 페이지커피\n동성로 카페\n"+tag;
            var entry=place("페이지커피",null,null);
            entry.put("regionHint",SourceContextV2Responses.field("대구",tag));
            var mapped=run(caption,List.of(entry),List.of());
            assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
            var identity=mapped.snapshot().placeContexts().getFirst().identityContext();
            assertThat(identity.regionHint().value()).isEqualTo("대구");
            new SourceContextSnapshotValidatorV3().validate(caption,mapped.snapshot());
            assertThat(com.pinpop.placeresolution.domain.region.NaverNamedQueryPlan.sourceEntry(
                    identity.placeName().value(),identity.addressHint().value(),identity.regionHint().value()).query())
                    .isEqualTo("대구 페이지커피");
            var invalid=place("페이지커피",null,null);
            invalid.put("regionHint",SourceContextV2Responses.field("서울",tag));
            var rejected=run(caption,List.of(invalid),List.of());
            assertThat(rejected.snapshot()==null||rejected.snapshot().placeContexts().isEmpty()
                    ||rejected.snapshot().placeContexts().getFirst().identityContext().regionHint().value()==null).isTrue();
        }
    }

	@Test void repeatedShortQuoteKeepsTheActualCafeOutsideTheFutureAside() {
		String future = "별도로 별빛카페도 오픈 예정이에요";
		String moonAddress = "서울 마포구 월드컵로 10";
		String starAddress = "서울 마포구 월드컵로 20";
		String caption = "달카페\n" + moonAddress + "\n\n" + future + "\n\n별빛카페\n" + starAddress;
		var actualStar = place("별빛카페", starAddress, null);
		var moon = place("달카페", moonAddress, null);
		var mention = mention("INCIDENTAL_FUTURE_PLACE", "별빛카페", null, future, future);
		var mapped = run(caption, List.of(moon, actualStar), List.of(mention));

		assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
		assertThat(mapped.snapshot().placeContexts()).extracting(p -> p.identityContext().placeName().value())
				.containsExactly("달카페", "별빛카페");
		var star = mapped.snapshot().placeContexts().getLast().identityContext();
		assertThat(star.placeName().evidenceRef().startCodePoint())
				.isEqualTo(caption.codePointCount(0, caption.lastIndexOf("별빛카페")));
		assertThat(star.addressHint().value()).isEqualTo(starAddress);
		assertThat(mapped.snapshot().contextExtraction().qualityCounts().excludedEntryCount()).isZero();

		var trueAside = place("별빛카페", null, null);
		trueAside.put("placeName", SourceContextV2Responses.field("별빛카페", future));
		var excluded = run(caption, List.of(moon, trueAside), List.of(mention));
		assertThat(excluded.snapshot().placeContexts()).extracting(p -> p.identityContext().placeName().value())
				.containsExactly("달카페");
		assertThat(excluded.snapshot().contextExtraction().qualityCounts().excludedEntryCount()).isOne();
	}

	@Test void multipleValidatedAsidesExcludeOnlyTheIncidentalOccurrences() {
		String first = "별도로 별빛카페도 오픈 예정이에요";
		String second = "또 하나 별빛카페 오픈 예정입니다";
		String caption = "달카페\n\n" + first + "\n\n" + second;
		var firstAside = mention("INCIDENTAL_FUTURE_PLACE", "별빛카페", null, first, first);
		var secondAside = mention("INCIDENTAL_FUTURE_PLACE", "별빛카페", null, second, second);
		var places = List.of(place("달카페", null, null), place("별빛카페", null, null));

		for (var asides : List.of(List.of(firstAside, secondAside), List.of(secondAside, firstAside))) {
			var incidental = run(caption, places, asides);
			assertThat(incidental.snapshot()).as(incidental.outcome().toString()).isNotNull();
			assertThat(incidental.snapshot().placeContexts()).extracting(p -> p.identityContext().placeName().value())
					.containsExactly("달카페");
			var counts = incidental.snapshot().contextExtraction().qualityCounts();
			assertThat(counts.excludedEntryCount()).isOne();
			assertThat(counts.dropped()).isZero();

			String actualHeading = "달카페\n\n" + first + "\n\n별빛카페\n친절한 분위기\n\n" + second;
			var actual = run(actualHeading, places, asides);
			assertThat(actual.snapshot()).as(actual.outcome().toString()).isNotNull();
			assertThat(actual.snapshot().placeContexts()).extracting(p -> p.identityContext().placeName().value())
					.containsExactly("달카페", "별빛카페");
			var name = actual.snapshot().placeContexts().getLast().identityContext().placeName();
			int ownHeading = actualHeading.indexOf("\n별빛카페\n") + 1;
			assertThat(name.evidenceRef().startCodePoint()).isEqualTo(actualHeading.codePointCount(0, ownHeading));
		}
		for (String quote : List.of(first + "\n\n" + second, first + "\n")) {
			var quotedAsides = place("별빛카페", null, null);
			quotedAsides.put("placeName", SourceContextV2Responses.field("별빛카페", quote));
			var broadQuote = run(caption, List.of(places.getFirst(), quotedAsides), List.of(firstAside, secondAside));
			assertThat(broadQuote.snapshot().contextExtraction().qualityCounts().excludedEntryCount()).isOne();
			assertThat(broadQuote.snapshot().contextExtraction().qualityCounts().dropped()).isZero();
		}

		var unproved = run(caption, places, List.of(firstAside));
		assertThat(unproved.snapshot().contextExtraction().qualityCounts().excludedEntryCount()).isZero();
	}

	@Test void plainActualNameWithoutAddressKeepsItsOwnOccurrenceAcrossSnapshotReads() {
		String future = "별도로 별빛카페도 오픈 예정이에요";
		String caption = "달카페\n\n" + future + "\n\n별빛카페\n친절한 분위기";
		var result = run(caption, List.of(place("달카페", null, null), place("별빛카페", null, null)),
				List.of(mention("INCIDENTAL_FUTURE_PLACE", "별빛카페", null, future, future)));
		assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();
		assertThat(result.snapshot().placeContexts()).hasSize(2);
		var name = result.snapshot().placeContexts().getLast().identityContext().placeName();
		assertThat(name.evidenceRef().startCodePoint()).isEqualTo(caption.codePointCount(0, caption.lastIndexOf("별빛카페")));
		var json = CollectionContextJson.canonicalMapper();
		var canonicalizer = new SourceContextCanonicalizer();
		var cached = canonicalizer.readSnapshot(json.readTree(result.digests().canonicalOutputJson()), json);
		assertThat(canonicalizer.digests(caption, cached).canonicalOutputJson())
				.isEqualTo(result.digests().canonicalOutputJson());
	}

	@Test void truncatedAddressOnlyAnchorFailsWhileAnExactBuildingAndFloorSurvive() {
		String base = "서울 성동구 뚝섬로7길 6";
		for (String continuation : List.of("0", "-2", " - 2", "０")) {
			var rejected = run("📍 " + base + continuation, List.of(place(null, base, null)), List.of());
			assertThat(rejected.snapshot()).as("original suffix %s", continuation).isNull();
		}
		String address = base + "-2 2층 205호";
		var mapped = run("📍 " + address, List.of(place(null, address, null)), List.of());
		assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
		var identity = mapped.snapshot().placeContexts().getFirst().identityContext();
		assertThat(identity.placeName().isPresent()).isFalse();
		assertThat(identity.addressHint().value()).isEqualTo(address);
	}

	@Test void laterCompleteAddressUsesTheSameLocatorInTheCurrentSnapshotReader() {
		String address = "서울 성동구 뚝섬로7길 6";
		String caption = "😀 테스트카페\n" + address + "0\n📍 " + address + "\n2층";
		var mapped = run(caption, List.of(place("테스트카페", address, null)), List.of());
		assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
		var ref = mapped.snapshot().placeContexts().getFirst().identityContext().addressHint().evidenceRef();
		assertThat(ref.startCodePoint()).isEqualTo(caption.codePointCount(0, caption.lastIndexOf(address)));
		var canonicalizer = new SourceContextCanonicalizer();
		var json = CollectionContextJson.canonicalMapper();
		var cached = canonicalizer.readSnapshot(json.readTree(mapped.digests().canonicalOutputJson()), json);
		assertThat(canonicalizer.digests(caption, cached).canonicalOutputJson())
				.isEqualTo(mapped.digests().canonicalOutputJson());

		var current = new SourceContextProfileV3().extraction();
		var v7 = new SourceContextSnapshot.Extraction(current.modelId(), current.profileVersion(),
				"caption-source-entry-and-place-context-v7-verified-quotes", current.promptSha256(), current.schemaSha256(),
				current.mapperContractVersion());
		var root = SourceContextV2Responses.root(List.of(place("테스트카페", address, null)));
		root.put("nonCandidateMentions", List.of());
		var v8 = new SourceContextSnapshot.Extraction(current.modelId(), current.profileVersion(),
				"caption-source-entry-and-place-context-v8-quote-boundaries", current.promptSha256(), current.schemaSha256(),
				current.mapperContractVersion());
		var prior = new SourceContextMapperV3().validate(SourceContextV2Responses.json(root), caption, v8);
		assertThat(prior.snapshot().placeContexts().getFirst().identityContext().addressHint().evidenceRef()).isEqualTo(ref);
		var priorCached = canonicalizer.readSnapshot(json.readTree(prior.digests().canonicalOutputJson()), json);
		assertThat(canonicalizer.digests(caption, priorCached).canonicalOutputJson())
				.isEqualTo(prior.digests().canonicalOutputJson());

		var old = new SourceContextMapperV3().validate(SourceContextV2Responses.json(root), caption, v7);
		assertThat(old.snapshot()).as(old.outcome().toString()).isNotNull();
		var oldRef = old.snapshot().placeContexts().getFirst().identityContext().addressHint().evidenceRef();
		assertThat(oldRef.startCodePoint()).isEqualTo(caption.codePointCount(0, caption.indexOf(address)));
		var oldCached = canonicalizer.readSnapshot(json.readTree(old.digests().canonicalOutputJson()), json);
		assertThat(canonicalizer.digests(caption, oldCached).canonicalOutputJson())
				.isEqualTo(old.digests().canonicalOutputJson());
	}

}
