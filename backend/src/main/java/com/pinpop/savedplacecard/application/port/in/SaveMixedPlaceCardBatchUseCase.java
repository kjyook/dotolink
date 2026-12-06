package com.pinpop.savedplacecard.application.port.in;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;

public interface SaveMixedPlaceCardBatchUseCase {
    SavePlaceCardBatchResult save(Command command);
    record Command(UUID ownerId, String url, String saveProof, String idempotencyKey,
            List<Selection> selections, long deadlineNanos, BooleanSupplier cancellation,boolean privateMutationAllowed) {
        public Command(UUID owner,String url,String proof,String key,List<Selection> selections,long deadline,BooleanSupplier cancellation){this(owner,url,proof,key,selections,deadline,cancellation,true);}
        public Command { selections = List.copyOf(selections); }
        @Override public String toString() { return "MixedSaveCommand[redacted]"; }
    }
    sealed interface Selection permits Kakao, PrivatePlace { }
    record Kakao(String candidateId, com.pinpop.savedplacecard.domain.SourceInformationChoice sourceInformationChoice) implements Selection {
        @Override public String toString() { return "KakaoSelection[redacted]"; }
    }
    record PrivatePlace(UserConfirmedPlace place) implements Selection {
        @Override public String toString() { return "PrivateSelection[redacted]"; }
    }
}
