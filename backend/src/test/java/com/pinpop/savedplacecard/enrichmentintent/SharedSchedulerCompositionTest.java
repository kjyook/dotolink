package com.pinpop.savedplacecard.enrichmentintent;

import com.pinpop.placeenrichment.application.port.in.scheduling.*;
import com.pinpop.placeenrichment.bootstrap.neutral.NeutralEnrichmentPersistenceConfiguration;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.bootstrap.neutral.AutomaticPlaceSaveWorkerConfiguration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Compose the real common persistence factories with V49's internal Worker save graph. */
class SharedSchedulerCompositionTest {
    @Test void apiAndAutomaticSaveWorkerHaveExactlyOneOfEachPortAndDelegateLegacyCleanup() {
        for (String profile : new String[]{"api", "worker"}) {
            var jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
            var source = mock(javax.sql.DataSource.class);
            new ApplicationContextRunner()
                .withPropertyValues("spring.profiles.active="+profile, "pinpop.extraction-jobs.enabled=true",
                    "pinpop.placeresolution.naver.enabled=true", "pinpop.saved-place-card.enabled=true")
                .withUserConfiguration(NeutralEnrichmentPersistenceConfiguration.ApiComposition.class,
                    NeutralEnrichmentPersistenceConfiguration.WorkerComposition.class, AutomaticPlaceSaveWorkerConfiguration.class)
                .withBean(JdbcClient.class, ()->jdbc)
                .withBean(JdbcTransactionManager.class, ()->new JdbcTransactionManager(source))
                .withBean(com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.class,
                    ()->mock(com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.class))
                .withBean(com.pinpop.recommendation.application.port.in.RecommendationRetentionUseCase.class,
                    ()->mock(com.pinpop.recommendation.application.port.in.RecommendationRetentionUseCase.class))
                .withBean(NeutralPlaceAccessUseCase.class, ()->mock(NeutralPlaceAccessUseCase.class))
                .withBean(NaverCandidateAuthorityUseCase.class, ()->mock(NaverCandidateAuthorityUseCase.class))
                .withBean(ReadNaverExtractionSourceUseCase.class, ()->mock(ReadNaverExtractionSourceUseCase.class))
                .withBean(NaverDurableSourceUseCase.class, ()->mock(NaverDurableSourceUseCase.class))
                .withBean(com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase.class,
                    ()->mock(com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase.class))
                .run(c->{
                    assertThat(c).hasNotFailed().hasSingleBean(ScheduleSharedEnrichmentUseCase.class)
                        .hasSingleBean(TryScheduleSharedEnrichmentUseCase.class)
                        .doesNotHaveBean(SaveNaverMapPlaceUseCase.class).doesNotHaveBean(SaveNaverPlaceBatchUseCase.class)
                        .doesNotHaveBean(NaverSelectionProofUseCase.class)
                        .doesNotHaveBean(com.pinpop.savedplacecard.api.bookmarkimport.NaverBookmarkImportSaveController.class);
                    if(profile.equals("worker")) assertThat(c).hasSingleBean(AutomaticallySaveNaverPlacesUseCase.class);
                    else assertThat(c).doesNotHaveBean(AutomaticallySaveNaverPlacesUseCase.class);
                    var legacy=c.getBean(ScheduleSharedEnrichmentUseCase.class);
                    assertThat(legacy).isNotInstanceOf(TryScheduleSharedEnrichmentUseCase.class);
                    UUID owner=UUID.randomUUID(),card=UUID.randomUUID();
                    assertThatThrownBy(()->legacy.schedule(new ScheduleSharedEnrichmentUseCase.Request(
                        owner,UUID.randomUUID(),card,UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64))))
                        .isInstanceOf(IllegalStateException.class).hasMessage("shared receipt storage unavailable");
                    var statement=mock(JdbcClient.StatementSpec.class,RETURNS_DEEP_STUBS);
                    when(statement.query(Boolean.class).single()).thenReturn(true);
                    doReturn(statement).when(jdbc).sql(anyString());
                    org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
                    try {
                        legacy.removePrivateCardReceipts(owner,card);
                        verify(jdbc).sql(contains("with removed as (delete from pinpop.private_shared_enrichment_receipts"));
                    } finally {
                        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
                    }
                    verifyNoInteractions(source);
                });
        }
    }
}
