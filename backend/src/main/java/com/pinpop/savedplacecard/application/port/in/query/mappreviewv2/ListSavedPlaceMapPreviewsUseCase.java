package com.pinpop.savedplacecard.application.port.in.query.mappreviewv2;

@FunctionalInterface
public interface ListSavedPlaceMapPreviewsUseCase {

	ListSavedPlaceMapPreviewsResult list(ListSavedPlaceMapPreviewsQuery query);
}
