package com.pinpop.extractioncompletion.application.service;

import com.pinpop.savedplacecard.application.port.in.AutomaticallySaveNaverPlacesUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import java.time.Instant;
import java.util.UUID;

/** No store access, public proof issuance, or provider calls. */
public final class CompleteExtractionSaveService {
    private final AutomaticallySaveNaverPlacesUseCase saves;
    public CompleteExtractionSaveService(AutomaticallySaveNaverPlacesUseCase saves){this.saves=java.util.Objects.requireNonNull(saves);}
    public record Command(UUID owner,UUID epoch,UUID job,long revision,String digest,Instant expiry,UUID operation,long deadline) { }
    public record Result(int count,int created,int linked,String digest,String reason) { }
    public Result save(Command c) {
        try {
            var r=saves.save(new AutomaticallySaveNaverPlacesUseCase.Command(c.owner(),c.epoch(),c.job(),c.revision(),c.digest(),c.expiry(),c.operation(),c.deadline()));
            return new Result(r.savedPlaceCount(),r.createdPlaceCount(),r.newlyLinkedPlaceCount(),r.selectionDigest(),null);
        } catch(SaveNaverMapPlaceUseCase.Rejected rejected) {
            String reason=switch(rejected.code()) {
                case SOURCE_INFORMATION_CHANGED -> "SOURCE_INFORMATION_REVIEW";
                case IDENTITY_SELECTION_CHANGED,IDENTITY_CONFLICT -> "IDENTITY_REVIEW";
                case REQUEST_INVALID,IDEMPOTENCY_CONFLICT,CATEGORY_POLICY_CHANGED,PAYLOAD_TOO_LARGE -> "SAVE_REJECTED";
                default -> null;
            };
            // Rights/epoch/owner/SQL availability failures abort the outer completion as well.
            if(reason==null)throw rejected;
            return new Result(0,0,0,null,reason);
        }
    }
}
