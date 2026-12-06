package com.pinpop.savedplacecard.application.port.out.neutral;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.*;
/** Adapts existing family cursor cryptography without adding a new key or wire format. */
public interface NeutralLibraryCursors {
    Verified verify(Query query);
    String issue(Query query,Week week,CursorPosition position);
    record Verified(Week week,CursorPosition position) { }
}
