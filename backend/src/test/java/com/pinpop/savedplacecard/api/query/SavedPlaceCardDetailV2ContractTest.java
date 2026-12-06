package com.pinpop.savedplacecard.api.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.BusinessHours;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.CaptionBusinessHours;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.Citation;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.Fact;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.MentionedItem;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.PlaceEnrichment;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.SharedPlaceClaim;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.SourceContext;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.SummaryItem;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class SavedPlaceCardDetailV2ContractTest {

	private static final UUID SIGNATURE_FACT = uuid("40000000-0000-4000-8000-000000000149");
	private static final UUID MENU_FACT = uuid("40000000-0000-4000-8000-000000000150");
	private static final UUID PARKING_FACT = uuid("40000000-0000-4000-8000-000000000151");
	private static final UUID PRICE_FACT = uuid("40000000-0000-4000-8000-000000000152");
	private static final UUID GENERAL_CITATION = uuid("50000000-0000-4000-8000-000000000149");
	private static final UUID MENU_CITATION = uuid("50000000-0000-4000-8000-000000000150");
	private static final UUID PARKING_CITATION = uuid("50000000-0000-4000-8000-000000000151");
	private static final UUID PRICE_CITATION = uuid("50000000-0000-4000-8000-000000000152");
	private static final UUID HOURS_CITATION = uuid("50000000-0000-4000-8000-000000000153");
	private static final Instant RESEARCHED = Instant.parse("2026-09-01T00:00:00Z");

	@Test
	void emitsCanonicalReadyProjectionAfterRemovingOnlyTheFixtureTerminalLf() {
		ResponseEntity<byte[]> response = SavedPlaceCardDetailV2HttpResponses.detail(ready());

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(response.getHeaders().getCacheControl())
				.isEqualTo("private, no-store, max-age=0");
		assertThat(response.getBody())
				.containsExactly(fixtureWithoutSingleTerminalLf("detail-v2-ready.json"));
	}

	@Test
	void sourceOwnedTextKeepsWhitespaceLineBreaksAndNonNfcAcrossV2Json() {
		SavedPlaceCardDetail inherited = SavedPlaceCardQueryContractTest.detail();
		UUID source = inherited.sources().items().getFirst().id();
		String original = " \t가  \r\n다음 줄\n ";
		SourceContext context = new SourceContext(source, "pc-1", "AVAILABLE", original,
				List.of(original), List.of(new MentionedItem("OTHER", original)),
				List.of(new CaptionBusinessHours(original)));
		SavedPlaceCardDetailV2 detail = new SavedPlaceCardDetailV2(inherited,
				List.of(context), List.of(new SharedPlaceClaim(source, "ATMOSPHERE", original)), null);

		ResponseEntity<byte[]> response = SavedPlaceCardDetailV2HttpResponses.detail(detail);
		JsonNode json = SavedPlaceCardQueryJson.mapper().readTree(response.getBody());
		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(json.at("/sourceContexts/0/summary").asString()).isEqualTo(original);
		assertThat(json.at("/sourceContexts/0/keywords/0").asString()).isEqualTo(original);
		assertThat(json.at("/sourceContexts/0/mentionedItems/0/text").asString()).isEqualTo(original);
		assertThat(json.at("/sourceContexts/0/businessHours/0/text").asString()).isEqualTo(original);
		assertThat(json.at("/sharedPlaceClaims/0/text").asString()).isEqualTo(original);
	}

	@Test
	void sourceOwnedTextEnforcesExactByteBoundsAndRejectsNulAndBrokenUnicode() {
		UUID source = SavedPlaceCardQueryContractTest.detail().sources().items().getFirst().id();
		assertThatCode(() -> new SourceContext(source, "pc-1", "AVAILABLE", "A".repeat(600),
				List.of("A".repeat(64)), List.of(new MentionedItem("OTHER", "A".repeat(128))),
				List.of(new CaptionBusinessHours("A".repeat(256))))).doesNotThrowAnyException();
		assertThatCode(() -> new SharedPlaceClaim(source, "ATMOSPHERE", "A".repeat(256)))
				.doesNotThrowAnyException();
		for (String invalid : List.of("", "\u0000", "\ud800", "A".repeat(601))) {
			assertThatThrownBy(() -> new SourceContext(source, "pc-1", "AVAILABLE", invalid,
					List.of(), List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> new SourceContext(source, "pc-1", "AVAILABLE", null,
				List.of("A".repeat(65)), List.of(), List.of()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new MentionedItem("OTHER", "A".repeat(129)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new CaptionBusinessHours("A".repeat(257)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new SharedPlaceClaim(source, "ATMOSPHERE", "A".repeat(257)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void v2DecoderRejectsQueryBodyUppercaseAndAdditionalSegments() {
		UUID cardId = SavedPlaceCardQueryContractTest.detail().card().id();
		MockHttpServletRequest valid = new MockHttpServletRequest(
				"GET", "/api/v2/saved-place-cards/" + cardId);
		assertThat(SavedPlaceCardQueryRequestDecoder.detailV2(valid))
				.isEqualTo(new SavedPlaceCardQueryRequestDecoder.DetailAccepted(cardId));

		for (String path : List.of(
				"/api/v2/saved-place-cards/ABCDEF00-0000-4000-8000-000000000149",
				"/api/v2/saved-place-cards/" + cardId + "/extra",
				"/api/v1/saved-place-cards/" + cardId)) {
			MockHttpServletRequest invalid = new MockHttpServletRequest("GET", path);
			assertThat(SavedPlaceCardQueryRequestDecoder.detailV2(invalid))
					.as(path).isInstanceOf(SavedPlaceCardQueryRequestDecoder.DetailRejected.class);
		}
		MockHttpServletRequest query = new MockHttpServletRequest(
				"GET", "/api/v2/saved-place-cards/" + cardId);
		query.setQueryString("x=1");
		assertThat(SavedPlaceCardQueryRequestDecoder.detailV2(query))
				.isInstanceOf(SavedPlaceCardQueryRequestDecoder.DetailRejected.class);
	}

	@Test
	void strictModelRejectsCrossSourceClaimsOrphanCitationsAndWrongHoursIdentity() {
		SavedPlaceCardDetail inherited = SavedPlaceCardQueryContractTest.detail();
		SavedPlaceCardDetailV2 canonical = ready();
		assertThatThrownBy(() -> new SavedPlaceCardDetailV2(inherited,
				canonical.sourceContexts(), List.of(new SharedPlaceClaim(
					uuid("70000000-0000-4000-8000-000000000149"),
					"AMENITY", "주차 가능")), canonical.placeEnrichment()))
				.isInstanceOf(IllegalArgumentException.class);

		Citation orphan = new Citation(uuid("70000000-0000-4000-8000-000000000149"),
				"GENERAL_WEB_PAGE", "TAVILY_SEARCH", "https://example.org/orphan", "Orphan",
				null, RESEARCHED);
		PlaceEnrichment enrichment = canonical.placeEnrichment();
		assertThatThrownBy(() -> new SavedPlaceCardDetailV2(inherited,
				canonical.sourceContexts(), canonical.sharedPlaceClaims(), new PlaceEnrichment(
					enrichment.status(), enrichment.researchedAt(), enrichment.facts(),
					concat(enrichment.citations(), orphan), enrichment.summaryItems(),
					enrichment.keywords(), enrichment.businessHours())))
				.isInstanceOf(IllegalArgumentException.class);

		Citation wrongHours = new Citation(HOURS_CITATION, "KAKAO_MAP_PLACE_PAGE",
				"TAVILY_EXTRACT", "https://place.map.kakao.com/999", null, null, RESEARCHED);
		assertThatThrownBy(() -> new SavedPlaceCardDetailV2(inherited,
				canonical.sourceContexts(), canonical.sharedPlaceClaims(), new PlaceEnrichment(
					enrichment.status(), enrichment.researchedAt(), enrichment.facts(),
					enrichment.citations().stream()
							.map(citation -> citation.id().equals(HOURS_CITATION)
									? wrongHours : citation)
							.toList(),
					enrichment.summaryItems(), enrichment.keywords(), enrichment.businessHours())))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void nullPreparingAndFailedRemainDistinctWithoutInventedData() {
		SavedPlaceCardDetail inherited = SavedPlaceCardQueryContractTest.detail();
		assertThat(new SavedPlaceCardDetailV2(inherited, List.of(), List.of(), null)
				.placeEnrichment()).isNull();
		for (var state : List.of(
				new PlaceEnrichment("PREPARING", null, List.of(), List.of(), List.of(),
						List.of(), new BusinessHours("NOT_READY", null, null, List.of())),
				new PlaceEnrichment("FAILED", null, List.of(), List.of(), List.of(),
						List.of(), new BusinessHours("FAILED", null, null, List.of())))) {
			assertThat(new SavedPlaceCardDetailV2(inherited, List.of(), List.of(), state)
					.placeEnrichment().status()).isEqualTo(state.status());
		}
	}

	@Test
	void structuredHoursRejectsScheduleLinesAndAConflictWithoutAnySurvivor() {
		ObjectNode scheduleLines = hoursValue();
		scheduleLines.set("scheduleLines", array());
		assertThatThrownBy(() -> SavedPlaceCardDetailV2
				.requireValidBusinessHoursValue(scheduleLines))
				.isInstanceOf(IllegalArgumentException.class);

		ObjectNode noSurvivor = hoursValue();
		for (JsonNode day : noSurvivor.get("days")) {
			((ObjectNode) day).put("status", "NOT_STATED");
			((ObjectNode) day).set("openIntervals", array());
			((ObjectNode) day).set("breakIntervals", array());
		}
		noSurvivor.set("exceptions", array());
		assertThatThrownBy(() -> SavedPlaceCardDetailV2
				.requireValidBusinessHoursValue(noSurvivor))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static SavedPlaceCardDetailV2 ready() {
		SavedPlaceCardDetail inherited = SavedPlaceCardQueryContractTest.detail();
		UUID representativeSourceId = inherited.sources().items().get(0).id();
		UUID otherSourceId = inherited.sources().items().get(1).id();
		SourceContext representativeContext = new SourceContext(representativeSourceId,
				"pc-1", "AVAILABLE",
				"한정 굿즈와 커스텀 체험을 소개해요.", List.of("한정 굿즈", "커스텀 체험"),
				List.of(new MentionedItem("PRODUCT", "한정 굿즈")),
				List.of(new CaptionBusinessHours("매일 10:00 - 20:00")));
		SourceContext otherContext = new SourceContext(otherSourceId, "pc-1",
				"NOT_STATED_FOR_PLACE", null, List.of(), List.of(), List.of());
		Fact signature = new Fact(SIGNATURE_FACT, "SIGNATURE_FEATURE", signature(),
				List.of(GENERAL_CITATION));
		Fact menu = new Fact(MENU_FACT, "REPRESENTATIVE_MENU", menu(),
				List.of(MENU_CITATION));
		Fact parking = new Fact(PARKING_FACT, "PARKING", parking(),
				List.of(PARKING_CITATION));
		Fact price = new Fact(PRICE_FACT, "PRICE_RANGE", price(),
				List.of(PRICE_CITATION));
		Citation general = new Citation(GENERAL_CITATION, "GENERAL_WEB_PAGE", "TAVILY_SEARCH",
				"https://example.com/pinpop", "핀팝 카페 안내", null, RESEARCHED);
		Citation menuCitation = new Citation(MENU_CITATION, "GENERAL_WEB_PAGE", "TAVILY_SEARCH",
				"https://example.org/menu", "메뉴 안내", null, RESEARCHED);
		Citation parkingCitation = new Citation(PARKING_CITATION, "GENERAL_WEB_PAGE",
				"TAVILY_SEARCH", "https://example.net/parking", "주차 안내", null, RESEARCHED);
		Citation priceCitation = new Citation(PRICE_CITATION, "GENERAL_WEB_PAGE", "TAVILY_SEARCH",
				"https://pinpop.example/price", "가격 안내", null, RESEARCHED);
		Citation hours = new Citation(HOURS_CITATION, "KAKAO_MAP_PLACE_PAGE", "TAVILY_EXTRACT",
				inherited.place().externalUrl(), null, null, RESEARCHED);
		SummaryItem signatureSummary = new SummaryItem("SIGNATURE", "한정 굿즈를 판매해요.",
				List.of(SIGNATURE_FACT), List.of(GENERAL_CITATION), List.of("한정 굿즈"));
		SummaryItem menuSummary = new SummaryItem("MENU", "시그니처 라떼가 대표 메뉴예요.",
				List.of(MENU_FACT), List.of(MENU_CITATION), List.of("시그니처 라떼"));
		SummaryItem parkingSummary = new SummaryItem("PARKING", "주차할 수 있어요.",
				List.of(PARKING_FACT), List.of(PARKING_CITATION), List.of("주차 가능"));
		SummaryItem priceSummary = new SummaryItem("PRICE", "디저트 가격은 12000원~18000원이에요.",
				List.of(PRICE_FACT), List.of(PRICE_CITATION),
				List.of("디저트 12000원~18000원"));
		return new SavedPlaceCardDetailV2(inherited,
				List.of(representativeContext, otherContext),
				List.of(
						new SharedPlaceClaim(representativeSourceId, "ATMOSPHERE", "감각적인 공간"),
						new SharedPlaceClaim(otherSourceId, "USE_CASE", "친구와 방문")),
				new PlaceEnrichment("READY", RESEARCHED,
						List.of(signature, menu, parking, price),
						List.of(general, menuCitation, parkingCitation, priceCitation, hours),
						List.of(signatureSummary, menuSummary, parkingSummary, priceSummary),
						List.of("한정 굿즈", "시그니처 라떼", "주차 가능", "디저트 12000원~18000원"),
						new BusinessHours("AVAILABLE", hoursValue(), RESEARCHED,
								List.of(HOURS_CITATION))));
	}

	private static ObjectNode signature() {
		ObjectNode value = object();
		value.put("label", "한정 굿즈");
		value.put("predicate", "SELLS");
		return value;
	}

	private static ObjectNode menu() {
		ObjectNode value = object();
		value.put("name", "시그니처 라떼");
		return value;
	}

	private static ObjectNode parking() {
		ObjectNode value = object();
		value.put("availability", "AVAILABLE");
		return value;
	}

	private static ObjectNode price() {
		ObjectNode value = object();
		value.put("currency", "KRW");
		value.put("minimumKrw", 12_000);
		value.put("maximumKrw", 18_000);
		value.put("basis", "ITEM");
		value.put("subject", "디저트");
		return value;
	}

	private static ObjectNode hoursValue() {
		ObjectNode root = object();
		root.put("timeZone", "Asia/Seoul");
		ArrayNode days = array();
		days.add(day("MON", "OPEN", List.of(interval("10:00", "20:00")),
				List.of(interval("14:00", "15:00"))));
		days.add(day("TUE", "CLOSED", List.of(), List.of()));
		days.add(day("WED", "OPEN_24_HOURS", List.of(), List.of()));
		for (String name : List.of("THU", "FRI", "SAT", "SUN")) {
			days.add(day(name, "NOT_STATED", List.of(), List.of()));
		}
		root.set("days", days);
		ArrayNode exceptions = array();
		ObjectNode holiday = object();
		holiday.put("kind", "PUBLIC_HOLIDAY");
		holiday.put("label", "공휴일");
		holiday.put("status", "CLOSED");
		holiday.set("openIntervals", array());
		holiday.set("breakIntervals", array());
		exceptions.add(holiday);
		root.set("exceptions", exceptions);
		return root;
	}

	private static ObjectNode day(
			String name, String status, List<ObjectNode> opens, List<ObjectNode> breaks) {
		ObjectNode value = object();
		value.put("day", name);
		value.put("status", status);
		ArrayNode openIntervals = array();
		opens.forEach(openIntervals::add);
		value.set("openIntervals", openIntervals);
		ArrayNode breakIntervals = array();
		breaks.forEach(breakIntervals::add);
		value.set("breakIntervals", breakIntervals);
		return value;
	}

	private static ObjectNode interval(String start, String end) {
		ObjectNode value = object();
		value.put("start", start);
		value.put("end", end);
		value.put("endsNextDay", false);
		return value;
	}

	private static <T> List<T> concat(List<T> values, T extra) {
		java.util.ArrayList<T> result = new java.util.ArrayList<>(values);
		result.add(extra);
		return List.copyOf(result);
	}

	private static byte[] fixtureWithoutSingleTerminalLf(String name) {
		try {
			byte[] bytes = SavedPlaceCardDetailV2ContractTest.class.getClassLoader()
					.getResourceAsStream("saved-place-card-query/contract/" + name).readAllBytes();
			if (bytes.length < 2 || bytes[bytes.length - 1] != '\n'
					|| bytes[bytes.length - 2] != '}') {
				throw new IllegalStateException("fixture must end in exactly one LF");
			}
			return Arrays.copyOf(bytes, bytes.length - 1);
		}
		catch (Exception failure) {
			throw new IllegalStateException(failure);
		}
	}

	private static UUID uuid(String value) {
		return UUID.fromString(value);
	}

	private static ObjectNode object() {
		return SavedPlaceCardQueryJson.mapper().createObjectNode();
	}

	private static ArrayNode array() {
		return SavedPlaceCardQueryJson.mapper().createArrayNode();
	}
}
