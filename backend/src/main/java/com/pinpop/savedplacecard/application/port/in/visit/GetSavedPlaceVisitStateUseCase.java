package com.pinpop.savedplacecard.application.port.in.visit;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.GetState;

public interface GetSavedPlaceVisitStateUseCase {

	SavedPlaceVisitStateResult getState(GetState command);

}
