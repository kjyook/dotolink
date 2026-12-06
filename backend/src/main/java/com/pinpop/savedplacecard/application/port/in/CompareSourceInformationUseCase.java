package com.pinpop.savedplacecard.application.port.in;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation;
import com.pinpop.savedplacecard.domain.SourceInformationComparison.Action;

public interface CompareSourceInformationUseCase {
    Result compare(Command command);
    record Command(UUID ownerId, String url, String saveProof, List<String> selectedCandidateIds,
            long deadlineNanos, BooleanSupplier cancelled) {
        public Command { selectedCandidateIds = List.copyOf(selectedCandidateIds); }
        @Override public String toString() { return "CompareInformationCommand[redacted]"; }
    }
    sealed interface Result permits Compared, Failed { }
    record Compared(String schemaVersion, List<Item> items) implements Result {
        public Compared(List<Item> items) { this("saved-place-source-information-comparison.v1", List.copyOf(items)); }
        @Override public String toString() { return "ComparedInformation[redacted]"; }
    }
    record Item(String candidateId, UUID expectedCardId, Long expectedRevision, Action action,
            SavedPlaceSourceInformation existingInformation, SavedPlaceSourceInformation incomingInformation) {
        @Override public String toString() { return "ComparedInformationItem[action=" + action + "]"; }
    }
    record Failed(SavePlaceCardBatchResult.Reason reason) implements Result { }
}
