package com.pinpop.extraction.application.port.in;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Current, anonymous photo evidence for one job. The caller owns the job's rights and lease fence. */
public interface InstagramOcrMediaUseCase {
    Source open(Command command);

    record Command(NormalizedInstagramUrl target, Duration budget, CancellationSignal cancelled) {
        public Command {
            Objects.requireNonNull(target);
            Objects.requireNonNull(budget);
            Objects.requireNonNull(cancelled);
        }

        @Override public String toString() { return "InstagramOcrMediaCommand[redacted]"; }
    }

    enum CaptionState { PRESENT, VERIFIED_EMPTY, UNAVAILABLE }
    enum Coverage { COMPLETE, PARTIAL, UNAVAILABLE }
    enum SourceStatus { VERIFIED, UNAVAILABLE, ACCESS_BLOCKED, INSTAGRAM_AGE_RESTRICTED, CANCELLED }
    enum Format { JPEG, PNG, WEBP }
    enum Omission {
        CANCELLED, DEADLINE, CAPACITY, ACCESS_BLOCKED, INSTAGRAM_AGE_RESTRICTED, RATE_LIMITED, REDIRECT,
        TARGET_REJECTED, TRANSPORT, TIMEOUT, HTTP_ERROR, URL_EXPIRED, CONTENT_TYPE, SIZE_LIMIT, INVALID_IMAGE
    }

    record Source(SourceStatus status, CaptionState captionState, String caption, Coverage coverage,
                  List<Integer> ordinals, Photos photos) implements AutoCloseable {
        public Source {
            Objects.requireNonNull(status);
            Objects.requireNonNull(captionState);
            Objects.requireNonNull(coverage);
            ordinals = List.copyOf(ordinals);
            if ((captionState == CaptionState.PRESENT) != (caption != null && !caption.isEmpty())
                    || (coverage != Coverage.UNAVAILABLE) != (photos != null)
                    || status != SourceStatus.VERIFIED && (photos != null || captionState != CaptionState.UNAVAILABLE)
                    || status == SourceStatus.VERIFIED && photos == null && captionState != CaptionState.PRESENT) {
                throw new IllegalArgumentException("invalid Instagram media source");
            }
        }

        @Override public void close() { if (photos != null) photos.close(); }
        @Override public String toString() { return "InstagramOcrMediaSource[" + status + "," + coverage + "]"; }
    }

    interface Photos extends AutoCloseable {
        /** Consume one photo at a time and release its bytes before requesting the next. */
        Optional<Photo> next();

        @Override void close();
    }

    record Photo(int ordinal, Format format, byte[] bytes, Omission omission, int attempts) {
        public Photo {
            if (ordinal < 1 || attempts < 0 || attempts > 3 || (bytes == null) != (format == null)
                    || (bytes == null) != (omission != null)) throw new IllegalArgumentException("invalid Instagram photo");
        }

        @Override public String toString() { return "InstagramOcrPhoto[ordinal=" + ordinal + ",omission=" + omission + "]"; }
    }
}
