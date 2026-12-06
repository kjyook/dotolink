package com.pinpop.savedplacecard.application.service.query.libraryv2;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayAddress;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayCategory;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ListThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Region;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionCode;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionReason;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionStatus;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ThumbnailKind;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.SavedPlaceLibraryPage;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservation.Operation;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservation.Outcome;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservation.Reason;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservationPort;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountRequest;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountSnapshot;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRecord;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRequest;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.SearchCriteria;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryReadTransactionPort;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy.LibraryCategory;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.ExecutionProjection;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CursorContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.EffectiveQuery;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer.InvalidQueryException;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer.SearchValue;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.StorageState;

/** Framework-free orchestration for one count statement plus one limit+1 item statement. */
public final class SavedPlaceLibraryQueryService
		implements ListSavedPlaceLibraryCardsUseCase {

	private final SavedPlaceLibraryQueryRepository repository;
	private final SavedPlaceLibraryCursorPort cursors;
	private final SavedPlaceLibraryReadTransactionPort transactions;
	private final SavedPlaceLibraryQueryObservationPort observations;
	private final LongSupplier nanoTime;

	public SavedPlaceLibraryQueryService(
			SavedPlaceLibraryQueryRepository repository,
			SavedPlaceLibraryCursorPort cursors,
			SavedPlaceLibraryReadTransactionPort transactions,
			SavedPlaceLibraryQueryObservationPort observations,
			LongSupplier nanoTime) {
		this.repository = Objects.requireNonNull(repository, "repository");
		this.cursors = Objects.requireNonNull(cursors, "cursors");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.observations = Objects.requireNonNull(observations, "observations");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
	}

	@Override
	public ListSavedPlaceLibraryCardsResult list(ListSavedPlaceLibraryCardsQuery query) {
		Objects.requireNonNull(query, "query");
		long started = safeNow();
		try {
			SearchValue search = query.query() == null
					? null : SavedPlaceLibrarySearchNormalizer.query(query.query());
			EffectiveQuery effective = new EffectiveQuery(query.ownerId(), search,
					CategoryFilter.valueOf(query.category().name()),
					ExecutionFilter.valueOf(query.execution().name()), query.limit(), query.includeUserConfirmed(), query.includeMapSaved());
			CursorContext cursorContext = effective.cursorContext();
			WeekWindow continuationWeek = null;
			KeysetPosition after = null;
			if (query.cursor() != null) {
				SavedPlaceLibraryCursorPort.Verification verification =
						Objects.requireNonNull(
								this.cursors.verify(query.cursor(), cursorContext),
								"cursor verification");
				if (!(verification instanceof SavedPlaceLibraryCursorPort.Verification
						.Verified verified)) {
					return terminal(new ListSavedPlaceLibraryCardsResult.InvalidCursor(),
							Reason.PLACE_CARD_CURSOR_INVALID, started, null);
				}
				continuationWeek = verified.week();
				after = verified.position();
			}

			SearchCriteria criteria = new SearchCriteria(
					SavedPlaceLibrarySearchPolicy.specification(query.ownerId(), search),
					effective.category(), query.includeUserConfirmed(), query.includeMapSaved());
			WeekWindow frozenContinuationWeek = continuationWeek;
			KeysetPosition frozenAfter = after;
			ReadSnapshot snapshot = this.transactions.read(() -> {
				CountSnapshot count = this.repository.count(new CountRequest(
						criteria, frozenContinuationWeek == null
								? null : frozenContinuationWeek.weekStart()));
				if (frozenContinuationWeek != null
						&& !frozenContinuationWeek.equals(count.week())) {
					throw new IllegalStateException("continuation week changed");
				}
				List<ItemRecord> rows = this.repository.list(new ItemRequest(
						criteria, effective.execution(), count.week(), frozenAfter,
						effective.limit() + 1));
				return new ReadSnapshot(count, rows);
			});
			return success(effective, cursorContext, after, snapshot, started);
		}
		catch (InvalidQueryException invalid) {
			return terminal(new ListSavedPlaceLibraryCardsResult.InvalidQuery(),
					Reason.PLACE_CARD_QUERY_INVALID, started, null);
		}
		catch (SavedPlaceLibraryQueryFailure failure) {
			if (failure.kind() == SavedPlaceLibraryQueryFailure.Kind.TEMPORARILY_UNAVAILABLE) {
				return terminal(new ListSavedPlaceLibraryCardsResult.Failed(
						ListSavedPlaceLibraryCardsResult.Reason.TEMPORARILY_UNAVAILABLE),
						Reason.PLACE_CARD_TEMPORARILY_UNAVAILABLE, started, null);
			}
			return internal(started);
		}
		catch (RuntimeException failure) {
			return internal(started);
		}
	}

	private ListSavedPlaceLibraryCardsResult success(
			EffectiveQuery effective,
			CursorContext cursorContext,
			KeysetPosition after,
			ReadSnapshot snapshot,
			long started) {
		Objects.requireNonNull(snapshot, "snapshot");
		List<ItemRecord> rows = snapshot.rows();
		if (rows.size() > effective.limit() + 1) {
			throw new IllegalStateException("repository exceeded limit+1");
		}
		KeysetPosition previous = after;
		for (ItemRecord row : rows) {
			KeysetPosition current = row.position();
			if (previous != null && !SavedPlaceLibraryQueryPolicy.follows(previous, current)) {
				throw new IllegalStateException("repository rows are not keyset ordered");
			}
			previous = current;
		}
		boolean hasMore = rows.size() == effective.limit() + 1;
		List<ItemRecord> visibleRows = hasMore ? rows.subList(0, effective.limit()) : rows;
		List<SavedPlaceLibraryPage.Item> items = new ArrayList<>(visibleRows.size());
		for (ItemRecord row : visibleRows) {
			items.add(project(effective, snapshot.count().week(), row));
		}
		String nextCursor = null;
		if (hasMore) {
			ItemRecord last = visibleRows.getLast();
			nextCursor = this.cursors.issue(
					cursorContext, snapshot.count().week(), last.position());
			if (nextCursor == null || nextCursor.isEmpty()) {
				throw new IllegalStateException("cursor issuer returned an empty token");
			}
		}
		SavedPlaceLibraryQueryRepository.Counts count = snapshot.count().counts();
		SavedPlaceLibraryPage page = new SavedPlaceLibraryPage(
				effective.includeMapSaved() ? "pinpop-saved-place-card-list.v4" : effective.includeUserConfirmed() ? "pinpop-saved-place-card-list.v3" : "pinpop-saved-place-card-list.v2",
				new SavedPlaceLibraryPage.Query(
						SavedPlaceLibraryPage.Category.valueOf(effective.category().name()),
						SavedPlaceLibraryPage.Execution.valueOf(effective.execution().name()),
						SavedPlaceLibraryExecutionPolicy.TIME_ZONE,
						snapshot.count().week().weekStart(),
						snapshot.count().week().weekEndExclusive()),
				new SavedPlaceLibraryPage.Counts(
						count.total(), count.pending(), count.thisWeek(), count.visited()),
				items, new SavedPlaceLibraryPage.Page(effective.limit(), nextCursor));
		return terminal(new ListSavedPlaceLibraryCardsResult.Listed(page),
				Reason.NONE, started, items.size());
	}

	private static SavedPlaceLibraryPage.Item project(
			EffectiveQuery effective, WeekWindow week, ItemRecord row) {
		if (!effective.ownerId().equals(row.ownerId())
				|| row.storageState() != StorageState.ACTIVE) {
			throw new IllegalStateException("repository escaped the owner-active scope");
		}
		LibraryCategory category = SavedPlaceLibraryCategoryPolicy.resolve(
				row.categoryName(), row.categoryGroupCode());
		if (!SavedPlaceLibraryQueryPolicy.includes(effective.category(), category)) {
			throw new IllegalStateException("repository escaped the category filter");
		}
		String displayCategoryLabel = SavedPlaceLibraryCategoryPolicy.displayLabel(
				row.categoryName(), row.categoryGroupName(), category);
		ExecutionProjection execution = SavedPlaceLibraryExecutionPolicy.project(
				week, row.visitCount(), row.lastVisitedAt(), row.nextPlannedForDate());
		if (!SavedPlaceLibraryQueryPolicy.includes(effective.execution(), execution.status())) {
			throw new IllegalStateException("repository escaped the execution filter");
		}
		List<String> displayKeywords = effective.includeUserConfirmed() ? Objects.requireNonNull(row.selectedKeywords()).stream().limit(3).toList() : SavedPlaceLibraryKeywordPolicy.select(
				row.providerPlaceId(), row.enrichment(), row.v5Contexts()).values();
		String displayAddress = row.roadAddress() != null
				? row.roadAddress() : row.lotAddress();
		String inheritedCategoryLabel = row.categoryGroupName() != null
				? row.categoryGroupName() : row.categoryName();
		ListThumbnail thumbnail = row.representativePreviewUrl() == null ? null
				: new ListThumbnail(ThumbnailKind.SOURCE_PREVIEW,
						row.representativePreviewUrl());
		return new SavedPlaceLibraryPage.Item(row.cardId(), row.placeName(), region(row.region()),
				row.privateAddress() == null ? new DisplayAddress(displayAddress, row.roadAddress(), row.lotAddress()) : new DisplayAddress(row.privateAddress(), null, null, "USER_CONFIRMED"),
				new DisplayCategory(inheritedCategoryLabel, row.categoryName(),
						row.categoryGroupCode(), row.categoryGroupName()),
				row.lastSavedAt(), thumbnail,
				SavedPlaceLibraryPage.LibraryCategory.valueOf(category.name()),
				displayCategoryLabel, displayKeywords,
				SavedPlaceLibraryPage.ExecutionStatus.valueOf(execution.status().name()),
				execution.visitCount(), execution.lastVisitedAt(),
				execution.nextPlannedForDate());
	}

	private static Region region(SavedPlaceCardRegion region) {
		if (region.status() == SavedPlaceCardRegion.Status.AVAILABLE) {
			return new Region(RegionStatus.AVAILABLE,
					RegionCode.valueOf(region.code().name()), region.label(), null);
		}
		return new Region(RegionStatus.NOT_AVAILABLE, null, null,
				RegionReason.valueOf(region.reason().name()));
	}

	private ListSavedPlaceLibraryCardsResult internal(long started) {
		return terminal(new ListSavedPlaceLibraryCardsResult.Failed(
				ListSavedPlaceLibraryCardsResult.Reason.INTERNAL),
				Reason.PLACE_CARD_INTERNAL_ERROR, started, null);
	}

	private ListSavedPlaceLibraryCardsResult terminal(
			ListSavedPlaceLibraryCardsResult result,
			Reason reason,
			long started,
			Integer returnedItemCount) {
		try {
			Outcome outcome = reason == Reason.NONE ? Outcome.SUCCESS : Outcome.FAILURE;
			long elapsed = Math.max(0L, safeNow() - started);
			this.observations.record(new SavedPlaceLibraryQueryObservation(
					Operation.LIST_V2, outcome, reason, Duration.ofNanos(elapsed),
					returnedItemCount));
		}
		catch (RuntimeException ignored) {
			// Closed numeric observation never changes an owner-private result.
		}
		return result;
	}

	private long safeNow() {
		try {
			return this.nanoTime.getAsLong();
		}
		catch (RuntimeException ignored) {
			return 0L;
		}
	}

	private record ReadSnapshot(CountSnapshot count, List<ItemRecord> rows) {
		private ReadSnapshot {
			Objects.requireNonNull(count, "count");
			rows = List.copyOf(rows);
		}
	}
}
