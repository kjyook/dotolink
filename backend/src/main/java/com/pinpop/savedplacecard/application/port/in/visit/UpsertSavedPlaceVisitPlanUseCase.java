package com.pinpop.savedplacecard.application.port.in.visit;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.UpsertPlan;

public interface UpsertSavedPlaceVisitPlanUseCase {

	SavedPlaceVisitMutationResult upsert(UpsertPlan command);

}
