package com.pinpop.savedplacecard.application.service.query.mappreviewv2;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsQuery;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsResult;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.SavedPlaceMapPreviewPage;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ItemRecord;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy.LibraryCategory;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy.KeysetPosition;

/** Framework-free owner-scoped map-preview projection. */
public final class SavedPlaceMapPreviewQueryService
		implements ListSavedPlaceMapPreviewsUseCase {

	private final SavedPlaceMapPreviewQueryRepository repository;
	private final SavedPlaceMapPreviewCursorPort cursors;

	public SavedPlaceMapPreviewQueryService(
			SavedPlaceMapPreviewQueryRepository repository,
			SavedPlaceMapPreviewCursorPort cursors) {
		this.repository = Objects.requireNonNull(repository, "repository");
		this.cursors = Objects.requireNonNull(cursors, "cursors");
	}

	@Override
	public ListSavedPlaceMapPreviewsResult list(ListSavedPlaceMapPreviewsQuery query) {
		Objects.requireNonNull(query, "query");
		try {
			KeysetPosition after = null;
			if (query.cursor() != null) {
				SavedPlaceMapPreviewCursorPort.Verification verification =
						Objects.requireNonNull(
								this.cursors.verify(query.cursor(), query.ownerId(), query.includeUserConfirmed(), query.includeAddress(), query.includeMapSaved()),
								"cursor verification");
				if (!(verification instanceof SavedPlaceMapPreviewCursorPort.Verification
						.Verified verified)) {
					return new ListSavedPlaceMapPreviewsResult.InvalidCursor();
				}
				after = verified.position();
			}
			List<ItemRecord> rows = List.copyOf(this.repository.list(new ListRequest(
					query.ownerId(), after, SavedPlaceMapPreviewQueryPolicy.MAXIMUM_ROWS, query.includeUserConfirmed(), query.includeAddress(), query.includeMapSaved())));
			return success(query, after, rows);
		}
		catch (SavedPlaceMapPreviewQueryFailure failure) {
			return new ListSavedPlaceMapPreviewsResult.Failed(
					failure.kind() == SavedPlaceMapPreviewQueryFailure.Kind.TEMPORARILY_UNAVAILABLE
							? ListSavedPlaceMapPreviewsResult.Reason.TEMPORARILY_UNAVAILABLE
							: ListSavedPlaceMapPreviewsResult.Reason.INTERNAL);
		}
		catch (RuntimeException failure) {
			return new ListSavedPlaceMapPreviewsResult.Failed(
					ListSavedPlaceMapPreviewsResult.Reason.INTERNAL);
		}
	}

	private ListSavedPlaceMapPreviewsResult success(
			ListSavedPlaceMapPreviewsQuery query,
			KeysetPosition after,
			List<ItemRecord> rows) {
		if (rows.size() > SavedPlaceMapPreviewQueryPolicy.MAXIMUM_ROWS) {
			throw new IllegalStateException("repository exceeded map-preview limit+1");
		}
		KeysetPosition previous = after;
		for (ItemRecord row : rows) {
			if (!query.ownerId().equals(row.ownerId()) || !"ACTIVE".equals(row.storageState())) {
				throw new IllegalStateException("repository escaped owner-active scope");
			}
			if (previous != null
					&& !SavedPlaceMapPreviewQueryPolicy.follows(previous, row.position())) {
				throw new IllegalStateException("repository rows are not keyset ordered");
			}
			previous = row.position();
		}

		boolean hasMore = rows.size() == SavedPlaceMapPreviewQueryPolicy.MAXIMUM_ROWS;
		List<ItemRecord> visible = hasMore
				? rows.subList(0, SavedPlaceMapPreviewQueryPolicy.PAGE_LIMIT) : rows;
		List<SavedPlaceMapPreviewPage.Item> items = new ArrayList<>(visible.size());
		for (ItemRecord row : visible) {
			items.add(project(row, query.includeAddress()));
		}
		String nextCursor = null;
		if (hasMore) {
			nextCursor = this.cursors.issue(query.ownerId(), visible.getLast().position(), query.includeUserConfirmed(), query.includeAddress(), query.includeMapSaved());
			if (nextCursor == null || nextCursor.isEmpty()) {
				throw new IllegalStateException("cursor issuer returned an empty token");
			}
		}
		return new ListSavedPlaceMapPreviewsResult.Listed(new SavedPlaceMapPreviewPage(
				query.includeAddress() ? SavedPlaceMapPreviewPage.ADDRESS_SCHEMA_VERSION : SavedPlaceMapPreviewPage.SCHEMA_VERSION,
				items,
				new SavedPlaceMapPreviewPage.Page(
						SavedPlaceMapPreviewQueryPolicy.PAGE_LIMIT, nextCursor)));
	}

	private static SavedPlaceMapPreviewPage.Item project(ItemRecord row, boolean includeAddress) {
		if (!row.currentSnapshotValid() || row.displayName() == null
				|| row.longitude() == null || row.latitude() == null) {
			throw new IllegalStateException("current Kakao snapshot is missing or invalid");
		}
		LibraryCategory category = SavedPlaceLibraryCategoryPolicy.resolve(
				row.categoryName(), row.categoryGroupCode());
		String label = SavedPlaceLibraryCategoryPolicy.displayLabel(
				row.categoryName(), row.categoryGroupName(), category);
		List<String> keywords = row.selectedKeywords() != null ? row.selectedKeywords().stream().limit(3).toList() : SavedPlaceLibraryKeywordPolicy.select(
				row.providerPlaceId(), row.enrichment(), row.v5Contexts()).values();
		return new SavedPlaceMapPreviewPage.Item(
				row.cardId(), row.displayName(), row.longitude(), row.latitude(),
				SavedPlaceMapPreviewPage.LibraryCategory.valueOf(category.name()),
				label, keywords, includeAddress ? com.pinpop.savedplacecard.domain.query.mappreviewv2
                        .SavedPlaceMapPreviewAddressPolicy.select(row.providerPlaceId() == null,
                                row.roadAddressName(), row.addressName(), row.userConfirmedAddress()) : null);
	}
}
