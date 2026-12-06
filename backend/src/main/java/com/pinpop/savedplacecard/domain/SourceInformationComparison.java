package com.pinpop.savedplacecard.domain;

import java.util.Objects;
import java.util.UUID;

/** Internal comparison includes the pre-attach fallback identity so KEEP cannot drift to a new link. */
public record SourceInformationComparison(int ordinal, UUID cardId, Long revision, Action action,
        UUID existingSourceId, SavedPlaceSourceInformation existingInformation,
        SavedPlaceSourceInformation incomingInformation) {
    public enum Action { NEW, ALREADY_LINKED, FILL_EMPTY, KEEP_EXISTING, ATTACH_ONLY, CHOOSE }
    public static SourceInformationComparison compare(int ordinal, UUID cardId, Long revision, boolean linked,
            UUID sourceId, SavedPlaceSourceInformation existing, SavedPlaceSourceInformation incoming) {
        Action action = cardId == null ? Action.NEW : linked ? Action.ALREADY_LINKED : incoming == null ? Action.KEEP_EXISTING
                : existing == null ? Action.FILL_EMPTY : existing.sameInformation(incoming) ? Action.ATTACH_ONLY : Action.CHOOSE;
        return new SourceInformationComparison(ordinal, cardId, revision, action, sourceId, existing, incoming);
    }
    public boolean accepts(SourceInformationChoice choice) {
        return choice != null && Objects.equals(cardId, choice.expectedCardId()) && Objects.equals(revision, choice.expectedRevision())
                && (action == Action.CHOOSE ? choice.decision() != SourceInformationChoice.Decision.AUTO
                    : choice.decision() == SourceInformationChoice.Decision.AUTO);
    }
    public UUID selectedSourceId(UUID incomingSourceId, SourceInformationChoice choice) {
        boolean incoming = action == Action.NEW || action == Action.FILL_EMPTY
                || action == Action.CHOOSE && choice != null && choice.decision() == SourceInformationChoice.Decision.USE_INCOMING;
        return incoming && incomingInformation != null ? incomingSourceId : existingSourceId;
    }
    @Override public String toString() { return "SourceInformationComparison[action=" + action + "]"; }
}
