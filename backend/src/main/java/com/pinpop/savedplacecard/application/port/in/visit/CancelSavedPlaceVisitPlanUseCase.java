package com.pinpop.savedplacecard.application.port.in.visit;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.CancelPlan;

public interface CancelSavedPlaceVisitPlanUseCase {

	SavedPlaceVisitMutationResult cancel(CancelPlan command);

}
