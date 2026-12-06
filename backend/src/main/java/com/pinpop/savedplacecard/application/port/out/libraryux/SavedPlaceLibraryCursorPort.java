package com.pinpop.savedplacecard.application.port.out.libraryux;

import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CursorPosition;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;

public interface SavedPlaceLibraryCursorPort {

	Verified verify(String cursor, Query query);

	String issue(Query query, Week week, CursorPosition position);

	record Verified(Week week, CursorPosition position) { }
}
