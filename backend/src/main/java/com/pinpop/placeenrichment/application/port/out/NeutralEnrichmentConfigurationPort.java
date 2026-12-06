package com.pinpop.placeenrichment.application.port.out;

import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;

/** Immutable startup settings. A changed configuration never replaces a persisted job pin. */
public interface NeutralEnrichmentConfigurationPort {
    boolean admissionEnabled();
    boolean workerEnabled();
    boolean queryEnabled();
    List<EnrichmentSourceProfile> profiles();
    Optional<NeutralEnrichmentBudget> budget();
}
