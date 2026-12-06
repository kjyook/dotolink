package com.pinpop.savedplacecard.application.port.out;

import java.util.List;
import java.util.UUID;
import com.pinpop.savedplacecard.domain.*;

public interface SourceInformationRepository {
    List<SourceInformationComparison> compare(SavedPlaceCardBatch batch, boolean lockCards);
    SavedPlaceSourceInformation selected(UUID ownerId, UUID cardId);
}
