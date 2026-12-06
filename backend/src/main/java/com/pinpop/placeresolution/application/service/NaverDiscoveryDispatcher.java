package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Stage admission and transport share one absolute deadline. Acquiring a permit does not invent dispatch. */
public final class NaverDiscoveryDispatcher {
    private final PlaceDiscovery discovery;
    private final ProviderConcurrencyCoordinator coordinator;
    private final LongSupplier nanoTime;
    public NaverDiscoveryDispatcher(PlaceDiscovery discovery, ProviderConcurrencyCoordinator coordinator) {
        this(discovery,coordinator,System::nanoTime);
    }
    public NaverDiscoveryDispatcher(PlaceDiscovery discovery, ProviderConcurrencyCoordinator coordinator, LongSupplier nanoTime) {
        this.discovery=Objects.requireNonNull(discovery);this.coordinator=Objects.requireNonNull(coordinator);this.nanoTime=Objects.requireNonNull(nanoTime);
    }
    public boolean configured(PlaceDiscovery.Kind kind) {return discovery.configured(kind);}
    public PlaceDiscovery.Result dispatch(AdmissionLease request, PlaceDiscovery.Kind kind, String query, String address,
            long overallDeadline, BooleanSupplier cancelled) {
        return dispatch(request, kind, query, address, overallDeadline, cancelled, null);
    }

    PlaceDiscovery.Result dispatch(AdmissionLease request, PlaceDiscovery.Kind kind, String query, String address,
            long overallDeadline, BooleanSupplier cancelled, BooleanSupplier permitted) {
        long now=nanoTime.getAsLong();
        long deadline=Math.min(overallDeadline,now+kind.budget().toNanos());
        if(cancelled.getAsBoolean()||request.isCancellationRequested()) throw new Rejected(AdmissionOutcome.CANCELLED);
        ProviderStage stage=switch(kind){case NAMED_SEARCH->ProviderStage.NAVER_LOCAL;case ADDRESS_LOCATION->ProviderStage.NAVER_GEOCODE;case ADDRESS_CANDIDATES->ProviderStage.NAVER_SERP_DISCOVERY;};
        var admitted=coordinator.acquireStage(new StageAdmissionCommand(request,stage,deadline,()->cancelled.getAsBoolean()||request.isCancellationRequested()));
        if(admitted instanceof StageAdmissionResult.Rejected denied)throw new Rejected(denied.outcome());
        try(var permit=((StageAdmissionResult.Granted)admitted).lease()) {
            permit.bindExecutionOwner();
            var result=discovery.discover(new PlaceDiscovery.Request(kind,query,address,deadline,nanoTime,
                    ()->cancelled.getAsBoolean()||request.isCancellationRequested()), () -> {
                if (permitted != null) {
                    boolean marked = permitted.getAsBoolean();
                    if (!marked || cancelled.getAsBoolean() || request.isCancellationRequested()) {
                        permit.complete("CANCELLED", "REQUEST_CANCELLED");
                        throw new Rejected(AdmissionOutcome.CANCELLED, marked);
                    }
                    if (deadline - nanoTime.getAsLong() <= 0) {
                        permit.complete("TIMED_OUT", "REQUEST_DEADLINE_EXCEEDED");
                        throw new Rejected(AdmissionOutcome.DEADLINE_EXCEEDED, true);
                    }
                }
                permit.recordDispatch(1);
            });
            permit.complete(result instanceof PlaceDiscovery.Delivered?"SUCCEEDED":result instanceof PlaceDiscovery.Cancelled?"CANCELLED":"FAILED","PROVIDER_TERMINAL");
            return result;
        }
    }
    public static final class Rejected extends RuntimeException {
        private final AdmissionOutcome outcome;
        private final boolean stoppedAfterMark;
        Rejected(AdmissionOutcome outcome) { this(outcome, false); }
        Rejected(AdmissionOutcome outcome, boolean stoppedAfterMark) {
            super("discovery admission rejected");
            this.outcome = outcome;
            this.stoppedAfterMark = stoppedAfterMark;
        }
        public AdmissionOutcome outcome(){return outcome;}
        boolean stoppedAfterMark() { return stoppedAfterMark; }
    }
}
