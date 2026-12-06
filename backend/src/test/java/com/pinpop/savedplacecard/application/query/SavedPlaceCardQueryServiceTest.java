package com.pinpop.savedplacecard.application.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailQuery;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailResult;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.RetentionState;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.AvailabilityReason;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionCode;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionReason;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardReadTransactionPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.DetailRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRequest;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.SourceRecord;
import com.pinpop.savedplacecard.application.service.query.SavedPlaceCardQueryService;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

import org.junit.jupiter.api.Test;

class SavedPlaceCardQueryServiceTest {

	private static final UUID OWNER =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final UUID CARD =
			UUID.fromString("12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final UUID SOURCE =
			UUID.fromString("22890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final Instant SAVED = Instant.parse("2026-08-26T01:02:03.123456Z");

	@Test
	void detailMapsOnlyCurrentDisplayAndExactTypedAbsenceWithIndependentRevisions() {
		FakeRepository repository = new FakeRepository();
		repository.detail = Optional.of(detail());
		List<SavedPlaceCardQueryObservation> observations = new ArrayList<>();
		SavedPlaceCardQueryService service = service(repository, validCursor(), observations);

		GetSavedPlaceCardDetailResult result = service.get(
				new GetSavedPlaceCardDetailQuery(OWNER, CARD));

		assertThat(result).isInstanceOfSatisfying(
				GetSavedPlaceCardDetailResult.Found.class, found -> {
					var value = found.detail();
					assertThat(value.card().revision()).isEqualTo(37);
					assertThat(value.place().provenance().snapshotRevision()).isEqualTo(1);
					assertThat(value.presentation().displayTitle()).isEqualTo("Current place");
					assertThat(value.presentation().shortDescription()).isNull();
					assertThat(value.presentation().region().code()).isEqualTo(RegionCode.DAEGU);
					assertThat(value.representativeSource().openUrl())
							.isEqualTo("https://www.instagram.com/p/ABC123/");
					assertThat(value.presentation().thumbnail().url())
							.isEqualTo("https://fixture.example/preview.jpg");
					assertThat(value.presentation().thumbnail().clickUrl())
							.isEqualTo(value.representativeSource().openUrl());
					assertThat(value.place().location().longitude())
							.isEqualTo("128.123456789012345");
					assertThat(value.contentAvailability().businessHours())
							.isEqualTo(RetentionState.NOT_RETAINED);
					assertThat(value.contentAvailability().priceRange())
							.isEqualTo(RetentionState.NOT_COLLECTED);
					assertThat(value.facts().reason()).isEqualTo(AvailabilityReason.NOT_STORED);
					assertThat(value.summary()).isEqualTo(value.capabilities());
				});
		assertThat(observations).singleElement().satisfies(observation -> {
			assertThat(observation.operation())
					.isEqualTo(SavedPlaceCardQueryObservation.Operation.DETAIL);
			assertThat(observation.returnedCount()).isEqualTo(1);
		});
	}

	@Test
	void missingNonownerAndNonactiveAllCollapseToTheSameNotFoundResult() {
		for (UUID requestedOwner : List.of(
				OWNER, UUID.fromString("31890f2e-b844-4e9f-a4d2-2f9a1a79c03b"))) {
			FakeRepository repository = new FakeRepository();
			SavedPlaceCardQueryService service = service(repository, validCursor(), new ArrayList<>());
			assertThat(service.get(new GetSavedPlaceCardDetailQuery(requestedOwner, CARD)))
					.isEqualTo(new GetSavedPlaceCardDetailResult.NotFound());
			assertThat(repository.detailCalls).hasValue(1);
		}
	}

	@Test
	void invalidCursorStopsBeforeRepositoryAndCollapsesAllCodecReasons() {
		FakeRepository repository = new FakeRepository();
		AtomicInteger cursorCalls = new AtomicInteger();
		AtomicInteger transactionCalls = new AtomicInteger();
		SavedPlaceCardCursorPort invalid = new SavedPlaceCardCursorPort() {
			@Override
			public String issue(Context context, Position position) {
				throw new AssertionError("must not issue");
			}

			@Override
			public Verification verify(String cursor, Context context) {
				cursorCalls.incrementAndGet();
				return new Verification.Invalid();
			}
		};
		SavedPlaceCardQueryService service = service(
				repository, invalid, new ArrayList<>(), transactionCalls);

		assertThat(service.list(new ListSavedPlaceCardsQuery(
				OWNER, "CE7", RegionCode.DAEGU, 20, "opaque")))
				.isEqualTo(new ListSavedPlaceCardsResult.InvalidCursor());
		assertThat(cursorCalls).hasValue(1);
		assertThat(transactionCalls).hasValue(0);
		assertThat(repository.listCalls).hasValue(0);
	}

	@Test
	void listUsesLimitPlusOneAndIssuesContinuationFromTheLastVisibleRow() {
		FakeRepository repository = new FakeRepository();
		for (int index = 0; index < 3; index++) {
			repository.list.add(listRecord(index));
		}
		AtomicInteger issued = new AtomicInteger();
		SavedPlaceCardCursorPort cursors = new SavedPlaceCardCursorPort() {
			@Override
			public String issue(Context context, Position position) {
				issued.incrementAndGet();
				assertThat(context.categoryGroupCode()).isEqualTo("CE7");
				assertThat(context.regionCode()).isEqualTo(SavedPlaceCardRegion.Code.DAEGU);
				assertThat(context.limit()).isEqualTo(2);
				assertThat(position.cardId()).isEqualTo(repository.list.get(1).cardId());
				return "next";
			}

			@Override
			public Verification verify(String cursor, Context context) {
				throw new AssertionError("first page has no cursor");
			}
		};
		SavedPlaceCardQueryService service = service(repository, cursors, new ArrayList<>());

		ListSavedPlaceCardsResult result = service.list(new ListSavedPlaceCardsQuery(
				OWNER, "CE7", RegionCode.DAEGU, 2, null));

		assertThat(result).isInstanceOfSatisfying(ListSavedPlaceCardsResult.Listed.class,
				listed -> {
					assertThat(listed.page().items()).hasSize(2);
					assertThat(listed.page().page().nextCursor()).isEqualTo("next");
					assertThat(listed.page().items().getFirst().address().displayLabel())
							.isEqualTo("대구광역시 중구 국채보상로 1");
					assertThat(listed.page().items().getFirst().category().displayLabel())
							.isEqualTo("카페");
					assertThat(listed.page().items().getFirst().thumbnail()).isNotNull();
				});
		assertThat(repository.lastRequest.maximumRows()).isEqualTo(3);
		assertThat(issued).hasValue(1);
	}

	@Test
	void listPreservesUnavailableConflictInsteadOfInferringARegion() {
		FakeRepository repository = new FakeRepository();
		repository.list.add(new ListRecord(
				CARD, "Conflict", SavedPlaceCardRegion.resolve("서울 마포구", "대구 중구"),
				"서울 마포구", "대구 중구", null, null, null, SAVED, null));
		SavedPlaceCardQueryService service = service(repository, validCursor(), new ArrayList<>());

		ListSavedPlaceCardsResult result = service.list(new ListSavedPlaceCardsQuery(
				OWNER, null, null, 20, null));

		assertThat(result).isInstanceOfSatisfying(ListSavedPlaceCardsResult.Listed.class,
				listed -> assertThat(listed.page().items().getFirst().region().reason())
						.isEqualTo(RegionReason.ADDRESS_REGION_CONFLICT));
	}

	private static SavedPlaceCardQueryService service(
			SavedPlaceCardQueryRepository repository,
			SavedPlaceCardCursorPort cursors,
			List<SavedPlaceCardQueryObservation> observations) {
		return service(repository, cursors, observations, new AtomicInteger());
	}

	private static SavedPlaceCardQueryService service(
			SavedPlaceCardQueryRepository repository,
			SavedPlaceCardCursorPort cursors,
			List<SavedPlaceCardQueryObservation> observations,
			AtomicInteger transactionCalls) {
		AtomicLong nanos = new AtomicLong(1_000);
		SavedPlaceCardReadTransactionPort reads = new SavedPlaceCardReadTransactionPort() {
			@Override
			public Optional<DetailRecord> detail(
					java.util.function.Supplier<Optional<DetailRecord>> read) {
				transactionCalls.incrementAndGet();
				return read.get();
			}

			@Override
			public List<ListRecord> list(
					java.util.function.Supplier<List<ListRecord>> read) {
				transactionCalls.incrementAndGet();
				return read.get();
			}
		};
		return new SavedPlaceCardQueryService(
				repository, cursors, observations::add, reads,
				() -> nanos.getAndAdd(100));
	}

	private static SavedPlaceCardCursorPort validCursor() {
		return new SavedPlaceCardCursorPort() {
			@Override
			public String issue(Context context, Position position) {
				return "next";
			}

			@Override
			public Verification verify(String cursor, Context context) {
				return new Verification.Verified(new Position(SAVED, CARD));
			}
		};
	}

	static DetailRecord detail() {
		SourceRecord source = new SourceRecord(
				SOURCE, "INSTAGRAM", "POST", "https://www.instagram.com/p/ABC123/",
				"https://fixture.example/preview.jpg", Instant.ofEpochSecond(1_700_000_000L),
				"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1", SAVED, true);
		return new DetailRecord(
				CARD, SAVED.minusSeconds(20), SAVED, SAVED, 37,
				"Current place", "커피전문점", "CE7", "카페", "053-123-4567",
				"대구 중구 동성로 1", "대구광역시 중구 국채보상로 1",
				new BigDecimal("128.123456789012345"),
				new BigDecimal("35.123456789012345"),
				"https://place.map.kakao.com/123", Instant.ofEpochSecond(1_700_000_100L),
				1, SOURCE, List.of(source), false);
	}

	private static ListRecord listRecord(int index) {
		UUID cardId = new UUID(CARD.getMostSignificantBits(),
				CARD.getLeastSignificantBits() + index);
		return new ListRecord(
				cardId, "Place " + index,
				SavedPlaceCardRegion.resolve("대구광역시 중구", "대구 중구"),
				"대구광역시 중구 국채보상로 1", "대구 중구 동성로 1",
				"커피전문점", "CE7", "카페", SAVED.minusSeconds(index),
				"https://fixture.example/" + index + ".jpg");
	}

	private static final class FakeRepository implements SavedPlaceCardQueryRepository {

		private Optional<DetailRecord> detail = Optional.empty();
		private final List<ListRecord> list = new ArrayList<>();
		private final AtomicInteger detailCalls = new AtomicInteger();
		private final AtomicInteger listCalls = new AtomicInteger();
		private ListRequest lastRequest;

		@Override
		public Optional<DetailRecord> findDetail(
				UUID ownerId, UUID cardId, int maximumSources) {
			this.detailCalls.incrementAndGet();
			assertThat(maximumSources).isEqualTo(21);
			return this.detail;
		}

		@Override
		public List<ListRecord> list(ListRequest request) {
			this.listCalls.incrementAndGet();
			this.lastRequest = request;
			return List.copyOf(this.list);
		}
	}
}
