package com.pinpop.savedplacecard.application.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsQuery;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsResult;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ItemRecord;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest;
import com.pinpop.savedplacecard.application.service.query.mappreviewv2.SavedPlaceMapPreviewQueryService;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentJob;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentSnapshot;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.JobStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.SnapshotStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5Keyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy.KeysetPosition;
import org.junit.jupiter.api.Test;

class SavedPlaceMapPreviewQueryServiceTest {

	private static final UUID OWNER =
			UUID.fromString("15600000-0000-4000-8000-000000000001");
	private static final UUID OTHER =
			UUID.fromString("15600000-0000-4000-8000-000000000002");

	@Test
	void traversesExactZero99_100_101And201RowShapesWithoutDuplicates() {
		for (int count : List.of(0, 99, 100, 101, 201)) {
			MemoryCursor cursors = new MemoryCursor();
			SavedPlaceMapPreviewQueryService service = new SavedPlaceMapPreviewQueryService(
					new MemoryRepository(rows(count)), cursors);
			List<UUID> cardIds = new ArrayList<>();
			List<Integer> pageSizes = new ArrayList<>();
			String cursor = null;
			do {
				ListSavedPlaceMapPreviewsResult result = service.list(
						new ListSavedPlaceMapPreviewsQuery(OWNER, cursor));
				assertThat(result).as("count=%s", count)
						.isInstanceOf(ListSavedPlaceMapPreviewsResult.Listed.class);
				var page = ((ListSavedPlaceMapPreviewsResult.Listed) result).page();
				pageSizes.add(page.items().size());
				cardIds.addAll(page.items().stream().map(item -> item.cardId()).toList());
				cursor = page.page().nextCursor();
			}
			while (cursor != null);

			assertThat(cardIds).hasSize(count).doesNotHaveDuplicates();
			assertThat(pageSizes).containsExactlyElementsOf(expectedPages(count));
		}
	}

	@Test
	void reusesThePp191CategoryAndV6FirstV5FillPolicies() {
		UUID placeId = UUID.fromString("15610000-0000-4000-8000-000000000001");
		UUID jobId = UUID.fromString("15620000-0000-4000-8000-000000000001");
		EnrichmentJob job = new EnrichmentJob(jobId, placeId, 1, JobStatus.READY);
		EnrichmentSnapshot snapshot = new EnrichmentSnapshot(
				UUID.fromString("15630000-0000-4000-8000-000000000001"),
				jobId, placeId, 1, SnapshotStatus.READY,
				List.of(new FactKeyword(0, 1, "시그니처 메뉴")));
		V5SourceContext context = new V5SourceContext(
				UUID.fromString("15640000-0000-4000-8000-000000000001"),
				Instant.parse("2026-09-01T00:00:00Z"), true,
				List.of(new V5Keyword(1, "시그니처 메뉴"),
						new V5Keyword(2, "주차 가능"), new V5Keyword(3, "예약")));
		ItemRecord source = row(0);
		ItemRecord enriched = new ItemRecord(
				source.ownerId(), source.cardId(), placeId, source.storageState(),
				source.lastSavedAt(), true, source.displayName(), source.longitude(),
				source.latitude(), "음식점 > 카페", "CE7", "카페",
				List.of(context), new EnrichmentGraph(job, List.of(snapshot)));
		var result = new SavedPlaceMapPreviewQueryService(
				new MemoryRepository(List.of(enriched)), new MemoryCursor())
				.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null));

		var item = ((ListSavedPlaceMapPreviewsResult.Listed) result)
				.page().items().getFirst();
		assertThat(item.libraryCategory().name()).isEqualTo("CAFE");
		assertThat(item.displayCategoryLabel()).isEqualTo("카페");
		assertThat(item.displayKeywords())
				.containsExactly("시그니처 메뉴", "주차 가능", "예약");
	}

	@Test
	void preservesEqualPp191V5FallbackKeywords() {
		ItemRecord source = row(0);
		V5SourceContext context = new V5SourceContext(
				UUID.fromString("15640000-0000-4000-8000-000000000002"),
				Instant.parse("2026-09-01T00:00:00Z"), true,
				List.of(new V5Keyword(1, "동일"),
						new V5Keyword(2, "동일"), new V5Keyword(3, "다름")));
		ItemRecord fallback = new ItemRecord(
				source.ownerId(), source.cardId(), source.providerPlaceId(),
				source.storageState(), source.lastSavedAt(), true,
				source.displayName(), source.longitude(), source.latitude(),
				null, null, null, List.of(context), EnrichmentGraph.absent());

		var result = new SavedPlaceMapPreviewQueryService(
				new MemoryRepository(List.of(fallback)), new MemoryCursor())
				.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null));

		assertThat(result).isInstanceOf(ListSavedPlaceMapPreviewsResult.Listed.class);
		assertThat(((ListSavedPlaceMapPreviewsResult.Listed) result)
				.page().items().getFirst().displayKeywords())
				.containsExactly("동일", "동일", "다름");
	}

	@Test
	void failsTheWholePageForOwnerActiveCurrentSnapshotOrTerminalGraphDrift() {
		ItemRecord source = row(0);
		for (ItemRecord invalid : List.of(
				new ItemRecord(OTHER, source.cardId(), source.providerPlaceId(), "ACTIVE",
						source.lastSavedAt(), true, source.displayName(), source.longitude(),
						source.latitude(), null, null, null, List.of(), EnrichmentGraph.absent()),
				new ItemRecord(OWNER, source.cardId(), source.providerPlaceId(), "ACTIVE",
						source.lastSavedAt(), false, null, null, null,
						null, null, null, List.of(), EnrichmentGraph.absent()),
				new ItemRecord(OWNER, source.cardId(), source.providerPlaceId(), "ACTIVE",
						source.lastSavedAt(), true, source.displayName(), source.longitude(),
						source.latitude(), null, null, null, List.of(),
						new EnrichmentGraph(null, List.of(new EnrichmentSnapshot(
								UUID.randomUUID(), UUID.randomUUID(), source.providerPlaceId(),
								1, SnapshotStatus.READY, List.of())))))) {
			var result = new SavedPlaceMapPreviewQueryService(
					new MemoryRepository(List.of(invalid)), new MemoryCursor())
					.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null));
			assertThat(result).isEqualTo(new ListSavedPlaceMapPreviewsResult.Failed(
					ListSavedPlaceMapPreviewsResult.Reason.INTERNAL));
		}
	}

	@Test
	void rejectsInvalidCursorBeforeReadAndMapsRetryableDatabaseFailure() {
		int[] reads = { 0 };
		SavedPlaceMapPreviewQueryRepository repository = request -> {
			reads[0]++;
			throw new SavedPlaceMapPreviewQueryFailure(
					SavedPlaceMapPreviewQueryFailure.Kind.TEMPORARILY_UNAVAILABLE, null);
		};
		SavedPlaceMapPreviewCursorPort cursors = new SavedPlaceMapPreviewCursorPort() {
			@Override
			public Verification verify(String cursor, UUID ownerId) {
				return new Verification.Invalid();
			}

			@Override
			public String issue(UUID ownerId, KeysetPosition position) {
				throw new AssertionError("must not issue");
			}
		};
		SavedPlaceMapPreviewQueryService service =
				new SavedPlaceMapPreviewQueryService(repository, cursors);

		assertThat(service.list(new ListSavedPlaceMapPreviewsQuery(OWNER, "bad")))
				.isInstanceOf(ListSavedPlaceMapPreviewsResult.InvalidCursor.class);
		assertThat(reads[0]).isZero();
		assertThat(new SavedPlaceMapPreviewQueryService(repository, new MemoryCursor())
				.list(new ListSavedPlaceMapPreviewsQuery(OWNER, null)))
				.isEqualTo(new ListSavedPlaceMapPreviewsResult.Failed(
						ListSavedPlaceMapPreviewsResult.Reason.TEMPORARILY_UNAVAILABLE));
	}

	private static List<Integer> expectedPages(int count) {
		return switch (count) {
			case 0 -> List.of(0);
			case 99 -> List.of(99);
			case 100 -> List.of(100);
			case 101 -> List.of(100, 1);
			case 201 -> List.of(100, 100, 1);
			default -> throw new IllegalArgumentException("unsupported test count");
		};
	}

	private static List<ItemRecord> rows(int count) {
		return java.util.stream.IntStream.range(0, count)
				.mapToObj(SavedPlaceMapPreviewQueryServiceTest::row).toList();
	}

	private static ItemRecord row(int index) {
		return new ItemRecord(
				OWNER,
				UUID.fromString("15650000-0000-4000-8000-"
						+ String.format("%012d", index + 1)),
				UUID.fromString("15660000-0000-4000-8000-"
						+ String.format("%012d", index + 1)),
				"ACTIVE", Instant.parse("2026-09-10T00:00:00Z").minusSeconds(index),
				true, "장소 " + index, "126.978000000000000", "37.566500000000000",
				null, null, null, List.of(), EnrichmentGraph.absent());
	}

	private static final class MemoryRepository
			implements SavedPlaceMapPreviewQueryRepository {

		private final List<ItemRecord> rows;

		private MemoryRepository(List<ItemRecord> rows) {
			this.rows = List.copyOf(rows);
		}

		@Override
		public List<ItemRecord> list(ListRequest request) {
			int start = 0;
			if (request.after() != null) {
				while (start < this.rows.size()
						&& !SavedPlaceMapPreviewQueryPolicy.follows(
								request.after(), this.rows.get(start).position())) {
					start++;
				}
			}
			return this.rows.subList(start,
					Math.min(this.rows.size(), start + request.maximumRows()));
		}
	}

	private static final class MemoryCursor implements SavedPlaceMapPreviewCursorPort {

		private final Map<String, KeysetPosition> positions = new HashMap<>();

		@Override
		public Verification verify(String cursor, UUID ownerId) {
			KeysetPosition position = this.positions.get(ownerId + ":" + cursor);
			return position == null ? new Verification.Invalid()
					: new Verification.Verified(position);
		}

		@Override
		public String issue(UUID ownerId, KeysetPosition position) {
			String cursor = "cursor-" + this.positions.size();
			this.positions.put(ownerId + ":" + cursor, position);
			return cursor;
		}
	}
}
