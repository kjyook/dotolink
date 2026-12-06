package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Owner-private result capability; outbound DTOs do not depend on inbound handoff types. */
@FunctionalInterface
public interface ManualSourceAuthority {
    Result read(UUID owner, UUID job, long revision, long remainingMillis);
    sealed interface Result permits Resolved, Rejected { }
    record Resolved(Source source, Reference reference, Binding binding, List<String> placeContextIds) implements Result {
        public Resolved {
            Objects.requireNonNull(source); Objects.requireNonNull(reference); Objects.requireNonNull(binding);
            placeContextIds = List.copyOf(placeContextIds);
        }
        @Override public String toString() { return "ManualSourceAuthority[redacted]"; }
    }
    record Source(String normalizedUrl, String platform, String resolvedContentType, Preview preview) {
        @Override public String toString() { return "Source[redacted]"; }
    }
    record Preview(String url, long observedAt, String retentionClass) {
        @Override public String toString() { return "Preview[redacted]"; }
    }
    record Reference(UUID snapshotId, byte[] sourceContentSha256, byte[] extractionContractSha256, byte[] extractionOutputSha256) {
        public Reference {
            Objects.requireNonNull(snapshotId);
            sourceContentSha256 = digest(sourceContentSha256); extractionContractSha256 = digest(extractionContractSha256);
            extractionOutputSha256 = digest(extractionOutputSha256);
        }
        @Override public byte[] sourceContentSha256() { return sourceContentSha256.clone(); }
        @Override public byte[] extractionContractSha256() { return extractionContractSha256.clone(); }
        @Override public byte[] extractionOutputSha256() { return extractionOutputSha256.clone(); }
        @Override public String toString() { return "Reference[redacted]"; }
    }
    record Binding(UUID jobId, long resultRevision, byte[] resultDigest, long resultExpiresAt) {
        public Binding {
            Objects.requireNonNull(jobId);
            if (resultRevision < 1 || resultRevision > 9_007_199_254_740_991L || resultExpiresAt < 0)
                throw new IllegalArgumentException("invalid result binding");
            resultDigest = digest(resultDigest);
        }
        @Override public byte[] resultDigest() { return resultDigest.clone(); }
        @Override public String toString() { return "Binding[redacted]"; }
    }
    private static byte[] digest(byte[] value) {
        if (value == null || value.length != 32) throw new IllegalArgumentException("invalid digest");
        return value.clone();
    }
    record Rejected(Reason reason) implements Result { }
    enum Reason { INVALID, EXPIRED, UNAVAILABLE }
}
