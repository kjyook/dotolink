package com.pinpop.providerconcurrency.application.port.in;

import java.util.Objects;

public record RequestAdmissionCommand(
        ProviderRoute route,
        long deadlineNanos,
        CancellationSignal cancellation,
        CallBudgetPolicy callBudgetPolicy,
        SourceAcquisitionPolicy sourceAcquisitionPolicy,
        long waitDeadlineNanos) {

    public enum CallBudgetPolicy { LEGACY, MAP_FIRST_DESCRIPTION_V1, NAVER_DIRECT_ENRICHMENT_V1, NAVER_SOURCE_RECOVERY_V1 }
    public enum SourceAcquisitionPolicy { APIFY_ONLY, NAVER_SOURCE_DIRECT_FIRST, YOUTUBE_ASK }

    /** Existing callers retain one total budget for admission and the request lifetime. */
    public RequestAdmissionCommand(ProviderRoute route, long deadlineNanos, CancellationSignal cancellation,
            CallBudgetPolicy callBudgetPolicy, SourceAcquisitionPolicy sourceAcquisitionPolicy) {
        this(route,deadlineNanos,cancellation,callBudgetPolicy,sourceAcquisitionPolicy,deadlineNanos);
    }

    /** Shared reliable callers bound the queue without shortening a granted request lease. */
    public RequestAdmissionCommand(ProviderRoute route, long deadlineNanos, CancellationSignal cancellation,
            CallBudgetPolicy callBudgetPolicy, long waitDeadlineNanos) {
        this(route,deadlineNanos,cancellation,callBudgetPolicy,SourceAcquisitionPolicy.APIFY_ONLY,waitDeadlineNanos);
    }

    public RequestAdmissionCommand(ProviderRoute route, long deadlineNanos, CancellationSignal cancellation) {
        this(route, deadlineNanos, cancellation, CallBudgetPolicy.LEGACY);
    }

    public RequestAdmissionCommand(ProviderRoute route, long deadlineNanos, CancellationSignal cancellation,
            CallBudgetPolicy callBudgetPolicy) {
        this(route, deadlineNanos, cancellation, callBudgetPolicy, SourceAcquisitionPolicy.APIFY_ONLY);
    }

    public RequestAdmissionCommand {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(cancellation, "cancellation");
        Objects.requireNonNull(callBudgetPolicy, "callBudgetPolicy");
        Objects.requireNonNull(sourceAcquisitionPolicy, "sourceAcquisitionPolicy");
        if (waitDeadlineNanos > deadlineNanos) throw new IllegalArgumentException("admission wait exceeds request lifetime");
        if (callBudgetPolicy == CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1 && route != ProviderRoute.PLACE_RESOLUTION)
            throw new IllegalArgumentException("source recovery budget belongs to source resolution only");
        if (callBudgetPolicy != CallBudgetPolicy.LEGACY && callBudgetPolicy != CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1
                && route != ProviderRoute.PLACE_ENRICHMENT)
            throw new IllegalArgumentException("description budget belongs to the enrichment route only");
        if (sourceAcquisitionPolicy != SourceAcquisitionPolicy.APIFY_ONLY && route != ProviderRoute.PLACE_RESOLUTION)
            throw new IllegalArgumentException("direct source admission belongs to Naver source resolution only");
        if (sourceAcquisitionPolicy == SourceAcquisitionPolicy.YOUTUBE_ASK && callBudgetPolicy != CallBudgetPolicy.LEGACY)
            throw new IllegalArgumentException("YouTube permits one normalization exchange");
    }
}
