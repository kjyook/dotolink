package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class SourceContextOfflineCorpusTest {

	private static final ObjectMapper MAPPER = JsonMapper.builder().build();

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
	void fixesTheEightRequiredSyntheticCaptionOutcomesWithoutNetworkOrRawInstagramData() {
		List<CorpusCase> corpus = corpus();

		assertThat(corpus).extracting(CorpusCase::id).containsExactly(
				"single-place-detail",
				"single-place-identity-only",
				"theme-eight-identities",
				"theme-one-local-detail",
				"three-of-eight-menus",
				"ambiguous-description",
				"same-name-branches",
				"emoji-number-hashtag-sections");

		List<String> actualOutputDigests = new ArrayList<>();
		for (CorpusCase testCase : corpus) {
			SourceContextExtractionResult result = this.mapper.validate(
					SourceContextV2Responses.json(modelOutput(testCase.id())),
					testCase.caption(),
					EXTRACTION);
			assertThat(result.outcome().status()).as(testCase.id())
				.isEqualTo(ContextExtractionStatus.SUCCEEDED);
			assertThat(projection(result.snapshot())).as(testCase.id())
				.isEqualTo(testCase.expected());
			actualOutputDigests.add(result.digests().extractionOutputHex());
		}
		assertThat(actualOutputDigests)
			.containsExactlyElementsOf(corpus.stream()
					.map(SourceContextOfflineCorpusTest::ownedValueOutputHash).toList());
	}

	// Keep the legacy fixture hashes and extraction tuple intact: these four deliberate locator-only
	// changes isolate value normalization. Actual W2/W3/W6 identity separation is tested with JDBC.
	private static String ownedValueOutputHash(CorpusCase value) {
		return switch (value.id()) {
			case "single-place-detail" -> "c620cfa5ad87cef8f2753af3d96007e4aabbf71addad4dba7309c2f7e052409b";
			case "theme-one-local-detail" -> "2d0c20444ecd688cab662cea662ee22a014b7ba9468a75a5d575e9c31573304e";
			case "same-name-branches" -> "993e3ce53b13f7ba71fd460ef56adfe76822be6e500c5f71bb1d606897acc6a9";
			case "emoji-number-hashtag-sections" -> "dec0657929dd496e6a55cbecf8894cd2b3ceb3e2469ccd2c0fec638bafcb1d48";
			default -> value.expectedOutputSha256();
		};
	}

	private static Expected projection(SourceContextSnapshot snapshot) {
		return new Expected(
				snapshot.sourcePresentation().title().value(),
				snapshot.sourcePresentation().tags().stream()
					.map(tag -> tag.type() + ":" + tag.text()).toList(),
				snapshot.sharedPlaceClaims().stream()
					.map(claim -> claim.attributeType() + ":" + claim.text()).toList(),
				snapshot.placeContexts().stream().map(place -> new ExpectedPlace(
						place.identityContext().placeName().value(),
						place.identityContext().branchHint().value(),
						place.identityContext().addressHint().value(),
						place.placeContext().status().name(),
						place.placeContext().summary() == null
								? null : place.placeContext().summary().text(),
						place.placeContext().keywords().stream()
								.map(SourceContextSnapshot.Keyword::text).toList(),
						place.placeContext().mentionedItems().stream()
								.map(item -> item.type() + ":" + item.text()).toList(),
						place.placeContext().businessHours().stream()
								.map(SourceContextSnapshot.BusinessHour::text).toList()))
					.toList());
	}

	private static Map<String, Object> modelOutput(String id) {
		return switch (id) {
			case "single-place-detail" -> singleDetail();
			case "single-place-identity-only" -> identityOnly();
			case "theme-eight-identities" -> themeEight();
			case "theme-one-local-detail" -> themeOneDetail();
			case "three-of-eight-menus" -> threeMenus();
			case "ambiguous-description" -> ambiguous();
			case "same-name-branches" -> sameNameBranches();
			case "emoji-number-hashtag-sections" -> emojiSections();
			default -> throw new IllegalArgumentException("unexpected corpus id");
		};
	}

	private static Map<String, Object> singleDetail() {
		Map<String, Object> place = SourceContextV2Responses.place("하나카페", "하나카페");
		place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		place.put("summary", SourceContextV2Responses.summary(
				"말차라떼는 고소하고 포토존이 있어요.",
				List.of("말차라떼는 고소하고 포토존이 있어요.")));
		place.put("keywords", List.of(
				SourceContextV2Responses.textItem("말차라떼", "말차라떼는 고소하고"),
				SourceContextV2Responses.textItem("포토존", "포토존이 있어요")));
		place.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"매일 10:00 - 20:00", "매일 10:00 - 20:00")));
		Map<String, Object> root = SourceContextV2Responses.root(List.of(place));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", "성수 신상 카페", List.of("성수 신상 카페"),
				List.of(SourceContextV2Responses.tag("CATEGORY", "카페", "카페"))));
		return root;
	}

	private static Map<String, Object> identityOnly() {
		Map<String, Object> place = SourceContextV2Responses.place("하나카페", "하나카페");
		place.put("addressHint", SourceContextV2Responses.field(
				"서울 성동구 연무장길 1", "서울 성동구 연무장길 1"));
		place.put("businessHours", List.of(SourceContextV2Responses.textItem(
				"매일 10:00 - 20:00", "매일 10:00 - 20:00")));
		return SourceContextV2Responses.root(List.of(place));
	}

	private static Map<String, Object> themeEight() {
		List<Map<String, Object>> places = IntStream.rangeClosed(1, 8)
			.mapToObj(index -> {
				Map<String, Object> place =
						SourceContextV2Responses.place("카페" + index, "카페" + index);
				String address = "서울 성동구 연무장길 " + index;
				place.put("addressHint", SourceContextV2Responses.field(address, address));
				return place;
			})
			.toList();
		Map<String, Object> root = collectionRoot(places, "성수", 8,
				"조용히 공부하기 좋은 성수 카페 8곳");
		root.put("sharedPlaceClaims", List.of(SourceContextV2Responses.claim(
				"USE_CASE", "조용히 공부하기 좋은", "조용히 공부하기 좋은")));
		return root;
	}

	private static Map<String, Object> themeOneDetail() {
		Map<String, Object> first = SourceContextV2Responses.place("카페A", "카페A");
		first.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		first.put("keywords", List.of(SourceContextV2Responses.textItem(
				"말차라떼", "말차라떼가 고소해요")));
		Map<String, Object> root = collectionRoot(
				List.of(first, SourceContextV2Responses.place("카페B", "카페B")),
				"성수", 2, "분위기 좋은 성수 카페 2곳");
		root.put("sharedPlaceClaims", List.of(SourceContextV2Responses.claim(
				"ATMOSPHERE", "분위기 좋은", "분위기 좋은")));
		return root;
	}

	private static Map<String, Object> threeMenus() {
		List<Map<String, Object>> places = new ArrayList<>();
		List<String> menus = List.of("말차라떼", "레몬케이크", "소금빵");
		for (int index = 1; index <= 8; index++) {
			Map<String, Object> place = SourceContextV2Responses.place("가게" + index, "가게" + index);
			if (index <= 3) {
				String menu = menus.get(index - 1);
				place.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
				place.put("mentionedItems", List.of(SourceContextV2Responses.mentionedItem(
						"MENU_ITEM", menu, menu)));
			}
			places.add(place);
		}
		return collectionRoot(places, "대구", 8, "대구 디저트 가게 8곳");
	}

	private static Map<String, Object> ambiguous() {
		String quote = "둘 중 어느 곳인지 모호하지만 루프탑이 있어요.";
		Map<String, Object> first = SourceContextV2Responses.place("카페A", "카페A");
		first.put("attribution", SourceContextV2Responses.attribution(
				"AMBIGUOUS_ATTRIBUTION", List.of(quote)));
		return SourceContextV2Responses.root(List.of(
				first, SourceContextV2Responses.place("카페B", "카페B")));
	}

	private static Map<String, Object> sameNameBranches() {
		Map<String, Object> first = SourceContextV2Responses.place("모노", "모노");
		first.put("branchHint", SourceContextV2Responses.field("성수점", "성수점"));
		first.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		first.put("keywords", List.of(SourceContextV2Responses.textItem(
				"포토존", "포토존이 있어요")));
		Map<String, Object> second = SourceContextV2Responses.place("모노", "모노");
		second.put("branchHint", SourceContextV2Responses.field("홍대점", "홍대점"));
		second.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		second.put("keywords", List.of(SourceContextV2Responses.textItem(
				"포토존", "포토존이 있어요")));
		return SourceContextV2Responses.root(List.of(first, second));
	}

	private static Map<String, Object> emojiSections() {
		Map<String, Object> first = SourceContextV2Responses.place("카페A", "카페A");
		first.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		first.put("keywords", List.of(SourceContextV2Responses.textItem(
				"조용한 분위기", "조용한 분위기예요")));
		Map<String, Object> second = SourceContextV2Responses.place("카페B", "카페B");
		second.put("attribution", SourceContextV2Responses.attribution("AVAILABLE", List.of()));
		second.put("keywords", List.of(SourceContextV2Responses.textItem(
				"포토존", "포토존이 있어요")));
		Map<String, Object> root = collectionRoot(
				List.of(first, second), "연남", 2, "연남 카페 2곳");
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", "연남 카페 2곳", List.of("연남 카페 2곳"),
				List.of(
						SourceContextV2Responses.tag("REGION", "연남", "연남"),
						SourceContextV2Responses.tag("CATEGORY", "카페", "카페"))));
		return root;
	}

	private static Map<String, Object> collectionRoot(
			List<Map<String, Object>> places,
			String region,
			int count,
			String header) {
		Map<String, Object> root = SourceContextV2Responses.root(places);
		root.put("collectionContext", SourceContextV2Responses.collection(
				region, region, count, header));
		root.put("sourcePresentation", SourceContextV2Responses.presentation(
				"AVAILABLE", header, List.of(header), List.of(
						SourceContextV2Responses.tag("REGION", region, region))));
		return root;
	}

	private static List<CorpusCase> corpus() {
		try (InputStream stream = SourceContextOfflineCorpusTest.class.getClassLoader()
				.getResourceAsStream("place-resolution/source-context-v2/corpus.json")) {
			assertThat(stream).isNotNull();
			return MAPPER.readerForListOf(CorpusCase.class).readValue(stream);
		}
		catch (IOException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private record CorpusCase(
			String id,
			String caption,
			String expectedOutputSha256,
			Expected expected) {
	}

	private record Expected(
			String title,
			List<String> tags,
			List<String> sharedClaims,
			List<ExpectedPlace> places) {
	}

	private record ExpectedPlace(
			String placeName,
			String branchHint,
			String addressHint,
			String status,
			String summary,
			List<String> keywords,
			List<String> mentionedItems,
			List<String> businessHours) {
	}
}
