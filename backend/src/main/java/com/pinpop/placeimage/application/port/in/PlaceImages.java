package com.pinpop.placeimage.application.port.in;

import java.net.URI;
import java.time.Instant;
import java.util.*;

/** JDK-only public feature contract. Never serialize a Candidate or keep it after collect returns. */
public final class PlaceImages {
    private PlaceImages() { }
    public enum Path { BODY, PAGE_IMAGES }
    public enum Basis { NONE, BODY, PAGE_IMAGES }
    public record SelectionSummary(Basis basis, int candidateCount, int metadataExcludedCount) {
        public SelectionSummary {
            Objects.requireNonNull(basis);
            if (candidateCount < 0 || candidateCount > 8 || metadataExcludedCount < 0)
                throw new IllegalArgumentException("SELECTION_COUNTS");
        }
    }
    public enum Status { NOT_COLLECTED, READY, EMPTY, FAILED, SKIPPED, PENDING }
    public static final class Candidate {
        private URI image, sourcePage;
        private final Path path;
        private final int ordinal;
        public Candidate(URI image, URI sourcePage, Path path, int ordinal) {
            this.image = Objects.requireNonNull(image); this.sourcePage = Objects.requireNonNull(sourcePage);
            this.path = Objects.requireNonNull(path); if (ordinal < 1 || ordinal > 8) throw new IllegalArgumentException("ordinal"); this.ordinal = ordinal;
        }
        public URI image() { return image; }
        public URI sourcePage() { return sourcePage; }
        public Path path() { return path; }
        public int ordinal() { return ordinal; }
        public void release() { image = null; sourcePage = null; }
        @Override public String toString() { return "PlaceImageCandidate[transient]"; }
    }
    public record Result(Status status, int count, String reason) { }
    public record Asset(UUID id, String objectKey, int order, int width, int height, int bytes, Instant collectedAt) { }
    public record Current(Status status, List<Asset> images) {
        public Current { images = List.copyOf(images); }
    }
}
