package com.pinpop.extractionjob.application.service;

import java.util.UUID;
import com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase;
import com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;

/** No result reissue, provider lookup or immutable envelope rewrite. */
public final class ExtractionSourceAuthorityService implements ReadExtractionSourceAuthorityUseCase {
    private final ExtractionJobResultStore store;
    private final CheckExtractionSelectionAuthorityUseCase authority;
    public ExtractionSourceAuthorityService(ExtractionJobResultStore store, CheckExtractionSelectionAuthorityUseCase authority) {
        this.store = store; this.authority = authority;
    }
    @Override public Result read(UUID owner, UUID job, long revision, long remainingMillis) {
        if (remainingMillis <= 0) return new Rejected(Reason.UNAVAILABLE);
        long deadline = System.nanoTime() + remainingMillis * 1_000_000L;
        try {
            var load = store.loadV2(owner, job);
            if (load instanceof ExtractionJobResultStore.Rejected r) return new Rejected(switch (r.reason()) {
                case RESULT_EXPIRED -> Reason.EXPIRED;
                case FEATURE_UNAVAILABLE, INTERNAL_RETRYABLE -> Reason.UNAVAILABLE;
                default -> Reason.INVALID;
            });
            if (!(load instanceof ExtractionJobResultStore.StoredQuality q) || !job.equals(q.jobId())
                    || revision != q.resultRevision() || q.snapshotReference() == null) return new Rejected(Reason.INVALID);
            long budget = (deadline - System.nanoTime()) / 1_000_000L;
            if (budget <= 0) return new Rejected(Reason.UNAVAILABLE);
            if (!authority.permits(owner, job, revision, q.resultDigest(), q.expiresAt().getEpochSecond(), budget))
                return new Rejected(Reason.INVALID);
            var source = q.quality().source(); var preview = source.previewObservation(); var ref = q.snapshotReference();
            return new Resolved(new Source(source.normalizedUrl(), source.platform(), source.resolvedContentType(),
                    preview == null ? null : new Preview(preview.url(), preview.observedAt(), preview.retentionClass())),
                    new SnapshotReference(ref.snapshotId(), ref.sourceContentSha256(), ref.extractionContractSha256(), ref.extractionOutputSha256()),
                    new Binding(job, revision, q.resultDigest(), q.expiresAt().getEpochSecond()),
                    q.quality().selection().places().stream().map(entry -> entry.placeContextId()).toList());
        } catch (RuntimeException unavailable) { return new Rejected(Reason.UNAVAILABLE); }
    }
}
