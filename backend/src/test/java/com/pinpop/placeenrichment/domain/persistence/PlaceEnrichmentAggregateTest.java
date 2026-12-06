package com.pinpop.placeenrichment.domain.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.FailedTransition;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort.TerminalResult;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Citation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Fact;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.FactSource;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItem;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemCitation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemFact;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.RetrievalMethod;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SourceKind;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.StageStatus;

import org.junit.jupiter.api.Test;

class PlaceEnrichmentAggregateTest {

	private static final Instant RESEARCHED_AT = Instant.parse("2026-09-02T02:00:00Z");

	private static final UUID SNAPSHOT_ID = uuid(1);

	private static final UUID JOB_ID = uuid(2);

	private static final UUID PLACE_ID = uuid(3);

	private static final UUID FACT_ID = uuid(4);

	private static final UUID CITATION_ID = uuid(5);

	private static final UUID ITEM_ID = uuid(6);

	@Test
	void acceptsExactSameSnapshotReachabilityAndSuccessfulSummaryShape() {
		validAggregate();
	}

	@Test
	void computesGoldenCanonicalFactAndCitationDigestsAndRejectsSuppliedMarkers() {
		assertThat(CanonicalJson.factDigest(
				FactType.REPRESENTATIVE_MENU, "{\"name\":\"말차라떼\"}"))
				.asHexString().isEqualTo("73FB7AB347A7B74075E123CB9338252533BA902DAB0CC293C9B6B483ABF99104");
		assertThat(CanonicalJson.citationDigest(
				SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_SEARCH,
				"https://public.pinpop.example/menu", "대표 메뉴", RESEARCHED_AT))
				.asHexString().isEqualTo("93695AA5FC243A3D405E91D36ED4A92A99C9831DDEC45C8D0CCBDBADC0EC2040");

		assertThatThrownBy(() -> new PlaceEnrichmentAggregate(
				SNAPSHOT_ID, JOB_ID, PLACE_ID, SnapshotStatus.READY,
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, RESEARCHED_AT, null,
				List.of(new Fact(FACT_ID, FactType.REPRESENTATIVE_MENU, 0,
						"{\"name\":\"말차라떼\"}", digest(4))),
				List.of(citation()), List.of(factSource()), List.of(summaryItem()),
				List.of(summaryFact()), List.of(summaryCitation())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("fact digest");
	}

	@Test
	void validatesOnlyCanonicalPublicCitationUrlsWithoutNetworkResolution() {
		for (String accepted : List.of(
				"https://public.pinpop.example/menu",
				"https://public.pinpop.example/menu?next=/./page&literal=../value",
				"https://8.8.8.8/menu",
				"https://[2606:4700:4700::1111]/menu",
				"https://[2001:2:1::1]/menu")) {
			CitationUrlValidator.validate(accepted);
		}
		for (String rejected : List.of(
				"https://localhost/menu",
				"https://127.0.0.1/menu",
				"https://[::1]/menu",
				"https://public.pinpop.example/a/../b",
				"https://public.pinpop.example/../b",
				"https://public.pinpop.example/a/../../b",
				"https://public.pinpop.example/%41",
				"https://" + "a".repeat(64) + ".pinpop.example/menu")) {
			assertThatThrownBy(() -> CitationUrlValidator.validate(rejected))
					.isInstanceOf(IllegalArgumentException.class);
		}
	}

	@Test
	void rejectsEveryStageToFactCardinalityMismatch() {
		assertThatThrownBy(() -> aggregate(
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, List.of(), List.of(), List.of(),
				List.of(), List.of(), List.of()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("general stage status");

		assertThatThrownBy(() -> aggregate(
				StageStatus.NOT_FOUND, StageStatus.NOT_FOUND, List.of(menuFact()),
				List.of(citation()), List.of(factSource()), List.of(summaryItem()),
				List.of(summaryFact()), List.of(summaryCitation())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("general stage status");

		Fact hours = fact(uuid(7), FactType.BUSINESS_HOURS, 0, validBusinessHours());
		assertThatThrownBy(() -> aggregate(
				StageStatus.NOT_FOUND, StageStatus.AVAILABLE, List.of(), List.of(), List.of(),
				List.of(), List.of(), List.of()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("business-hours stage status");
		assertThatThrownBy(() -> aggregate(
				StageStatus.NOT_FOUND, StageStatus.NOT_FOUND, List.of(hours), List.of(), List.of(),
				List.of(), List.of(), List.of()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("business-hours stage status");
	}

	@Test
	void permitsConflictedHoursWithZeroOrOneSurvivingFact() {
		aggregate(
				StageStatus.NOT_FOUND, StageStatus.CONFLICTED, List.of(), List.of(), List.of(),
				List.of(), List.of(), List.of());

		Fact hours = fact(uuid(7), FactType.BUSINESS_HOURS, 0, validBusinessHours());
		Citation hoursCitation = citation(
				uuid(8), 0, SourceKind.KAKAO_MAP_PLACE_PAGE, RetrievalMethod.TAVILY_EXTRACT,
				"https://place.map.kakao.com/123", null);
		aggregate(
				StageStatus.NOT_FOUND, StageStatus.CONFLICTED, List.of(hours),
				List.of(hoursCitation), List.of(new FactSource(hours.id(), hoursCitation.id(), 0)),
				List.of(), List.of(), List.of());
	}

	@Test
	void rejectsConflictedHoursFactWithoutAStatedSurvivor() {
		assertThatThrownBy(() -> hoursAggregate(StageStatus.CONFLICTED, noSurvivorBusinessHours()))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("business-hours stage status");
	}

	@Test
	void rejectsNoncanonicalBusinessHoursValuesAtTheApplicationBoundary() {
		for (String invalid : List.of(
				validBusinessHours().replace("\"end\":\"18:00\"", "\"end\":\"09:00\""),
				validBusinessHours().replace("\"endsNextDay\":false", "\"endsNextDay\":true"),
				validBusinessHours().replace(
						"{\"start\":\"09:00\",\"end\":\"18:00\",\"endsNextDay\":false}",
						"{\"start\":\"09:00\",\"end\":\"12:00\",\"endsNextDay\":false},"
								+ "{\"start\":\"11:00\",\"end\":\"18:00\",\"endsNextDay\":false}"),
				validBusinessHours().replace("\"breakIntervals\":[]",
						"\"breakIntervals\":[{\"start\":\"18:00\",\"end\":\"19:00\","
								+ "\"endsNextDay\":false}]"),
				validBusinessHours().replace("\"label\":\"공휴일\"",
						"\"label\":\"공휴일 2025-02-31\""),
				validBusinessHours().replace("\"label\":\"공휴일\"",
						"\"label\":\"공휴일 12월 31일~1월 1일\""))) {
			assertThatThrownBy(() -> hoursAggregate(StageStatus.AVAILABLE, invalid))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("business-hours");
		}
	}

	@Test
	void acceptsCanonicalOvernightMergedAndLeapDayHours() {
		String overnight = validBusinessHours().replace(
				"{\"day\":\"MON\",\"status\":\"OPEN\",\"openIntervals\":[{\"start\":\"09:00\",\"end\":\"18:00\",\"endsNextDay\":false}],\"breakIntervals\":[]}",
				"{\"day\":\"MON\",\"status\":\"OPEN\",\"openIntervals\":[{\"start\":\"22:00\",\"end\":\"02:00\",\"endsNextDay\":true}],"
						+ "\"breakIntervals\":[{\"start\":\"23:00\",\"end\":\"00:30\",\"endsNextDay\":true}]}")
				.replace("\"label\":\"공휴일\"", "\"label\":\"공휴일 2024-02-29\"");
		hoursAggregate(StageStatus.AVAILABLE, overnight);

		String overnightEarlyBreak = overnight.replace(
				"{\"start\":\"23:00\",\"end\":\"00:30\",\"endsNextDay\":true}",
				"{\"start\":\"00:30\",\"end\":\"01:00\",\"endsNextDay\":false}");
		hoursAggregate(StageStatus.AVAILABLE, overnightEarlyBreak);

		String split = validBusinessHours().replace(
				"{\"day\":\"MON\",\"status\":\"OPEN\",\"openIntervals\":[{\"start\":\"09:00\",\"end\":\"18:00\",\"endsNextDay\":false}],\"breakIntervals\":[]}",
				"{\"day\":\"MON\",\"status\":\"OPEN\",\"openIntervals\":["
						+ "{\"start\":\"09:00\",\"end\":\"12:00\",\"endsNextDay\":false},"
						+ "{\"start\":\"13:00\",\"end\":\"18:00\",\"endsNextDay\":false}],"
						+ "\"breakIntervals\":[{\"start\":\"10:00\",\"end\":\"11:00\",\"endsNextDay\":false}]}")
				.replace("\"label\":\"공휴일\"", "\"label\":\"공휴일 2월 29일\"");
		hoursAggregate(StageStatus.AVAILABLE, split);
	}

	@Test
	void rejectsUncitedFactsAndOrphanCitations() {
		assertThatThrownBy(() -> aggregate(
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, List.of(menuFact()),
				List.of(citation()), List.of(), List.of(summaryItem()),
				List.of(summaryFact()), List.of(summaryCitation())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("one and three citations");

		Citation orphan = citation(
				uuid(9), 1, SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_SEARCH,
				"https://public.pinpop.example/orphan", null);
		assertThatThrownBy(() -> aggregate(
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, List.of(menuFact()),
				List.of(citation(), orphan), List.of(factSource()), List.of(summaryItem()),
				List.of(summaryFact()), List.of(summaryCitation())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("reverse-reachable");
	}

	@Test
	void rejectsDuplicateKeywordAndControlOrFormatValues() {
		for (List<String> invalid : List.of(
				List.of("말차라떼", "말차라떼"),
				List.of("말차\n라떼"),
				List.of("말차" + Character.toString(0x200B) + "라떼"),
				List.of(Character.toString(0x202E) + "말차라떼"))) {
			SummaryItem item = new SummaryItem(
					ITEM_ID, 0, FactType.REPRESENTATIVE_MENU,
					"place-summary.representative-menu/v1", "말차라떼가 대표 메뉴예요.", invalid);
			assertThatThrownBy(() -> aggregate(
					StageStatus.AVAILABLE, StageStatus.NOT_FOUND, List.of(menuFact()),
					List.of(citation()), List.of(factSource()), List.of(item),
					List.of(summaryFact()), List.of(summaryCitation())))
					.isInstanceOf(IllegalArgumentException.class);
		}
	}

	@Test
	void unsupportedRendererRequiresExactlyZeroSummaryRows() {
		new PlaceEnrichmentAggregate(
				SNAPSHOT_ID, JOB_ID, PLACE_ID, SnapshotStatus.PARTIAL,
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, RESEARCHED_AT,
				JobTerminalReason.SUMMARY_TEMPLATE_UNSUPPORTED,
				List.of(menuFact()), List.of(citation()), List.of(factSource()),
				List.of(), List.of(), List.of());

		assertThatThrownBy(() -> new PlaceEnrichmentAggregate(
				SNAPSHOT_ID, JOB_ID, PLACE_ID, SnapshotStatus.PARTIAL,
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, RESEARCHED_AT,
				JobTerminalReason.SUMMARY_TEMPLATE_UNSUPPORTED,
				List.of(menuFact()), List.of(citation()), List.of(factSource()),
				List.of(summaryItem()), List.of(summaryFact()), List.of(summaryCitation())))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("zero summary rows");
	}

	@Test
	void rejectsMismatchedTerminalAttemptJobAndSnapshotStates() {
		assertThatThrownBy(() -> new FailedTransition(
				JOB_ID, 1, uuid(20), AttemptStatus.FAILED_PERMANENT,
				AttemptReason.PROVIDER_TIMEOUT, JobTerminalReason.PROVIDER_PERMANENT_FAILURE))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("must match");
		assertThatThrownBy(() -> new FailedTransition(
				JOB_ID, 1, uuid(20), AttemptStatus.FAILED_EXHAUSTED,
				AttemptReason.PROVIDER_TIMEOUT, JobTerminalReason.PROVIDER_PERMANENT_FAILURE))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("must match");
		assertThatThrownBy(() -> new TerminalResult(
				JOB_ID, 1, uuid(20), AttemptStatus.PARTIAL,
				AttemptReason.VALID_SUBSET_ONLY, validAggregate()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("terminal states");
	}

	@Test
	void rejectsStageDerivedPartialReasonWithoutItsMatchingStage() {
		assertThatThrownBy(() -> new PlaceEnrichmentAggregate(
				SNAPSHOT_ID, JOB_ID, PLACE_ID, SnapshotStatus.PARTIAL,
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, RESEARCHED_AT,
				JobTerminalReason.GENERAL_CONFLICT,
				List.of(menuFact()), List.of(citation()), List.of(factSource()),
				List.of(summaryItem()), List.of(summaryFact()), List.of(summaryCitation())))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("requires its matching stage");
	}

	private static PlaceEnrichmentAggregate validAggregate() {
		return aggregate(
				StageStatus.AVAILABLE, StageStatus.NOT_FOUND, List.of(menuFact()),
				List.of(citation()), List.of(factSource()), List.of(summaryItem()),
				List.of(summaryFact()), List.of(summaryCitation()));
	}

	private static PlaceEnrichmentAggregate hoursAggregate(
			StageStatus hoursStatus, String value) {
		Fact hours = fact(uuid(7), FactType.BUSINESS_HOURS, 0, value);
		Citation hoursCitation = citation(
				uuid(8), 0, SourceKind.KAKAO_MAP_PLACE_PAGE, RetrievalMethod.TAVILY_EXTRACT,
				"https://place.map.kakao.com/123", null);
		return aggregate(
				StageStatus.NOT_FOUND, hoursStatus, List.of(hours), List.of(hoursCitation),
				List.of(new FactSource(hours.id(), hoursCitation.id(), 0)),
				List.of(), List.of(), List.of());
	}

	private static String validBusinessHours() {
		return """
				{"timeZone":"Asia/Seoul","days":[
				{"day":"MON","status":"OPEN","openIntervals":[{"start":"09:00","end":"18:00","endsNextDay":false}],"breakIntervals":[]},
				{"day":"TUE","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"WED","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"THU","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"FRI","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"SAT","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]},
				{"day":"SUN","status":"NOT_STATED","openIntervals":[],"breakIntervals":[]}],
				"exceptions":[{"kind":"PUBLIC_HOLIDAY","label":"공휴일","status":"CLOSED","openIntervals":[],"breakIntervals":[]}]}
				""";
	}

	private static String noSurvivorBusinessHours() {
		return validBusinessHours()
				.replace("\"status\":\"OPEN\",\"openIntervals\":[{\"start\":\"09:00\","
						+ "\"end\":\"18:00\",\"endsNextDay\":false}]",
						"\"status\":\"NOT_STATED\",\"openIntervals\":[]")
				.replace("\"exceptions\":[{\"kind\":\"PUBLIC_HOLIDAY\",\"label\":\"공휴일\","
						+ "\"status\":\"CLOSED\",\"openIntervals\":[],\"breakIntervals\":[]}]",
						"\"exceptions\":[]");
	}

	private static PlaceEnrichmentAggregate aggregate(
			StageStatus generalStatus,
			StageStatus hoursStatus,
			List<Fact> facts,
			List<Citation> citations,
			List<FactSource> factSources,
			List<SummaryItem> summaryItems,
			List<SummaryItemFact> summaryFacts,
			List<SummaryItemCitation> summaryCitations) {
		JobTerminalReason reason = generalStatus == StageStatus.FAILED
				|| hoursStatus == StageStatus.FAILED
						? JobTerminalReason.STAGE_FAILED
						: generalStatus == StageStatus.CONFLICTED
								? JobTerminalReason.GENERAL_CONFLICT
								: hoursStatus == StageStatus.CONFLICTED
										? JobTerminalReason.BUSINESS_HOURS_CONFLICT : null;
		return new PlaceEnrichmentAggregate(
				SNAPSHOT_ID, JOB_ID, PLACE_ID,
				reason == null ? SnapshotStatus.READY : SnapshotStatus.PARTIAL,
				generalStatus, hoursStatus, RESEARCHED_AT, reason,
				facts, citations, factSources, summaryItems, summaryFacts, summaryCitations);
	}

	private static Fact menuFact() {
		return fact(
				FACT_ID, FactType.REPRESENTATIVE_MENU, 0, "{\"name\":\"말차라떼\"}");
	}

	private static Citation citation() {
		return citation(
				CITATION_ID, 0, SourceKind.GENERAL_WEB_PAGE, RetrievalMethod.TAVILY_SEARCH,
				"https://public.pinpop.example/menu", "대표 메뉴");
	}

	private static Fact fact(UUID id, FactType type, int ordinal, String value) {
		return new Fact(id, type, ordinal, value, CanonicalJson.factDigest(type, value));
	}

	private static Citation citation(
			UUID id,
			int ordinal,
			SourceKind sourceKind,
			RetrievalMethod retrievalMethod,
			String sourceUrl,
			String sourceTitle) {
		return new Citation(id, ordinal, sourceKind, retrievalMethod, sourceUrl, sourceTitle,
				null, RESEARCHED_AT, CanonicalJson.citationDigest(
						sourceKind, retrievalMethod, sourceUrl, sourceTitle, RESEARCHED_AT));
	}

	private static FactSource factSource() {
		return new FactSource(FACT_ID, CITATION_ID, 0);
	}

	private static SummaryItem summaryItem() {
		return new SummaryItem(
				ITEM_ID, 0, FactType.REPRESENTATIVE_MENU,
				"place-summary.representative-menu/v1", "말차라떼가 대표 메뉴예요.",
				List.of("말차라떼"));
	}

	private static SummaryItemFact summaryFact() {
		return new SummaryItemFact(ITEM_ID, FACT_ID, 0);
	}

	private static SummaryItemCitation summaryCitation() {
		return new SummaryItemCitation(ITEM_ID, CITATION_ID, 0);
	}

	private static byte[] digest(int marker) {
		byte[] value = new byte[32];
		value[31] = (byte) marker;
		return value;
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}
}
