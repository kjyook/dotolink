package com.pinpop.savedplacecard.bootstrap.persistence;

import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistencePort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardCommittedReplayPort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.infrastructure.persistence.HmacSavedPlaceCardV3ReplayVerifier;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardCommittedReplayAdapter;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSavedPlaceCardPersistenceAdapter;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.core.env.Environment;

/** Explicit composition seam for the later capability-gated API work item. */
@ConditionalOnBean({
		JdbcClient.class,
		JdbcTransactionManager.class,
		VerifyPlaceSaveProofUseCase.class
})
public class SavedPlaceCardPersistenceBootstrapConfiguration {

	@Bean
	SavedPlaceCardPersistencePort savedPlaceCardPersistencePort(JdbcClient jdbcClient,
            ObjectProvider<com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase> activities) {
		return new JdbcSavedPlaceCardPersistenceAdapter(jdbcClient, () -> activities.getIfAvailable() != null);
	}

	@Bean
	SavedPlaceCardCommittedReplayPort savedPlaceCardCommittedReplayPort(JdbcClient jdbcClient) {
		return new JdbcSavedPlaceCardCommittedReplayAdapter(jdbcClient);
	}

	@Bean
	SavedPlaceCardV3ReplayVerifierPort savedPlaceCardV3ReplayVerifierPort(
			Environment environment) {
		String encoded = environment.getProperty("EXTRACTION_JOBS_DIGEST_KEYRING", "");
		if (!encoded.isEmpty()) return new HmacSavedPlaceCardV3ReplayVerifier(encoded);
		return new SavedPlaceCardV3ReplayVerifierPort() {
			@Override public Binding bind(Input input) {
				throw new IllegalStateException("v3 committed replay is unavailable");
			}
			@Override public boolean matches(String keyId, byte[] expected,
					Input input) {
				return false;
			}
		};
	}

    @Bean
    com.pinpop.savedplacecard.application.port.in.CheckSavedPlaceRecoveryReadinessUseCase savedPlaceRecoveryReadiness(
            SavedPlaceCardV3ReplayVerifierPort replay,
            @org.springframework.beans.factory.annotation.Qualifier("postgresqlAuthHealthIndicator")
            ObjectProvider<org.springframework.boot.health.contributor.HealthIndicator> database) {
        return () -> {
            if (!replay.available()) return false;
            try {
                var health = database.getIfAvailable();
                return health != null && org.springframework.boot.health.contributor.Status.UP.equals(health.health().getStatus());
            } catch (RuntimeException unavailable) { return false; }
        };
    }

	@Bean
	SavedPlaceCardVerificationService savedPlaceCardVerificationService(
			VerifyPlaceSaveProofUseCase proofVerifier) {
		return new SavedPlaceCardVerificationService(proofVerifier);
	}

	@Bean
	SavePlaceCardBatchUseCase savePlaceCardBatchUseCase(
			SavedPlaceCardVerificationService verification,
            ObjectProvider<com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase> mapProofs,
            ObjectProvider<com.pinpop.placeresolution.application.port.in.MapPlaceSearchUseCase> mapSearches, JdbcClient jdbc,
            @org.springframework.beans.factory.annotation.Qualifier("postgresqlAuthHealthIndicator") ObjectProvider<org.springframework.boot.health.contributor.HealthIndicator> database,
			SavedPlaceCardPersistencePort persistence,
			SavedPlaceCardCommittedReplayPort committedReplay,
			SavedPlaceCardV3ReplayVerifierPort replayVerifier,
			JdbcTransactionManager transactionManager,
			ObjectProvider<SchedulePlaceEnrichmentUseCase> enrichmentScheduling,
            ObjectProvider<com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase> selectionAuthority,
            ObjectProvider<com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase> activities,
			Environment environment) {
		return new TransactionalSavedPlaceCardBatchUseCase(
				verification, persistence, new TransactionTemplate(transactionManager),
				enrichmentScheduling.getIfAvailable(() -> ignored ->
						SchedulePlaceEnrichmentUseCase.ScheduleResult.none()),
				committedReplay, replayVerifier,
				() -> exactFlag(environment,
						"pinpop.extraction-jobs.retention-authorized")).withMapSupport(mapProofs.getIfAvailable(), () -> mapReadReady(database),
                    () -> mapReadReady(database) && exactFlag(environment,"PINPOP_MAP_PLACE_SEARCH_ENABLED")
                        && mapSearches.getIfAvailable()!=null && mapSearches.getIfAvailable().available()
                        && enrichmentScheduling.getIfAvailable()!=null
                        && new com.pinpop.savedplacecard.bootstrap.database.visitv2.MapPlaceVisitCatalogReadiness(jdbc).isReady())
                .withLegacyProviderWrites(() -> legacyProviderWrites(environment))
                .withSelectionAuthority(selectionAuthority.getIfAvailable())
                .withMyHomeActivities(lazyActivities(activities), owner -> { if (activities.getIfAvailable() != null) ((JdbcSavedPlaceCardPersistenceAdapter) persistence).prepareMyHomeSourceOwner(owner); });
	}

    @Bean
    com.pinpop.savedplacecard.application.port.in.SaveMixedPlaceCardBatchUseCase saveMixedPlaceCardBatchUseCase(
            SavedPlaceCardVerificationService verification, SavedPlaceCardPersistencePort persistence,
            SavedPlaceCardCommittedReplayPort replay, SavedPlaceCardV3ReplayVerifierPort verifier,
            JdbcTransactionManager manager, JdbcClient jdbc,
            ObjectProvider<SchedulePlaceEnrichmentUseCase> enrichment,
            ObjectProvider<com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase> authority,
            ObjectProvider<com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase> activities,
            Environment environment) {
        return new TransactionalMixedPlaceCardBatchUseCase(verification, persistence, replay, verifier,
                new TransactionTemplate(manager), () -> exactFlag(environment, "PINPOP_USER_CONFIRMED_PLACE_SAVE_ENABLED")
                    && new com.pinpop.savedplacecard.bootstrap.database.SavedPlaceRecoveryCatalogReadiness(jdbc).privateReady(),
                () -> exactFlag(environment, "pinpop.extraction-jobs.retention-authorized"), authority.getIfAvailable(),
                enrichment.getIfAvailable(() -> ignored -> SchedulePlaceEnrichmentUseCase.ScheduleResult.none()))
                .withLegacyProviderWrites(() -> legacyProviderWrites(environment))
                .withSourceInformationSelection(() -> exactFlag(environment, "PINPOP_SAVED_PLACE_SOURCE_INFORMATION_SELECTION_ENABLED")
                    && new com.pinpop.savedplacecard.bootstrap.database.SavedPlaceRecoveryCatalogReadiness(jdbc).selectionReady())
                .withMyHomeActivities(lazyActivities(activities), owner -> { if (activities.getIfAvailable() != null) ((JdbcSavedPlaceCardPersistenceAdapter) persistence).prepareMyHomeSourceOwner(owner); });
    }
    static boolean legacyProviderWrites(Environment environment) {
        return java.util.Set.of("LEGACY_V1","QUALITY_V2").contains(environment.getProperty("PINPOP_PLACE_PROFILE","LEGACY_V1"));
    }
    private static com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase lazyActivities(
            ObjectProvider<com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase> provider) {
        return new com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase() {
            @Override public void prepareOwner(java.util.UUID owner) { provider.getIfAvailable(com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase::disabled).prepareOwner(owner); }
            @Override public void record(Activity activity) { provider.getIfAvailable(com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase::disabled).record(activity); }
        };
    }

    @Bean
    com.pinpop.savedplacecard.application.port.in.CompareSourceInformationUseCase compareSourceInformationUseCase(
            SavedPlaceCardVerificationService verification, SavedPlaceCardV3ReplayVerifierPort replay,
            JdbcClient jdbc, JdbcTransactionManager manager, Environment environment,
            ObjectProvider<com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase> authority) {
        return new TransactionalSourceInformationComparisonUseCase(verification,
                new com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository(jdbc),
                new TransactionTemplate(manager),
                () -> exactFlag(environment, "PINPOP_SAVED_PLACE_SOURCE_INFORMATION_SELECTION_ENABLED") && replay.available()
                    && new com.pinpop.savedplacecard.bootstrap.database.SavedPlaceRecoveryCatalogReadiness(jdbc).selectionReady(),
                () -> exactFlag(environment, "pinpop.extraction-jobs.retention-authorized"), authority.getIfAvailable());
    }

    private static boolean mapReadReady(ObjectProvider<org.springframework.boot.health.contributor.HealthIndicator> database){
        try{var health=database.getIfAvailable();return health!=null&&org.springframework.boot.health.contributor.Status.UP.equals(health.health().getStatus());}
        catch(RuntimeException unavailable){return false;}
    }

	private static boolean exactFlag(Environment environment, String key) {
		String value = environment.getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(key + " must be exact lowercase true or false");
		}
		return Boolean.parseBoolean(value);
	}
}
