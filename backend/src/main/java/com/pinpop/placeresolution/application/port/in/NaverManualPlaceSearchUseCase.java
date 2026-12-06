package com.pinpop.placeresolution.application.port.in;
import java.util.UUID;
public interface NaverManualPlaceSearchUseCase {
    NaverMapPlaceSearchUseCase.Result search(Command command);
    record SourceContext(UUID jobId, long resultRevision) {
        public SourceContext {
            java.util.Objects.requireNonNull(jobId);
            if (resultRevision < 1 || resultRevision > 9_007_199_254_740_991L)
                throw new IllegalArgumentException("invalid source result revision");
        }
    }
    record Command(UUID owner, String url, String query, boolean addressOnly, long deadlineNanos,
            java.util.function.BooleanSupplier cancelled, SourceContext sourceContext) {
        public Command(UUID owner, String url, String query, boolean addressOnly, long deadlineNanos,
                java.util.function.BooleanSupplier cancelled) {
            this(owner, url, query, addressOnly, deadlineNanos, cancelled, null);
        }
        @Override public String toString(){return "NaverManualSearch[redacted]";}
    }
}
