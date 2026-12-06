package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import java.util.Objects;
import java.util.function.Supplier;

/** Closed profile routing; neutral IDs never enter the Kakao identity path. */
public final class ProfiledPlaceEnrichmentConsumer implements ConsumePlaceEnrichmentJobUseCase {
    private final ConsumePlaceEnrichmentJobUseCase legacy;
    private final Supplier<ConsumePlaceEnrichmentJobUseCase> neutral;
    private final Supplier<ConsumePlaceEnrichmentJobUseCase> shared;
    public ProfiledPlaceEnrichmentConsumer(ConsumePlaceEnrichmentJobUseCase legacy,Supplier<ConsumePlaceEnrichmentJobUseCase> neutral) {
        this(legacy,neutral,()->null);
    }
    public ProfiledPlaceEnrichmentConsumer(ConsumePlaceEnrichmentJobUseCase legacy,Supplier<ConsumePlaceEnrichmentJobUseCase> neutral,Supplier<ConsumePlaceEnrichmentJobUseCase> shared) {
        this.legacy=Objects.requireNonNull(legacy);this.neutral=Objects.requireNonNull(neutral);this.shared=Objects.requireNonNull(shared);
    }
    @Override public Consumption consume(Request request) {
        if(SHARED.equals(request.profile())){var target=shared.get();return target==null?Consumption.hold(HoldReason.PROVIDER_NOT_READY):target.consume(request);}
        if(!NEUTRAL.equals(request.profile()))return legacy.consume(request);
        var target=neutral.get();return target==null?Consumption.hold(HoldReason.PROVIDER_NOT_READY):target.consume(request);
    }
    @Override public HoldResolution reconcile(HoldState state) {
        if(SHARED.equals(state.profile())){var target=shared.get();return target==null?HoldResolution.retry(HoldReason.PROVIDER_NOT_READY):target.reconcile(state);}
        if(!NEUTRAL.equals(state.profile()))return legacy.reconcile(state);
        var target=neutral.get();return target==null?HoldResolution.retry(HoldReason.PROVIDER_NOT_READY):target.reconcile(state);
    }
}
