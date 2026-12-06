package com.pinpop.placeenrichment.application.port.out;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.util.*;
public interface SharedEnrichmentConfiguration {
    default Optional<SharedUsePolicy> policy(){return Optional.empty();}
    default boolean readPolicyMismatch(){return false;}
    default boolean policyApplied(){return true;}
    default java.time.Instant inputRevokedBefore(){return null;}
    boolean queryEnabled();
    boolean admissionEnabled();
    /** Admission of already accepted durable intents, independent of new HTTP acceptance. */
    default boolean deferredAdmissionEnabled(){return admissionEnabled();}
    boolean workerEnabled();
    default boolean relayEnabled(){return false;}
    boolean imageCollectionEnabled();
    List<SharedEnrichmentSourceProfile> profiles();
    Optional<NeutralEnrichmentBudget> budget();
}
