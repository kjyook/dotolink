package com.pinpop.placeresolution.bootstrap;

import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.placeresolution.api.PlaceCandidateResolutionController;
import com.pinpop.placeresolution.api.PlaceCandidateResolutionV2Controller;
import com.pinpop.placeresolution.api.PlaceResolutionHttpRequestContextFactory;
import com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader;
import com.pinpop.placeresolution.api.PlaceResolutionRequestDecoder;
import com.pinpop.placeresolution.application.port.in.ValidatePlaceResolutionUrlUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.context.annotation.Bean;
import java.time.Clock;
import java.time.Duration;
import java.security.SecureRandom;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofKeyring;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.springframework.context.annotation.Import;

/** Servlet-only place-resolution inbound adapters. */
@ApiRuntime
@Import({ PlaceCandidateResolutionController.class, PlaceCandidateResolutionV2Controller.class,
		PlaceResolutionRequestBodyReader.class,
		PlaceResolutionRequestDecoder.class,
        com.pinpop.placeresolution.api.ManualPlaceSearchController.class,
        com.pinpop.placeresolution.api.MapPlaceSearchController.class,
        com.pinpop.placeresolution.api.PlaceAddressSearchController.class,
        com.pinpop.placeresolution.api.PlaceCandidateQualityController.class,
        com.pinpop.placeresolution.api.PlaceSelectionProofController.class })
public class PlaceResolutionApiBootstrapConfiguration {
    @Bean
    PlaceResolutionHttpRequestContextFactory placeResolutionHttpRequestContextFactory(
            org.springframework.core.env.Environment environment) {
        String value = environment.getProperty("PINPOP_PLACE_RESOLUTION_HTTP_DEADLINE_SECONDS");
        Duration budget = switch (value == null ? "120" : value) {
            case "110" -> Duration.ofSeconds(110);
            case "120" -> Duration.ofSeconds(120);
            default -> throw new IllegalArgumentException(
                    "PINPOP_PLACE_RESOLUTION_HTTP_DEADLINE_SECONDS must be exactly 110 or 120");
        };
        return new PlaceResolutionHttpRequestContextFactory(budget);
    }

    @Bean
    com.pinpop.placeresolution.api.MapPlaceSearchOwnerResolver mapPlaceSearchOwnerResolver(){
        return auth->auth!=null && auth.getPrincipal() instanceof com.pinpop.auth.application.port.in.session.RequestPrincipal principal?principal.userId():null;
    }
    @Bean
    com.pinpop.placeresolution.application.service.proof.MapPlaceSelectionProofService mapPlaceSelectionProofService(PlaceResolutionProperties properties){
        var keys=properties.getSaveProof();return new com.pinpop.placeresolution.application.service.proof.MapPlaceSelectionProofService(
            PlaceSaveProofKeyring.parse(keys.getKeys(),keys.getActiveKid()),Clock.systemUTC(),new SecureRandom());
    }
    @Bean
    com.pinpop.placeresolution.application.port.in.MapPlaceSearchUseCase mapPlaceSearchUseCase(
            org.springframework.core.env.Environment environment,PlaceResolutionProperties properties,
            com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission paid,ProviderConcurrencyCoordinator concurrency,
            KakaoLookupDispatcher dispatcher,com.pinpop.placeresolution.application.service.proof.MapPlaceSelectionProofService proofs,
            org.springframework.beans.factory.ObjectProvider<javax.sql.DataSource> dataSources,
            @org.springframework.beans.factory.annotation.Qualifier("postgresqlAuthHealthIndicator")
            org.springframework.beans.factory.ObjectProvider<org.springframework.boot.health.contributor.HealthIndicator> database){
        String flag=environment.getProperty("PINPOP_MAP_PLACE_SEARCH_ENABLED","false");
        if(!flag.equals("true")&&!flag.equals("false"))throw new IllegalArgumentException("map search flag must be exact true or false");
        return new com.pinpop.placeresolution.application.service.MapPlaceSearchService(()->
            "true".equals(environment.getProperty("PINPOP_MAP_PLACE_SEARCH_ENABLED","false")) && properties.getKakao().isEnabled() && properties.isKakaoConfigured()
                && environment.getProperty("pinpop.saved-place-card.enabled",Boolean.class,false)
                && environment.getProperty("pinpop.place-enrichment.scheduling-enabled",Boolean.class,false)
                && mapSearchDatabaseReady(database),paid,concurrency,dispatcher,proofs,()->{
                    var data=dataSources.getIfAvailable();return data==null?null:new com.pinpop.placeresolution.infrastructure.overlay.JdbcMapSavedOverlayStore(data);
                },Clock.systemUTC());
    }
    private static boolean mapSearchDatabaseReady(org.springframework.beans.factory.ObjectProvider<org.springframework.boot.health.contributor.HealthIndicator> database){
        try{var health=database.getIfAvailable();return health!=null&&org.springframework.boot.health.contributor.Status.UP.equals(health.health().getStatus());}
        catch(RuntimeException unavailable){return false;}
    }

    @Bean
    com.pinpop.placeresolution.application.port.in.PlaceSelectionProofAdmission placeSelectionProofAdmission() {
        return new com.pinpop.placeresolution.application.service.BoundedPlaceSelectionProofAdmission();
    }


    @Bean
    com.pinpop.placeresolution.application.service.proof.ManualPlaceSearchProofService manualPlaceSearchProofService(
            PlaceResolutionProperties properties) {
        var config = properties.getSaveProof();
        return new com.pinpop.placeresolution.application.service.proof.ManualPlaceSearchProofService(
                PlaceSaveProofKeyring.parse(config.getKeys(), config.getActiveKid()),
                Clock.systemUTC(), new SecureRandom());
    }

    @Bean
    com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase manualPlaceSearchUseCase(
            PlaceResolutionProperties properties, ProviderConcurrencyCoordinator concurrency,
            KakaoLookupDispatcher dispatcher,
            com.pinpop.placeresolution.application.service.proof.ManualPlaceSearchProofService proofs,
            com.pinpop.placeresolution.application.port.in.CheckPlaceCandidateRecoveryReadinessUseCase readiness,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.savedplacecard.application.port.in.CheckSavedPlaceRecoveryReadinessUseCase> saves) {
        return new com.pinpop.placeresolution.application.service.ManualPlaceSearchService(
                () -> properties.isManualSearchEnabled() && properties.getKakao().isEnabled()
                        && properties.isKakaoConfigured() && recoverySaveReady(saves) && readiness.ready(), concurrency, dispatcher, proofs, Clock.systemUTC());
    }


    @Bean
    com.pinpop.placeresolution.application.port.in.PlaceAddressSearchUseCase placeAddressSearchUseCase(
            com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase manual,
            ProviderConcurrencyCoordinator concurrency, KakaoLookupDispatcher dispatcher) {
        return new com.pinpop.placeresolution.application.service.PlaceAddressSearchService(
                manual::available, concurrency, dispatcher);
    }

    @Bean
    @org.springframework.context.annotation.Primary
    com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV4Service placeSaveProofV4Service(
            PlaceResolutionProperties properties,
            com.pinpop.placeresolution.application.service.proof.PlaceSaveProofService v1,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Service> v2,
            com.pinpop.placeresolution.application.service.proof.ManualPlaceSearchProofService searches,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolver> references,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase> authority,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.savedplacecard.application.port.in.CheckSavedPlaceRecoveryReadinessUseCase> saves,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase> sourceAuthorities,
            @org.springframework.beans.factory.annotation.Qualifier("manualSourceContextReady") org.springframework.beans.factory.ObjectProvider<java.util.function.BooleanSupplier> manualReady) {
        var config = properties.getSaveProof();
        com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase legacy = v2.getIfAvailable();
        if (legacy == null) legacy = v1;
        return new com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV4Service(
                PlaceSaveProofKeyring.parse(config.getKeys(), config.getActiveKid()), Clock.systemUTC(), new SecureRandom(), legacy, searches,
                (query, budget) -> {
                    var resolver = references.getIfAvailable();
                    return resolver == null ? new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolution.Rejected(
                            com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolution.Reason.UNAVAILABLE)
                            : resolver.resolve(query, budget);
                }, (owner, job, revision, digest, expires, budget) -> {
                    var checker = authority.getIfAvailable();
                    return checker != null && checker.permits(owner, job, revision, digest, expires, budget);
                }).withCompositionReadiness(() -> recoverySaveReady(saves)).withManualSourceAuthority((owner, job, revision, budget) -> {
                    var reader = sourceAuthorities.getIfAvailable();
                    if (reader == null) return new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Rejected(
                            com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Reason.UNAVAILABLE);
                    var result = reader.read(owner, job, revision, budget);
                    if (result instanceof com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Resolved resolved) {
                        var source = resolved.source(); var preview = source.preview(); var ref = resolved.reference(); var binding = resolved.binding();
                        return new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Resolved(
                            new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Source(source.normalizedUrl(), source.platform(), source.resolvedContentType(),
                                preview == null ? null : new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Preview(preview.url(), preview.observedAt(), preview.retentionClass())),
                            new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Reference(ref.snapshotId(), ref.sourceContentSha256(), ref.extractionContractSha256(), ref.extractionOutputSha256()),
                            new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Binding(binding.jobId(), binding.resultRevision(), binding.resultDigest(), binding.resultExpiresAt()), resolved.placeContextIds());
                    }
                    var rejected = (com.pinpop.extractionjob.application.port.in.ReadExtractionSourceAuthorityUseCase.Rejected) result;
                    return new com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Rejected(
                            com.pinpop.placeresolution.application.port.out.contextcache.ManualSourceAuthority.Reason.valueOf(rejected.reason().name()));
                }, () -> { var ready = manualReady.getIfAvailable(); return ready != null && ready.getAsBoolean(); });
    }

    private static boolean recoverySaveReady(org.springframework.beans.factory.ObjectProvider<com.pinpop.savedplacecard.application.port.in.CheckSavedPlaceRecoveryReadinessUseCase> saves) {
        try { var ready = saves.getIfAvailable(); return ready != null && ready.ready(); }
        catch (RuntimeException unavailable) { return false; }
    }

	@Bean
	ValidatePlaceResolutionUrlUseCase validatePlaceResolutionUrl(
			NormalizeInstagramUrlUseCase normalizer) {
		return rawUrl -> switch (normalizer.normalize(rawUrl)) {
			case NormalizeInstagramUrlUseCase.Accepted accepted ->
					new ValidatePlaceResolutionUrlUseCase.Accepted(
							accepted.target().normalizedUrl());
			case NormalizeInstagramUrlUseCase.Rejected rejected ->
					new ValidatePlaceResolutionUrlUseCase.Rejected(
							ValidatePlaceResolutionUrlUseCase.Failure.valueOf(
									rejected.problemCode().name()));
		};
	}
}
