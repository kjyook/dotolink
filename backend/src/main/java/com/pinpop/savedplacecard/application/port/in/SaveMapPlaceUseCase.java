package com.pinpop.savedplacecard.application.port.in;
import java.util.UUID;
/** Source-less save uses the same durable batch namespace and commit core. */
public interface SaveMapPlaceUseCase {
    Result saveMap(Command command);
    record Command(UUID ownerId,String selectionProof,String resultId,String idempotencyKey){
        @Override public String toString(){return "MapSaveCommand[redacted]";}
    }
    sealed interface Result permits Saved,Failed { }
    record Saved(UUID cardId,SavePlaceCardBatchResult.Outcome outcome) implements Result { }
    record Failed(Code code) implements Result { }
    enum Code {
        MAP_SAVE_REQUEST_INVALID(400,false),MAP_SAVE_REQUEST_TOO_LARGE(413,false),MAP_SAVE_UNSUPPORTED_MEDIA_TYPE(415,false),
        MAP_SAVE_UNAVAILABLE(503,true),MAP_SAVE_INTERNAL_ERROR(500,false),MAP_SAVE_PROOF_INVALID(422,false),MAP_SAVE_PROOF_EXPIRED(409,false),MAP_SAVE_IDEMPOTENCY_CONFLICT(409,false);
        private final int status;private final boolean retryable;
        Code(int status,boolean retryable){this.status=status;this.retryable=retryable;}
        public int status(){return status;}public boolean retryable(){return retryable;}
    }
}
