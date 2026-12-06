package com.pinpop.placeimage.domain;

import java.net.URI;
import java.util.Objects;
import java.util.UUID;

/** Ephemeral successor candidate. Only the safe origin, digest and source-use reference may persist. */
public final class NeutralImageCandidate implements AutoCloseable {
    private URI url;
    private final UUID sourceUseId;
    private final String origin, pageDigest;
    private final int ordinal;
    public NeutralImageCandidate(URI url, UUID sourceUseId, String origin, String pageDigest, int ordinal) {
        this.url = Objects.requireNonNull(url); this.sourceUseId = Objects.requireNonNull(sourceUseId);
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getRawUserInfo() != null
            || origin == null || origin.length() > 253 || !origin.matches("https://[a-z0-9][a-z0-9.-]*")
            || URI.create(origin).getHost() == null || pageDigest == null || !pageDigest.matches("[0-9a-f]{64}")
            || ordinal < 1 || ordinal > 8) throw new IllegalArgumentException("invalid image candidate");
        this.origin = origin; this.pageDigest = pageDigest; this.ordinal = ordinal;
    }
    public URI url() { return url; }
    public UUID sourceUseId() { return sourceUseId; }
    public String origin() { return origin; }
    public String pageDigest() { return pageDigest; }
    public int ordinal() { return ordinal; }
    @Override public void close() { url = null; }
    @Override public String toString() { return "NeutralImageCandidate[" + ordinal + ",<redacted>]"; }
}
