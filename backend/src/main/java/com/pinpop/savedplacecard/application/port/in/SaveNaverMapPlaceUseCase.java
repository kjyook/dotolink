package com.pinpop.savedplacecard.application.port.in;

import java.util.UUID;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision;

public interface SaveNaverMapPlaceUseCase {
    Saved save(Command command);
    record Choice(String kind,UUID placeId,UUID cardId,long expectedRevision) { }
    record ImportAuthorization(UUID itemId,String token) {
        @Override public String toString(){return "ImportAuthorization[redacted]";}
    }
    record Command(UUID owner,String saveProof,String candidateId,String idempotencyKey,Choice identityChoice,long deadlineNanos,ContractRevision contractRevision,boolean sharedEnrichment,ImportAuthorization importAuthorization) {
        public Command(UUID owner,String proof,String candidate,String key,Choice choice,long deadline,ContractRevision revision,boolean shared){this(owner,proof,candidate,key,choice,deadline,revision,shared,null);}
        public Command(UUID owner,String proof,String candidate,String key,Choice choice,long deadline,ContractRevision revision){this(owner,proof,candidate,key,choice,deadline,revision,false);}
        public Command(UUID owner,String proof,String candidate,String key,Choice choice,long deadline){this(owner,proof,candidate,key,choice,deadline,ContractRevision.NEUTRAL_V2);}
        public Command{java.util.Objects.requireNonNull(contractRevision);}
        @Override public String toString(){return "NeutralMapSaveCommand[redacted]";}
    }
    record Saved(UUID dataEpoch,UUID cardId,SavePlaceCardBatchResult.Outcome outcome,long revision,UUID placeId,String identityScheme) {
        public Saved(UUID epoch,UUID card,SavePlaceCardBatchResult.Outcome outcome,long revision){this(epoch,card,outcome,revision,null,null);}
    }
    enum Code { PLACE_CONTRACT_REQUIRED,REQUEST_INVALID,IDEMPOTENCY_CONFLICT,SOURCE_INFORMATION_CHANGED,IDENTITY_SELECTION_CHANGED,IDENTITY_CONFLICT,PLACE_DATA_EPOCH_EXPIRED,PLACE_CAPABILITY_UNAVAILABLE,PROOF_INVALID,PROOF_EXPIRED,CATEGORY_POLICY_CHANGED,PAYLOAD_TOO_LARGE,UNAVAILABLE }
    final class Rejected extends RuntimeException {
        private final Code code;
        public Rejected(Code code){super("neutral map save rejected");this.code=java.util.Objects.requireNonNull(code);}
        public Code code(){return code;}
    }
}
