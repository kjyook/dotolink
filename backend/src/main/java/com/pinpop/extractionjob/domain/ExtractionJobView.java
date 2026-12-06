package com.pinpop.extractionjob.domain;

import java.time.Instant;
import java.util.UUID;

/** Exact public extraction-job.v1 projection; API serialization adds only schemaVersion. */
public record ExtractionJobView(
		UUID jobId,
		ExtractionJobStatus status,
		long revision,
		int notificationRevision,
		Instant createdAt,
		Instant processingDeadlineAt,
		Instant expiresAt,
		Instant completedAt,
		ExtractionJobFailureCode failureCode,
		boolean retryable,
		Integer candidateCount,
		boolean dismissed,ExtractionResultProfile resultProfile,UUID dataEpoch,NaverFailureDiagnostic failureDiagnostic) {
    public ExtractionJobView(UUID id,ExtractionJobStatus status,long revision,int notification,Instant created,Instant deadline,Instant expiry,Instant completed,ExtractionJobFailureCode failure,boolean retry,Integer count,boolean dismissed){this(id,status,revision,notification,created,deadline,expiry,completed,failure,retry,count,dismissed,ExtractionResultProfile.LEGACY_V1,null,null);}

}
