package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
final class NeutralReadTransactions {
    private NeutralReadTransactions(){ }
    static <T>T read(NeutralPlaceTransactions tx,long deadline,java.util.function.Supplier<T> work){
        try{return tx.read(deadline,work);}catch(com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.RightsUnavailable denied){throw new NeutralSavedPlaceReadFailure(NeutralSavedPlaceReadFailure.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}catch(NeutralPlaceAccessUseCase.Rejected denied){throw new NeutralSavedPlaceReadFailure(denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED:NeutralSavedPlaceReadFailure.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}
    }
}
