package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import java.util.*;
import java.util.function.BooleanSupplier;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository;
/** Shared epoch fence -> owner lock -> current rights -> existing single-attempt mutation and receipt. */
public final class NeutralLibraryCardService implements NeutralLibraryCardUseCase {
    private final NeutralPlaceTransactions transactions;private final NeutralPlacePersistenceStore store;private final ReadNeutralSavedPlaceUseCase reader;private final SavedPlaceLibraryRepository library;private final BooleanSupplier enabled;
    public NeutralLibraryCardService(NeutralPlaceTransactions transactions,NeutralPlacePersistenceStore store,ReadNeutralSavedPlaceUseCase reader,SavedPlaceLibraryRepository library,BooleanSupplier enabled){this.transactions=transactions;this.store=store;this.reader=reader;this.library=library;this.enabled=enabled;}
    @Override public SavedPlaceLibraryUseCase.Result<SavedPlaceLibraryUseCase.FavoriteState> favoriteState(UUID owner,UUID card,long deadline){return transactions.read(deadline,()->{
        available();if(!reader.requireAccess(owner,card,deadline))throw new IllegalArgumentException("neutral card unavailable");
        try{var state=library.favoriteState(owner,card);com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.requireRevision(state.revision());return new SavedPlaceLibraryUseCase.Result.Success<>(new SavedPlaceLibraryUseCase.FavoriteState(state.cardId(),state.favorite(),state.revision()));}catch(SavedPlaceLibraryRepository.NotFound missing){return new SavedPlaceLibraryUseCase.Result.Failure<>(SavedPlaceLibraryUseCase.Reason.NOT_FOUND);}
    });}
    @Override public SavedPlaceLibraryUseCase.MutationResult mutate(SavedPlaceLibraryUseCase.MutationCommand command,long deadline){return transactions.write(deadline,()->{
        available();store.lockOwner(command.ownerId());if(!reader.requireAccess(command.ownerId(),command.cardId(),deadline))throw new IllegalArgumentException("neutral card unavailable");
        var input=new SavedPlaceLibraryRepository.MutationCommand(command.ownerId(),command.cardId(),command.expectedRevision(),command.idempotencyKey(),command.favorite());
        var result=command.favorite()==null?library.remove(input):library.favorite(input);return com.pinpop.savedplacecard.application.service.libraryux.SavedPlaceLibraryService.mutation(command,result);
    });}
    private void available(){if(!enabled.getAsBoolean())throw new IllegalStateException("neutral library unavailable");}
}
