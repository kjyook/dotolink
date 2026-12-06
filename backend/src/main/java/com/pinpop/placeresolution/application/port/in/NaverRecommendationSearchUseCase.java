package com.pinpop.placeresolution.application.port.in;

import java.util.*;
import java.util.function.BooleanSupplier;

/** Local-only search inside an already admitted recommendation; no second user admission or request lease. */
public interface NaverRecommendationSearchUseCase {
    Snapshot searchAdmitted(Command command);
    Snapshot restore(Confirmation command);
    void requireAccess(UUID owner,UUID epoch,List<NeutralPlaceAccessUseCase.Binding> frozen);
    record Command(UUID owner,UUID epoch,String query,UUID admissionId,long deadlineNanos,BooleanSupplier cancelled) {
        @Override public String toString(){return "AdmittedNaverRecommendationSearch[redacted]";}
    }
    record Confirmation(UUID owner,UUID epoch,UUID searchId,String inventoryProof,String candidateId,
            NaverSelectionProofUseCase.Choice choice,long deadlineNanos) {
        @Override public String toString(){return "NaverRecommendationConfirmation[redacted]";}
    }
    record Snapshot(NaverMapPlaceSearchUseCase.Response response,List<NeutralPlaceAccessUseCase.Binding> bindings) {
        public Snapshot{bindings=List.copyOf(bindings);}
        @Override public String toString(){return "NaverRecommendationSnapshot[redacted]";}
    }
}
