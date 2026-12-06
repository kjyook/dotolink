package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import org.junit.jupiter.api.Test;

class QualityPlaceCandidateResolutionServiceTest {
    @Test
    void disabledAndUnreadyQualityUseFrozenProviderFreePreflight() {
        for (boolean featureEnabled : List.of(false, true)) {
            var pipeline = mock(PlaceCandidateResolutionService.class);
            when(pipeline.sourceFeatureEnabled()).thenReturn(true);
            when(pipeline.sourceRuntimeReady()).thenReturn(true);
            var enabled = new AtomicBoolean(featureEnabled);
            var ready = new AtomicBoolean(false);
            when(pipeline.resolveSource(any(), any())).thenAnswer(invocation -> {
                var mode = (PlaceCandidateResolutionService.SourceResolutionMode<?>) invocation.getArgument(1);
                enabled.set(true);
                ready.set(true);
                assertThat(mode.enabled()).isEqualTo(featureEnabled);
                if (featureEnabled) assertThat(mode.ready()).isFalse();
                return new ResolveQualityPlaceCandidatesUseCase.Rejected(ResolvePlaceCandidatesResult.InputFailure.INVALID_URL);
            });
            var service = service(pipeline, enabled, ready);
            assertThat(service.preflightUnavailable(UUID.randomUUID(), command())).containsInstanceOf(
                    ResolveQualityPlaceCandidatesUseCase.Rejected.class);
        }
    }

    @Test
    void readyQualityLeavesNormalPaidPathToController() {
        var pipeline = mock(PlaceCandidateResolutionService.class);
        when(pipeline.sourceFeatureEnabled()).thenReturn(true);
        when(pipeline.sourceRuntimeReady()).thenReturn(true);
        var service = service(pipeline, new AtomicBoolean(true), new AtomicBoolean(true));
        assertThat(service.preflightUnavailable(UUID.randomUUID(), command())).isEmpty();
        org.mockito.Mockito.verify(pipeline).sourceFeatureEnabled();
        org.mockito.Mockito.verify(pipeline).sourceRuntimeReady();
        org.mockito.Mockito.verify(pipeline, org.mockito.Mockito.never()).resolveSource(any(), any());
    }

    @Test
    void disabledOrUnreadySourceCacheAlsoStopsBeforePaidAdmission() {
        for (boolean sourceFeatureEnabled : List.of(false, true)) {
            var pipeline = mock(PlaceCandidateResolutionService.class);
            when(pipeline.sourceFeatureEnabled()).thenReturn(sourceFeatureEnabled);
            when(pipeline.sourceRuntimeReady()).thenReturn(false);
            when(pipeline.resolveSource(any(), any())).thenAnswer(invocation -> {
                var mode = (PlaceCandidateResolutionService.SourceResolutionMode<?>) invocation.getArgument(1);
                assertThat(mode.enabled()).isEqualTo(sourceFeatureEnabled);
                if (sourceFeatureEnabled) assertThat(mode.ready()).isFalse();
                return new ResolveQualityPlaceCandidatesUseCase.Rejected(ResolvePlaceCandidatesResult.InputFailure.INVALID_URL);
            });
            var service = service(pipeline, new AtomicBoolean(true), new AtomicBoolean(true));
            assertThat(service.preflightUnavailable(UUID.randomUUID(), command())).isPresent();
        }
    }

    private static QualityPlaceCandidateResolutionService service(PlaceCandidateResolutionService pipeline,
            AtomicBoolean enabled, AtomicBoolean ready) {
        return new QualityPlaceCandidateResolutionService(pipeline, mock(SourceContextExtraction.class),
                new SourceContextProfileV3().extraction(), caption -> null,
                enabled::get, ready::get, () -> null, Clock.systemUTC());
    }

    private static ResolvePlaceCandidatesCommand command() {
        return new ResolvePlaceCandidatesCommand("quality-preflight", "https://www.instagram.com/p/abcde/",
                () -> false, Duration.ofSeconds(3));
    }
}
