package com.pinpop.savedplacecard.application.service.query;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailQuery;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailResult;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Card;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.ContentAvailability;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Freshness;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Location;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Place;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Presentation;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Provenance;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Relationship;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.RetentionState;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Sources;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.StorageState;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardPage;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Address;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.AvailabilityReason;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.AvailabilityStatus;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Category;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DetailThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayAddress;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayCategory;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ListThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Preview;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Region;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionCode;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionReason;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionStatus;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ResolvedContentType;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Source;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.SourcePlatform;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ThumbnailKind;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Unavailable;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort.Context;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort.Position;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation.Operation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation.Outcome;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservationPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardReadTransactionPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.CursorPosition;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.DetailRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRequest;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.SourceRecord;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

public final class SavedPlaceCardQueryService
		implements GetSavedPlaceCardDetailUseCase, ListSavedPlaceCardsUseCase {

	private static final Unavailable NOT_STORED = new Unavailable(
			AvailabilityStatus.NOT_AVAILABLE, AvailabilityReason.NOT_STORED);

	private static final ContentAvailability CONTENT_ABSENCE = new ContentAvailability(
			RetentionState.NOT_RETAINED, RetentionState.NOT_RETAINED,
			RetentionState.NOT_RETAINED, RetentionState.NOT_COLLECTED,
			RetentionState.NOT_COLLECTED);

	private final SavedPlaceCardQueryRepository repository;
	private final SavedPlaceCardCursorPort cursors;
	private final SavedPlaceCardQueryObservationPort observations;
	private final SavedPlaceCardReadTransactionPort reads;
	private final LongSupplier nanoTime;

	public SavedPlaceCardQueryService(
			SavedPlaceCardQueryRepository repository,
			SavedPlaceCardCursorPort cursors,
			SavedPlaceCardQueryObservationPort observations,
			SavedPlaceCardReadTransactionPort reads,
			LongSupplier nanoTime) {
		this.repository = Objects.requireNonNull(repository, "repository");
		this.cursors = Objects.requireNonNull(cursors, "cursors");
		this.observations = Objects.requireNonNull(observations, "observations");
		this.reads = Objects.requireNonNull(reads, "reads");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
	}

	@Override
	public GetSavedPlaceCardDetailResult get(GetSavedPlaceCardDetailQuery query) {
		Objects.requireNonNull(query, "query");
		long started = this.nanoTime.getAsLong();
		try {
			Optional<DetailRecord> found = this.reads.detail(() ->
					this.repository.findDetail(query.ownerId(), query.cardId(), 21));
			if (found.isEmpty()) {
				observe(Operation.DETAIL, Outcome.NOT_FOUND, started, 0, false);
				return new GetSavedPlaceCardDetailResult.NotFound();
			}
			SavedPlaceCardDetail detail = projectDetail(found.orElseThrow());
			observe(Operation.DETAIL, Outcome.SUCCESS, started, 1,
					detail.sources().truncated());
			return new GetSavedPlaceCardDetailResult.Found(detail);
		}
		catch (SavedPlaceCardQueryFailure failure) {
			boolean temporary = failure.kind()
					== SavedPlaceCardQueryFailure.Kind.TEMPORARILY_UNAVAILABLE;
			observe(Operation.DETAIL, temporary ? Outcome.UNAVAILABLE : Outcome.INTERNAL,
					started, 0, false);
			return new GetSavedPlaceCardDetailResult.Failed(temporary
					? GetSavedPlaceCardDetailResult.Reason.TEMPORARILY_UNAVAILABLE
					: GetSavedPlaceCardDetailResult.Reason.INTERNAL);
		}
		catch (RuntimeException failure) {
			observe(Operation.DETAIL, Outcome.INTERNAL, started, 0, false);
			return new GetSavedPlaceCardDetailResult.Failed(
					GetSavedPlaceCardDetailResult.Reason.INTERNAL);
		}
	}

	@Override
	public ListSavedPlaceCardsResult list(ListSavedPlaceCardsQuery query) {
		Objects.requireNonNull(query, "query");
		long started = this.nanoTime.getAsLong();
		SavedPlaceCardRegion.Code regionCode = query.regionCode() == null
				? null : SavedPlaceCardRegion.Code.valueOf(query.regionCode().name());
		Context context = new Context(
				query.ownerId(), query.categoryGroupCode(), regionCode, query.limit());
		CursorPosition after = null;
		if (query.cursor() != null) {
			SavedPlaceCardCursorPort.Verification verification =
					this.cursors.verify(query.cursor(), context);
			if (!(verification instanceof SavedPlaceCardCursorPort.Verification.Verified valid)) {
				observe(Operation.LIST, Outcome.INVALID, started, 0, false);
				return new ListSavedPlaceCardsResult.InvalidCursor();
			}
			after = new CursorPosition(
					valid.position().lastSavedAt(), valid.position().cardId());
		}

		try {
			CursorPosition position = after;
			List<ListRecord> rows = this.reads.list(() ->
					this.repository.list(new ListRequest(
							query.ownerId(), query.categoryGroupCode(), regionCode, position,
							query.limit() + 1)));
			boolean truncated = rows.size() > query.limit();
			List<ListRecord> visibleRows = truncated
					? rows.subList(0, query.limit()) : rows;
			List<SavedPlaceCardPage.Item> items = visibleRows.stream()
					.map(SavedPlaceCardQueryService::listItem)
					.toList();
			String nextCursor = null;
			if (truncated) {
				ListRecord last = visibleRows.getLast();
				nextCursor = this.cursors.issue(context,
						new Position(last.lastSavedAt(), last.cardId()));
			}
			SavedPlaceCardPage page = new SavedPlaceCardPage(
					"pinpop-saved-place-card-list.v1", items,
					new SavedPlaceCardPage.Page(query.limit(), nextCursor));
			observe(Operation.LIST, Outcome.SUCCESS, started, items.size(), truncated);
			return new ListSavedPlaceCardsResult.Listed(page);
		}
		catch (SavedPlaceCardQueryFailure failure) {
			boolean temporary = failure.kind()
					== SavedPlaceCardQueryFailure.Kind.TEMPORARILY_UNAVAILABLE;
			observe(Operation.LIST, temporary ? Outcome.UNAVAILABLE : Outcome.INTERNAL,
					started, 0, false);
			return new ListSavedPlaceCardsResult.Failed(temporary
					? ListSavedPlaceCardsResult.Reason.TEMPORARILY_UNAVAILABLE
					: ListSavedPlaceCardsResult.Reason.INTERNAL);
		}
		catch (RuntimeException failure) {
			observe(Operation.LIST, Outcome.INTERNAL, started, 0, false);
			return new ListSavedPlaceCardsResult.Failed(
					ListSavedPlaceCardsResult.Reason.INTERNAL);
		}
	}

	public static SavedPlaceCardDetail projectDetail(DetailRecord row) {
		List<Source> sources = row.sources().stream()
				.map(SavedPlaceCardQueryService::source)
				.toList();
		Source representative = sources.getFirst();
		SavedPlaceCardRegion resolved = SavedPlaceCardRegion.resolve(
				row.roadAddress(), row.lotAddress());
		DetailThumbnail thumbnail = representative.preview() == null ? null
				: new DetailThumbnail(ThumbnailKind.SOURCE_PREVIEW,
						representative.preview().url(), representative.openUrl());
		String categoryLabel = row.categoryGroupName() != null
				? row.categoryGroupName() : row.categoryName();
		return new SavedPlaceCardDetail(
				"pinpop-saved-place-card-detail.v1",
				new Card(row.cardId(), Relationship.OWNED, StorageState.ACTIVE,
						row.savedAt(), row.lastSavedAt(), row.updatedAt(), row.cardRevision()),
				new Presentation(row.placeName(), null, representative.platform(),
						categoryLabel, region(resolved), thumbnail),
				representative,
				new Sources(sources, row.sourcesTruncated()),
				new Place(SavedPlaceCardDetail.Provider.KAKAO, row.placeName(),
						new Category(row.categoryName(), row.categoryGroupCode(),
								row.categoryGroupName()),
						row.phone(), new Address(row.lotAddress(), row.roadAddress()),
						new Location(decimal(row.longitude(), -180, 180),
								decimal(row.latitude(), -90, 90)),
						row.placeUrl(), new Provenance(row.providerObservedAt(),
								row.providerSnapshotRevision(),
								new Freshness("NOT_AVAILABLE", "NOT_STORED"))),
				CONTENT_ABSENCE, NOT_STORED, NOT_STORED, NOT_STORED);
	}

	private static Source source(SourceRecord source) {
		Preview preview = source.previewUrl() == null ? null : new Preview(
				source.previewUrl(), source.previewObservedAt(), source.retentionClass());
		return new Source(source.sourceId(), SourcePlatform.valueOf(source.platform()),
				ResolvedContentType.valueOf(source.resolvedContentType()),
				source.normalizedUrl(), preview, source.linkedAt(), source.representative());
	}

	private static SavedPlaceCardPage.Item listItem(ListRecord row) {
		String displayAddress = row.roadAddress() != null
				? row.roadAddress() : row.lotAddress();
		String displayCategory = row.categoryGroupName() != null
				? row.categoryGroupName() : row.categoryName();
		ListThumbnail thumbnail = row.representativePreviewUrl() == null ? null
				: new ListThumbnail(ThumbnailKind.SOURCE_PREVIEW,
						row.representativePreviewUrl());
		return new SavedPlaceCardPage.Item(row.cardId(), row.placeName(),
				region(row.region()),
				new DisplayAddress(displayAddress, row.roadAddress(), row.lotAddress()),
				new DisplayCategory(displayCategory, row.categoryName(),
						row.categoryGroupCode(), row.categoryGroupName()),
				row.lastSavedAt(), thumbnail);
	}

	private static Region region(SavedPlaceCardRegion region) {
		if (region.status() == SavedPlaceCardRegion.Status.AVAILABLE) {
			return new Region(RegionStatus.AVAILABLE,
					RegionCode.valueOf(region.code().name()), region.label(), null);
		}
		return new Region(RegionStatus.NOT_AVAILABLE, null, null,
				RegionReason.valueOf(region.reason().name()));
	}

	private static String decimal(BigDecimal value, int minimum, int maximum) {
		if (value.compareTo(BigDecimal.valueOf(minimum)) < 0
				|| value.compareTo(BigDecimal.valueOf(maximum)) > 0) {
			throw new IllegalArgumentException("coordinate is outside the approved range");
		}
		return value.setScale(15, RoundingMode.UNNECESSARY).toPlainString();
	}

	private void observe(
			Operation operation, Outcome outcome, long started,
			int returnedCount, boolean truncated) {
		try {
			long elapsed = Math.max(0L, this.nanoTime.getAsLong() - started);
			this.observations.record(new SavedPlaceCardQueryObservation(
					operation, outcome, Duration.ofNanos(elapsed), returnedCount,
					truncated ? 1 : 0));
		}
		catch (RuntimeException ignored) {
			// Observation must not change a private read result.
		}
	}
}
