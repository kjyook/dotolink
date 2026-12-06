package com.pinpop.savedplacecard.application.port.in;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
/** Reuses owner-private favorite/removal receipts; original neutral rights are checked inside the transaction. */
public interface NeutralLibraryCardUseCase {
    SavedPlaceLibraryUseCase.Result<SavedPlaceLibraryUseCase.FavoriteState> favoriteState(UUID owner,UUID card,long deadlineNanos);
    SavedPlaceLibraryUseCase.MutationResult mutate(SavedPlaceLibraryUseCase.MutationCommand command,long deadlineNanos);
}
