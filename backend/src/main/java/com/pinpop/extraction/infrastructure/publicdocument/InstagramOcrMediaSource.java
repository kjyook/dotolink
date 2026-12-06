package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition;
import java.net.URI;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Keeps signed media URLs within a single acquisition session. */
public final class InstagramOcrMediaSource implements InstagramOcrMediaAcquisition, AutoCloseable {
    private final Function<PublicDocumentAcquisition.Command, InstagramPublicDocumentAcquisition.MediaDocument> documents;
    private final InstagramPhotoDownload download;

    public InstagramOcrMediaSource(InstagramPublicDocumentAcquisition documents) {
        this(documents::acquirePhotos, new InstagramPhotoDownload());
    }

    InstagramOcrMediaSource(
            Function<PublicDocumentAcquisition.Command, InstagramPublicDocumentAcquisition.MediaDocument> documents,
            InstagramPhotoDownload download) {
        this.documents = Objects.requireNonNull(documents);
        this.download = Objects.requireNonNull(download);
    }

    @Override
    public Source open(PublicDocumentAcquisition.Command command) {
        long deadline = System.nanoTime() + Math.max(0, command.budget().toNanos());
        if (command.cancelled().getAsBoolean() || Thread.currentThread().isInterrupted())
            return unavailable(SourceStatus.CANCELLED);
        var target = command.target();
        var result = documents.apply(new PublicDocumentAcquisition.Command(target, remaining(deadline),
                command.cancelled()));
        if (command.cancelled().getAsBoolean() || Thread.currentThread().isInterrupted())
            return unavailable(SourceStatus.CANCELLED);
        if (result.captionOnly() != null)
            return new Source(SourceStatus.VERIFIED, CaptionState.PRESENT, result.captionOnly(),
                    Coverage.UNAVAILABLE, List.of(), null);
        if (result.post() == null) {
            return unavailable(switch (result.reason()) {
                case INSTAGRAM_AGE_RESTRICTED -> SourceStatus.INSTAGRAM_AGE_RESTRICTED;
                case RESTRICTED, LOGIN_SHELL, RATE_LIMITED -> SourceStatus.ACCESS_BLOCKED;
                case CANCELLED, TERMINATION_UNKNOWN -> SourceStatus.CANCELLED;
                default -> SourceStatus.UNAVAILABLE;
            });
        }
        var post = result.post();
        CaptionState state = !post.explicitCaption() ? CaptionState.UNAVAILABLE
                : post.caption().isEmpty() ? CaptionState.VERIFIED_EMPTY : CaptionState.PRESENT;
        return new Source(SourceStatus.VERIFIED, state, state == CaptionState.PRESENT ? post.caption() : null,
                post.partial() ? Coverage.PARTIAL : Coverage.COMPLETE,
                post.photos().stream().map(InstagramStructuredPhotoParser.Photo::ordinal).toList(),
                new Session(command, target, post, deadline));
    }

    private static Source unavailable(SourceStatus status) {
        return new Source(status, CaptionState.UNAVAILABLE, null, Coverage.UNAVAILABLE, List.of(), null);
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

    private final class Session implements Photos {
        private final PublicDocumentAcquisition.Command command;
        private final NormalizedInstagramUrl target;
        private final InstagramStructuredPhotoParser.Post original;
        private final Iterator<InstagramStructuredPhotoParser.Photo> photos;
        private final long deadline;
        private final AtomicBoolean closed = new AtomicBoolean();
        private boolean refreshUsed;
        private Omission invalidated;
        private InstagramStructuredPhotoParser.Post refreshed;

        Session(PublicDocumentAcquisition.Command command, NormalizedInstagramUrl target, InstagramStructuredPhotoParser.Post original, long deadline) {
            this.command = command;
            this.target = target;
            this.original = original;
            this.photos = original.photos().iterator();
            this.deadline = deadline;
        }

        @Override
        public synchronized Optional<Photo> next() {
            if (closed.get() || !photos.hasNext()) return Optional.empty();
            return Optional.of(download(photos.next()));
        }

        @Override public void close() { closed.set(true); }

        private boolean cancelled() {
            return closed.get() || command.cancelled().getAsBoolean() || Thread.currentThread().isInterrupted();
        }

        private Photo download(InstagramStructuredPhotoParser.Photo photo) {
            URI url = photo.url();
            boolean retriedSameUrl = false;
            boolean usedRefreshedUrl = false;
            for (int attempts = 0; attempts < 3;) {
                if (cancelled()) return omitted(photo, Omission.CANCELLED, attempts);
                if (remaining(deadline).isZero()) return omitted(photo, Omission.DEADLINE, attempts);
                if (invalidated != null) return omitted(photo, invalidated, attempts);

                var result = download.fetch(url, remaining(deadline), this::cancelled);
                attempts += result.attempted() ? 1 : 0;
                if (result.bytes() != null)
                    return new Photo(photo.ordinal(), result.format(), result.bytes(), null, attempts);
                if (attempts == 3 || !result.attempted()) return omitted(photo, result.omission(), attempts);
                if (result.retrySameUrl() && !retriedSameUrl) {
                    retriedSameUrl = true;
                } else if (result.omission() == Omission.URL_EXPIRED && !usedRefreshedUrl) {
                    URI replacement = refresh(photo.childId());
                    if (replacement == null || replacement.toString().equals(url.toString()))
                        return omitted(photo, result.omission(), attempts);
                    url = replacement;
                    usedRefreshedUrl = true;
                } else {
                    return omitted(photo, result.omission(), attempts);
                }
            }
            throw new IllegalStateException("unreachable photo retry state");
        }

        private URI refresh(String childId) {
            if (cancelled() || remaining(deadline).isZero()) return null;
            if (!refreshUsed) {
                refreshUsed = true;
                var result = documents.apply(new PublicDocumentAcquisition.Command(target, remaining(deadline), this::cancelled));
                var reason = result.manifestRejection() == null ? result.reason() : result.manifestRejection();
                switch (reason) {
                    case INSTAGRAM_AGE_RESTRICTED -> invalidated = Omission.INSTAGRAM_AGE_RESTRICTED;
                    case RESTRICTED, LOGIN_SHELL -> invalidated = Omission.ACCESS_BLOCKED;
                    case TARGET_MISMATCH -> invalidated = Omission.TARGET_REJECTED;
                    default -> {
                        if (result.post() != null) {
                            if (original.samePost(result.post())) refreshed = result.post();
                            else invalidated = Omission.TARGET_REJECTED;
                        }
                    }
                }
            }
            if (refreshed == null) return null;
            return refreshed.photos().stream().filter(photo -> photo.childId().equals(childId))
                    .findFirst().map(InstagramStructuredPhotoParser.Photo::url).orElse(null);
        }

        private Photo omitted(InstagramStructuredPhotoParser.Photo photo, Omission reason, int attempts) {
            if (cancelled()) reason = Omission.CANCELLED;
            else if (remaining(deadline).isZero()) reason = Omission.DEADLINE;
            else if (invalidated != null) reason = invalidated;
            return new Photo(photo.ordinal(), null, null, reason, attempts);
        }
    }

    @Override public void close() { download.close(); }
}
