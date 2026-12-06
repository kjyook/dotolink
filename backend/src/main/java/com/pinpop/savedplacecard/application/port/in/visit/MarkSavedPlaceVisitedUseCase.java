package com.pinpop.savedplacecard.application.port.in.visit;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.MarkVisited;

public interface MarkSavedPlaceVisitedUseCase {

	SavedPlaceVisitMutationResult markVisited(MarkVisited command);

}
