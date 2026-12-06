package com.pinpop.placeresolution.application.port.out.bookmarkimport;

import com.pinpop.placeresolution.domain.bookmarkimport.BookmarkSource;
import com.pinpop.placeresolution.domain.bookmarkimport.BookmarkTarget;

public interface BookmarkAcquisition {
    String shareId(BookmarkTarget target, long deadlineNanos, Runnable beforeDispatch);
    BookmarkSource.Page page(String shareId, int start, int responseLimit, long deadlineNanos, Runnable beforeDispatch);
    enum FailureKind { RETRYABLE, RATE_LIMITED, ACCESS_DENIED, INVALID_SOURCE, MALFORMED_PAGE, TOO_LARGE }
    final class Failed extends RuntimeException {
        private final FailureKind kind;
        private final int retryAfterSeconds;
        public Failed(FailureKind kind) { this(kind, 0); }
        public Failed(FailureKind kind, int retryAfterSeconds) {
            super("bookmark acquisition failed"); this.kind = kind; this.retryAfterSeconds = retryAfterSeconds;
        }
        public FailureKind kind() { return kind; }
        public int retryAfterSeconds() { return retryAfterSeconds; }
    }
}
