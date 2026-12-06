package com.pinpop.savedplacecard.application.port.in;

import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.Status;
import java.util.List;
import java.util.UUID;

public interface SaveNaverBookmarkImportBatchUseCase {
    Result save(UUID owner,List<Row> rows,long deadlineNanos);
    record Row(UUID itemId,String idempotencyKey,String saveAuthorizationToken,String saveProof,String candidateId,SaveNaverMapPlaceUseCase.Choice identityChoice) {
        @Override public String toString(){return "BookmarkSaveRow[redacted]";}
    }
    enum State { SAVED,ALREADY_SAVED,REJECTED,NOT_ATTEMPTED,UNKNOWN }
    enum Reason { REQUEST_INVALID,IDEMPOTENCY_CONFLICT,SOURCE_INFORMATION_CHANGED,IDENTITY_SELECTION_CHANGED,IDENTITY_CONFLICT,
        PLACE_DATA_EPOCH_EXPIRED,PLACE_CAPABILITY_UNAVAILABLE,PROOF_INVALID,PROOF_EXPIRED,CATEGORY_POLICY_CHANGED,PAYLOAD_TOO_LARGE,
        TOKEN_INVALID,SNAPSHOT_EXPIRED,IMPORT_ACCESS_DENIED,EPOCH_CHANGED,DEADLINE_EXCEEDED,UNAVAILABLE }
    record Item(UUID itemId,State state,UUID cardId,UUID placeId,Long revision,Reason reason,Status enrichment) { }
    record Result(String schemaVersion,List<Item> rows) { public Result {rows=List.copyOf(rows);} }
}
