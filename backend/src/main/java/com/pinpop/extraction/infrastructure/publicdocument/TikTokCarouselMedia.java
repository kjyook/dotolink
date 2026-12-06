package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Omission;
import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Photo;
import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Photos;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Reads each slide from the original direct observation, without refreshing signed URLs. */
final class TikTokCarouselMedia implements AutoCloseable {
    private final InstagramPhotoDownload download;

    TikTokCarouselMedia() {
        this(new InstagramPhotoDownload(TikTokCarouselMedia::allowed));
    }

    TikTokCarouselMedia(InstagramPhotoDownload download) {
        this.download = download;
    }

    static boolean allowed(URI uri) {
        return uri.getRawPath() != null && uri.getRawPath().length() > 1
                && TikTokCaptionFields.cdnUrl(uri.toString()) != null;
    }

    Photos open(List<URI> slides, Duration budget, BooleanSupplier cancelled) {
        var verified = List.copyOf(slides);
        if (verified.size() < 2 || verified.stream().anyMatch(uri -> !allowed(uri))) return null;
        long deadline = System.nanoTime() + budget.toNanos();
        return new Photos() {
            private final AtomicBoolean closed = new AtomicBoolean();
            private int index;

            private boolean stopped() {
                return closed.get() || Thread.currentThread().isInterrupted() || cancelled.getAsBoolean();
            }

            private Duration remaining() {
                return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
            }

            @Override public synchronized Optional<Photo> next() {
                if (index == verified.size() || stopped() || remaining().isZero()) return Optional.empty();
                var uri = verified.get(index++);
                int attempts = 0;
                var result = download.fetch(uri, remaining(), this::stopped);
                if (result.attempted()) attempts++;
                if (result.retrySameUrl() && !stopped() && !remaining().isZero()) {
                    result = download.fetch(uri, remaining(), this::stopped);
                    if (result.attempted()) attempts++;
                }
                if (stopped() || remaining().isZero()) {
                    if (result.bytes() != null) java.util.Arrays.fill(result.bytes(), (byte) 0);
                    return Optional.of(new Photo(index, null, null, stopped() ? Omission.CANCELLED : Omission.DEADLINE, attempts));
                }
                return Optional.of(new Photo(index, result.format(), result.bytes(), result.omission(), attempts));
            }

            @Override public void close() { closed.set(true); }
        };
    }

    @Override public void close() { download.close(); }
}
