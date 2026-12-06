package com.pinpop.extractionjob.application.port.in;

import java.util.UUID;
import java.util.List;

/** Current owner-private QUALITY_V2 result binding, including an empty automatic inventory. */
@FunctionalInterface
public interface ReadExtractionSourceAuthorityUseCase {
    Result read(UUID ownerId, UUID jobId, long revision, long remainingMillis);
    sealed interface Result permits Resolved, Rejected { }
    record Resolved(Source source, SnapshotReference reference, Binding binding, List<String> placeContextIds) implements Result {
        public Resolved { placeContextIds = List.copyOf(placeContextIds); }
        @Override public String toString() { return "ExtractionSourceAuthority[redacted]"; }
    }
    record Source(String normalizedUrl, String platform, String resolvedContentType, Preview preview) {
        @Override public String toString() { return "Source[redacted]"; }
    }
    record Preview(String url, long observedAt, String retentionClass) {
        @Override public String toString() { return "Preview[redacted]"; }
    }
    record SnapshotReference(UUID snapshotId, byte[] sourceContentSha256, byte[] extractionContractSha256, byte[] extractionOutputSha256) {
        public SnapshotReference { sourceContentSha256 = sourceContentSha256.clone(); extractionContractSha256 = extractionContractSha256.clone(); extractionOutputSha256 = extractionOutputSha256.clone(); }
        @Override public byte[] sourceContentSha256() { return sourceContentSha256.clone(); }
        @Override public byte[] extractionContractSha256() { return extractionContractSha256.clone(); }
        @Override public byte[] extractionOutputSha256() { return extractionOutputSha256.clone(); }
        @Override public String toString() { return "SnapshotReference[redacted]"; }
    }
    record Binding(UUID jobId, long resultRevision, byte[] resultDigest, long resultExpiresAt) {
        public Binding { resultDigest = resultDigest.clone(); }
        @Override public byte[] resultDigest() { return resultDigest.clone(); }
        @Override public String toString() { return "Binding[redacted]"; }
    }
    record Rejected(Reason reason) implements Result { }
    enum Reason { INVALID, EXPIRED, UNAVAILABLE }
}
