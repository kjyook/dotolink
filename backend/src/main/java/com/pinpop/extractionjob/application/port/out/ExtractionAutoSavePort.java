package com.pinpop.extractionjob.application.port.out;

import java.time.Instant;
import java.util.UUID;
import com.pinpop.extractionjob.domain.ExtractionCompletion;

/** Invoked inside the fenced completion transaction; the adapter owns one savepoint. */
public interface ExtractionAutoSavePort {
    Result save(Command command);
    record Command(UUID owner,UUID dataEpoch,UUID jobId,long resultRevision,String resultDigest,Instant expiresAt,UUID operationKey,long deadlineNanos) {
        @Override public String toString(){return "ExtractionAutoSave[redacted]";}
    }
    record Result(ExtractionCompletion completion,String selectionDigest) { }
    static ExtractionAutoSavePort unavailable(){return command->{throw new IllegalStateException("automatic save unavailable");};}
}
