package com.pinpop.savedplacecard.application.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Query;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Result;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.BusinessHoursRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.CitationRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.DetailV2Record;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.EnrichmentRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.SharedPlaceClaimRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.SourceContextRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.CaptionHoursRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.DetailRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardReadTransactionPort;
import com.pinpop.savedplacecard.application.service.query.SavedPlaceCardDetailV2QueryService;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservationPort;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class SavedPlaceCardDetailV2QueryServiceTest {

	private static final UUID OWNER =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
	private static final UUID CARD =
			UUID.fromString("12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	@Test
	void projectsStoredCaptionHoursWithLineBreaksWithoutInternalFailure() {
		DetailRecord inherited = SavedPlaceCardQueryServiceTest.detail();
		String hours = "매일 12:00 - 21:00\n화요일 휴무";
		SourceContextRecord context = new SourceContextRecord(inherited.representativeSourceId(),
				"pc-1", "AVAILABLE", "카페 소개", List.of(), List.of(),
				List.of(new CaptionHoursRecord(hours)));
		SavedPlaceCardDetailV2QueryService service = new SavedPlaceCardDetailV2QueryService(
				(ownerId, cardId) -> Optional.of(new DetailV2Record(
						inherited, List.of(context), List.of(), null)),
				reads(new AtomicInteger()), SavedPlaceCardQueryObservationPort.noop(),
				System::nanoTime);

		assertThat(service.get(new GetSavedPlaceCardDetailV2Query(OWNER, CARD)))
				.isInstanceOfSatisfying(GetSavedPlaceCardDetailV2Result.Found.class, found ->
						assertThat(found.detail().sourceContexts().getFirst().businessHours()
								.getFirst().text()).isEqualTo(hours));
	}

	@Test
	void mapsNoJobWithoutSynthesizingAnEnrichmentStateInsideOneTransaction() {
		AtomicInteger transactions = new AtomicInteger();
		SavedPlaceCardDetailV2QueryRepository repository = (ownerId, cardId) -> {
			assertThat(ownerId).isEqualTo(OWNER);
			assertThat(cardId).isEqualTo(CARD);
			return Optional.of(new DetailV2Record(
					SavedPlaceCardQueryServiceTest.detail(), List.of(), List.of(), null));
		};
		SavedPlaceCardDetailV2QueryService service = new SavedPlaceCardDetailV2QueryService(
				repository, reads(transactions), SavedPlaceCardQueryObservationPort.noop(),
				new java.util.concurrent.atomic.AtomicLong(1_000)::getAndIncrement);

		GetSavedPlaceCardDetailV2Result result = service.get(
				new GetSavedPlaceCardDetailV2Query(OWNER, CARD));

		assertThat(result).isInstanceOfSatisfying(
				GetSavedPlaceCardDetailV2Result.Found.class,
				found -> assertThat(found.detail().placeEnrichment()).isNull());
		assertThat(transactions).hasValue(1);
	}

	@Test
	void missingAndInvalidPrivateGraphsCollapseToClosedPublicResults() {
		SavedPlaceCardDetailV2QueryService missing = new SavedPlaceCardDetailV2QueryService(
				(ownerId, cardId) -> Optional.empty(), reads(new AtomicInteger()),
				SavedPlaceCardQueryObservationPort.noop(), System::nanoTime);
		assertThat(missing.get(new GetSavedPlaceCardDetailV2Query(OWNER, CARD)))
				.isEqualTo(new GetSavedPlaceCardDetailV2Result.NotFound());

		DetailRecord inherited = SavedPlaceCardQueryServiceTest.detail();
		SavedPlaceCardDetailV2QueryService invalid = new SavedPlaceCardDetailV2QueryService(
				(ownerId, cardId) -> Optional.of(new DetailV2Record(inherited, List.of(),
						List.of(new SharedPlaceClaimRecord(inherited.representativeSourceId(),
								"AMENITY", "주차 가능")), null)),
				reads(new AtomicInteger()), SavedPlaceCardQueryObservationPort.noop(),
				System::nanoTime);
		assertThat(invalid.get(new GetSavedPlaceCardDetailV2Query(OWNER, CARD)))
				.isEqualTo(new GetSavedPlaceCardDetailV2Result.Failed(
						GetSavedPlaceCardDetailV2Result.Reason.INTERNAL));
	}

	@Test
	void projectsConflictedHoursWithoutAHiddenPartialSchedule() {
		DetailRecord inherited = SavedPlaceCardQueryServiceTest.detail();
		EnrichmentRecord enrichment = new EnrichmentRecord(
				"PARTIAL", Instant.parse("2026-09-01T01:00:01Z"), List.of(), List.of(),
				List.of(), List.of(), new BusinessHoursRecord(
						"CONFLICTED", null, null, List.of()));
		SavedPlaceCardDetailV2QueryService service = new SavedPlaceCardDetailV2QueryService(
				(ownerId, cardId) -> Optional.of(new DetailV2Record(
						inherited, List.of(), List.of(), enrichment)),
				reads(new AtomicInteger()), SavedPlaceCardQueryObservationPort.noop(),
				System::nanoTime);

		assertThat(service.get(new GetSavedPlaceCardDetailV2Query(OWNER, CARD)))
				.isInstanceOfSatisfying(GetSavedPlaceCardDetailV2Result.Found.class, found -> {
					assertThat(found.detail().placeEnrichment().status()).isEqualTo("PARTIAL");
					assertThat(found.detail().placeEnrichment().businessHours().status())
							.isEqualTo("CONFLICTED");
					assertThat(found.detail().placeEnrichment().businessHours().value()).isNull();
				});
	}

	@Test
	void malformedOutboundCitationAndAvailableHoursCollapseToInternal() {
		DetailRecord inherited = SavedPlaceCardQueryServiceTest.detail();
		Instant observedAt = Instant.parse("2026-09-01T01:00:01Z");
		UUID citationId = UUID.fromString("22890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

		EnrichmentRecord malformedCitation = new EnrichmentRecord(
				"READY", observedAt, List.of(), List.of(new CitationRecord(
						citationId, "GENERAL_WEB_PAGE", "TAVILY_SEARCH", "relative-url",
						"잘못된 출처", null, observedAt)), List.of(), List.of(),
				new BusinessHoursRecord("NOT_FOUND", null, null, List.of()));
		assertInternal(inherited, malformedCitation);

		CitationRecord kakaoCitation = new CitationRecord(
				citationId, "KAKAO_MAP_PLACE_PAGE", "TAVILY_EXTRACT",
				inherited.placeUrl(), null, null, observedAt);
		EnrichmentRecord malformedHours = new EnrichmentRecord(
				"READY", observedAt, List.of(), List.of(kakaoCitation), List.of(), List.of(),
				new BusinessHoursRecord("AVAILABLE",
						JsonMapper.builder().build().createObjectNode(), observedAt,
						List.of(citationId)));
		assertInternal(inherited, malformedHours);
	}

	private static void assertInternal(DetailRecord inherited, EnrichmentRecord enrichment) {
		SavedPlaceCardDetailV2QueryService service = new SavedPlaceCardDetailV2QueryService(
				(ownerId, cardId) -> Optional.of(new DetailV2Record(
						inherited, List.of(), List.of(), enrichment)),
				reads(new AtomicInteger()), SavedPlaceCardQueryObservationPort.noop(),
				System::nanoTime);

		assertThat(service.get(new GetSavedPlaceCardDetailV2Query(OWNER, CARD)))
				.isEqualTo(new GetSavedPlaceCardDetailV2Result.Failed(
						GetSavedPlaceCardDetailV2Result.Reason.INTERNAL));
	}

	private static SavedPlaceCardReadTransactionPort reads(AtomicInteger calls) {
		return new SavedPlaceCardReadTransactionPort() {
			@Override
			public Optional<DetailRecord> detail(
					java.util.function.Supplier<Optional<DetailRecord>> read) {
				return read.get();
			}

			@Override
			public Optional<DetailV2Record> detailV2(
					java.util.function.Supplier<Optional<DetailV2Record>> read) {
				calls.incrementAndGet();
				return read.get();
			}

			@Override
			public List<com.pinpop.savedplacecard.application.port.out.query
					.SavedPlaceCardQueryRepository.ListRecord> list(
					java.util.function.Supplier<List<com.pinpop.savedplacecard.application.port.out.query
							.SavedPlaceCardQueryRepository.ListRecord>> read) {
				return read.get();
			}
		};
	}
}
