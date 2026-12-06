package com.pinpop.extractionjob;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand.StageObserver.Stage;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService;
import com.pinpop.placeresolution.application.service.PlaceResolutionRuntimePolicy;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Issuer;
import com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SourceContextCacheObservationTest {
    @ParameterizedTest
    @EnumSource(SourceContextCacheResult.Reason.class)
    void failedLookupIsNeitherHitNorMissAndDoesNotStartInference(SourceContextCacheResult.Reason reason) {
        var fixture = new Fixture(new SourceContextCacheResult.Failed(reason));

        var response = fixture.resolve();

        assertThat(response.status()).isEqualTo(PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED);
        assertThat(response.contextExtraction().status()).isEqualTo(
                reason == SourceContextCacheResult.Reason.INTEGRITY_FAILURE
                        ? PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_INTEGRITY_FAILED
                        : PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_UNAVAILABLE);
        assertThat(fixture.cacheStages()).isEmpty();
        fixture.assertLookupWithoutInference();
    }

    @ParameterizedTest
    @EnumSource(value = SourceContextCacheResult.Origin.class, names = {"MISS_WON", "MISS_LOST"})
    void invalidFoundOriginIsNotReportedAsAHit(SourceContextCacheResult.Origin origin) {
        var fixture = new Fixture(new SourceContextCacheResult.Found(record(), origin));

        var response = fixture.resolve();

        assertThat(response.contextExtraction().status()).isEqualTo(
                PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_INTEGRITY_FAILED);
        assertThat(fixture.cacheStages()).isEmpty();
        fixture.assertLookupWithoutInference();
    }

    @Test
    void validatedHitIsCountedOnceAndStillBypassesInference() {
        var fixture = new Fixture(new SourceContextCacheResult.Found(
                record(), SourceContextCacheResult.Origin.HIT));

        var response = fixture.resolve();

        assertThat(response.status()).isEqualTo(PlaceCandidateResolutionResponseV3.ResolutionStatus.NO_CANDIDATE);
        assertThat(response.contextExtraction().origin()).isEqualTo(
                PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE);
        assertThat(fixture.cacheStages()).containsExactly(Stage.CACHE_HIT);
        fixture.assertLookupWithoutInference();
    }

    @Test
    void genuineMissIsCountedOnceEvenWhenModelReadinessStopsInference() {
        var fixture = new Fixture(new SourceContextCacheResult.NotFound());
        when(fixture.model.check()).thenReturn(new ModelInferenceReadiness.NotReady(
                ModelInferenceReadiness.NotReady.Reason.DISABLED));

        var response = fixture.resolve();

        assertThat(response.status()).isEqualTo(PlaceCandidateResolutionResponseV3.ResolutionStatus.DISABLED);
        assertThat(fixture.cacheStages()).containsExactly(Stage.CACHE_MISS);
        verify(fixture.cache).find(any(), anyString(), anyLong());
        verify(fixture.model).check();
        verifyNoInteractions(fixture.extraction, fixture.lookup);
    }

    private static final class Fixture {
        private final SourceContextCache cache = mock(SourceContextCache.class);
        private final CheckModelInferenceReadinessUseCase model = mock(CheckModelInferenceReadinessUseCase.class);
        private final SourceContextExtraction extraction = mock(SourceContextExtraction.class);
        private final KakaoLookupDispatcher lookup = mock(KakaoLookupDispatcher.class);
        private final List<Stage> stages = new ArrayList<>();
        private final PlaceCandidateResolutionService service;

        private Fixture(SourceContextCacheResult result) {
            when(cache.find(any(), anyString(), anyLong())).thenReturn(result);
            var authorization = mock(AuthorizeDerivedPersistenceUseCase.class);
            when(authorization.ready()).thenReturn(true);
            when(authorization.authorize(any())).thenReturn(new DerivedPersistenceAuthorization(
                    DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,
                    DerivedPersistenceAuthorization.POLICY_VERSION));
            service = new PlaceCandidateResolutionService(
                    new PlaceResolutionRuntimePolicy(true, true, true, true, true),
                    new NormalizeInstagramUrlService(), model,
                    command -> new OpenCaptionAcquisitionResult.Open(session(command)),
                    mock(CollectionContextExtraction.class), lookup,
                    ProviderConcurrencyTestFixtures.coordinator(), mock(PlaceSaveProofIssuer.class),
                    authorization, () -> true, extraction,
                    ignored -> new SourceContextCacheIdentityUseCase.Identity(new byte[32], new byte[32]),
                    cache, mock(PlaceSaveProofV2Issuer.class));
        }

        private PlaceCandidateResolutionResponseV3 resolve() {
            var result = service.resolveV2(new ResolvePlaceCandidatesCommand(
                    "cache-observation-fixture", "https://www.instagram.com/p/DemoPlace0X/",
                    () -> false, Duration.ofSeconds(120), (stage, nanos) -> stages.add(stage)));
            return ((ResolvePlaceCandidatesV2Result.Resolved) result).response();
        }

        private List<Stage> cacheStages() {
            return stages.stream().filter(stage -> stage == Stage.CACHE_HIT || stage == Stage.CACHE_MISS).toList();
        }

        private void assertLookupWithoutInference() {
            verify(cache).find(any(), anyString(), anyLong());
            verify(model, never()).check();
            verifyNoInteractions(extraction, lookup);
        }
    }

    private static CaptionAcquisitionSession session(OpenCaptionAcquisitionCommand command) {
        var caption = Caption.fromRawText("성수 카페 모음");
        var handoff = new CaptionAcquisitionHandoff(
                new InputDescriptor(PreviewContract.INPUT_PLATFORM,
                        command.target().normalizedUrl(), command.target().inputRouteKind()),
                new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW, PreviewContract.ACCESS_POLICY_VERSION),
                new SourceDocument(command.target().normalizedUrl(), command.target().shortcode(),
                        ResolvedContentType.POST, caption, Coverage.forCaption(caption),
                        new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
                                "apify-instagram-caption-public-derived-cache-v1", "2026-08-09T00:00:00.000Z")),
                new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
                new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()));
        return new CaptionAcquisitionSession() {
            @Override public CaptionAcquisitionHandoff result() { return handoff; }
            @Override public void close() { }
        };
    }

    private static SourceContextCacheRecord record() {
        var snapshot = new SourceContextSnapshot(SourceContextSnapshot.SCHEMA_VERSION,
                new SourceContextSnapshot.Extraction("gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
                        "caption-source-presentation-and-place-context-v2", "1".repeat(64), "2".repeat(64), "place-context-mapper-v2"),
                new SourceContextSnapshot.ContextExtraction(ContextExtractionStatus.NO_CANDIDATE,
                        "NO_SUPPORTED_PLACE", false, List.of(), ContextExtractionCounts.empty()),
                new SourceContextSnapshot.Collection(SourceContextField.absent(),
                        new SourceContextSnapshot.IntegerField(null, null, List.of()),
                        new SourceContextSnapshot.BooleanField(null, null, List.of())),
                new SourceContextSnapshot.SourcePresentation(SourceContextSnapshot.SourcePresentationStatus.AVAILABLE,
                        new SourceContextSnapshot.Title("성수 카페 모음", List.of(new CaptionEvidenceRef(EvidenceChannel.CAPTION, 0, 8))),
                        List.of()), List.of(), List.of());
        return new SourceContextCacheRecord(UUID.randomUUID(), snapshot,
                new SourceContextDigests(new byte[32], new byte[32], new byte[32], "{}"));
    }
}
