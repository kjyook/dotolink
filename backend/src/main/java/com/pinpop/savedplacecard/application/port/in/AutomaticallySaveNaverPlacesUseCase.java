package com.pinpop.savedplacecard.application.port.in;

import java.time.Instant;
import java.util.UUID;

/** Internal completion handoff, authorized by the existing Job transaction. Not an HTTP API. */
public interface AutomaticallySaveNaverPlacesUseCase {
    Saved save(Command command);
    record Command(UUID owner,UUID dataEpoch,UUID jobId,long resultRevision,String resultDigest,
            Instant expiresAt,UUID operationKey,long deadlineNanos) {
        public Command {
            java.util.Objects.requireNonNull(owner);java.util.Objects.requireNonNull(dataEpoch);java.util.Objects.requireNonNull(jobId);
            java.util.Objects.requireNonNull(expiresAt);java.util.Objects.requireNonNull(operationKey);
            if(resultRevision<1||resultDigest==null||!resultDigest.matches("[0-9a-f]{64}")||operationKey.version()!=4)
                throw new IllegalArgumentException("automatic save binding");
        }
        @Override public String toString(){return "AutomaticPlaceSave[redacted]";}
    }
    record Saved(int savedPlaceCount,int createdPlaceCount,int newlyLinkedPlaceCount,String selectionDigest) {
        public Saved {if(selectionDigest==null||!selectionDigest.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("selection digest");if(savedPlaceCount<1||savedPlaceCount>10||createdPlaceCount<0||newlyLinkedPlaceCount<0||createdPlaceCount+newlyLinkedPlaceCount>savedPlaceCount)throw new IllegalArgumentException("saved counts");}
    }
}
