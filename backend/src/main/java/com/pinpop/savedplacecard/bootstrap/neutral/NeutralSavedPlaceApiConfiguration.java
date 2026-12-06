package com.pinpop.savedplacecard.bootstrap.neutral;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ReadSavedPostHistory;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcSavedPostHistory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import tools.jackson.databind.ObjectMapper;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.savedplacecard.api.NaverMapPlaceSaveController;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.*;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.core.env.Environment;

@ApiRuntime
@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
@Import({com.pinpop.savedplacecard.api.bookmarkimport.NaverBookmarkImportSaveController.class,com.pinpop.savedplacecard.api.enrichmentintent.EnrichmentIntentController.class,NaverMapPlaceSaveController.class,com.pinpop.savedplacecard.api.NaverPlaceBatchController.class,com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController.class,NeutralSavedPlaceApiConfiguration.DeferredComposition.class})
public class NeutralSavedPlaceApiConfiguration {
    static class DeferredComposition implements DeferredImportSelector {public String[] selectImports(AnnotationMetadata metadata){return new String[]{Composition.class.getName()};}}
    @ApiRuntime
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class,NeutralPlaceAccessUseCase.class,NaverSelectionProofUseCase.class,NaverCandidateAuthorityUseCase.class})
    static class Composition {
        @Bean @ConditionalOnBean(com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.class)
        com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase sharedSavedPlaceEnrichment(
                JdbcClient jdbc,JdbcTransactionManager manager,NeutralPlaceAccessUseCase access,
                com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase reader,
                com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase scheduler,ObjectProvider<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> intents){
            return new SharedSavedPlaceEnrichmentService(new TransactionTemplateNeutralPlaceTransactions(manager),
                new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralImageOwnerStore(jdbc),access,reader,scheduler).withEnrichmentIntents(intents::getIfAvailable);
        }
        @Bean SaveNaverMapPlaceUseCase saveNaverMapPlaceUseCase(JdbcClient jdbc,JdbcTransactionManager manager,NaverSelectionProofUseCase proofs,NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,ObjectProvider<RecordMyHomeActivityUseCase> activities,Environment environment,ObjectProvider<ScheduleNeutralEnrichmentUseCase> enrichment,ObjectProvider<com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase> shared,ObjectProvider<com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation> recommendation,ObjectProvider<VerifyNaverBookmarkSaveAuthorizationUseCase> importAuthorization,ObjectProvider<NaverMapPlaceSearchUseCase.BookmarkSaveProof> bookmarkProof,ObjectProvider<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> intents){
            return new SaveNaverMapPlaceService(new TransactionTemplateNeutralPlaceTransactions(manager),new JdbcNeutralPlacePersistenceStore(jdbc),proofs,access,identities,RecordMyHomeActivityUseCase.deferred(() -> activities.getIfAvailable(RecordMyHomeActivityUseCase::disabled)),enrichment.getIfAvailable(ScheduleNeutralEnrichmentUseCase::disabled)).withBookmarkImport(importAuthorization.getIfAvailable(),intents.getIfAvailable()).withBookmarkSaveProof(bookmarkProof.getIfAvailable(() -> proof -> proof)).withWritesEnabled(()->environment.getProperty("pinpop.saved-place-card.enabled",Boolean.class,false)).withSharedEnrichment(shared.getIfAvailable(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase::disabled)).withRecommendation(recommendation.getIfAvailable(com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation::disabled));
        }
        @Bean @ConditionalOnBean({com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.class,NaverDurableSourceUseCase.class,com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase.class})
        SaveNaverPlaceBatchUseCase saveNaverPlaceBatchUseCase(JdbcClient jdbc,JdbcTransactionManager manager,NaverSelectionProofUseCase proofs,NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,
            com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase sources,NaverDurableSourceUseCase durable,com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase authority,ObjectProvider<RecordMyHomeActivityUseCase> activities,Environment environment,ObjectProvider<ScheduleNeutralEnrichmentUseCase> enrichment,ObjectProvider<com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase> shared,ObjectProvider<com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation> recommendation,ObjectProvider<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> intents){
            return new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(manager),new JdbcNeutralPlacePersistenceStore(jdbc),proofs,access,identities,sources,durable,authority,RecordMyHomeActivityUseCase.deferred(() -> activities.getIfAvailable(RecordMyHomeActivityUseCase::disabled)),()->environment.getProperty("pinpop.saved-place-card.enabled",Boolean.class,false),enrichment.getIfAvailable(ScheduleNeutralEnrichmentUseCase::disabled)).withEnrichmentIntents(intents::getIfAvailable).withSharedEnrichment(shared.getIfAvailable(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase::disabled)).withRecommendation(recommendation.getIfAvailable(com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation::disabled));
        }
        @Bean
        @ConditionalOnProperty(name = "pinpop.saved-place-library-ux.enabled", havingValue = "true")
        ReadSavedPostHistory readSavedPostHistory(JdbcClient jdbc, NeutralPlaceAccessUseCase access, ObjectMapper mapper) {
            return new ReadSavedPostHistoryService(new JdbcSavedPostHistory(jdbc, mapper), access);
        }

        @Bean ReadNeutralLibraryUseCase readNeutralLibraryUseCase(JdbcClient jdbc,JdbcTransactionManager manager,NeutralPlaceAccessUseCase access,Environment environment,ObjectProvider<com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase> enrichment,ObjectProvider<com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase> shared){
            return new ReadNeutralLibraryService(new TransactionTemplateNeutralPlaceTransactions(manager),new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(jdbc),
                new NeutralLibraryCursorBridge(()->environment.getProperty("pinpop.saved-place-card-query.cursor.keys"),()->environment.getProperty("pinpop.saved-place-card-query.cursor.active-kid"),java.time.Clock.systemUTC()),access)
                .withReaderEnabled(reader->environment.getProperty(switch(reader){case "LIBRARY_UX"->"pinpop.saved-place-library-ux.enabled";case "CARD_LIST_V2"->"pinpop.saved-place-card-library-v2.enabled";default->"pinpop.saved-place-card-query.enabled";},Boolean.class,false)).withEnrichment(enrichment.getIfAvailable()).withSharedProfiles(()->{
                    var reader=shared.getIfAvailable();
                    if(reader==null)throw new IllegalStateException("shared library unavailable");
                    return reader.libraryProfileRevisions();
                }).withSharedReadLease(()->{var reader=shared.getIfAvailable();if(reader==null)throw new IllegalStateException("shared library unavailable");return reader.beginRead();});
        }
        @Bean com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase neutralVisitAccessUseCase(JdbcClient jdbc,NeutralPlaceAccessUseCase access){return new NeutralVisitAccessService(new JdbcNeutralPlacePersistenceStore(jdbc),access);}
        @Bean NeutralCourseProjectionSupport neutralCourseProjectionSupport(NeutralPlaceAccessUseCase access,JdbcClient jdbc){return new NeutralCourseProjectionSupport(access,new JdbcNeutralPlacePersistenceStore(jdbc));}
        @Bean ReadNeutralMapUseCase readNeutralMapUseCase(JdbcClient jdbc,JdbcTransactionManager manager,NeutralPlaceAccessUseCase access,Environment environment){return new ReadNeutralMapService(new TransactionTemplateNeutralPlaceTransactions(manager),new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(jdbc),new NeutralMapCursorBridge(()->environment.getProperty("pinpop.saved-place-card-query.cursor.keys"),()->environment.getProperty("pinpop.saved-place-card-query.cursor.active-kid"),java.time.Clock.systemUTC()),access);}
        @Bean NeutralLibraryCardUseCase neutralLibraryCardUseCase(JdbcClient jdbc,JdbcTransactionManager manager,ReadNeutralSavedPlaceUseCase reader,Environment environment){return new NeutralLibraryCardService(new TransactionTemplateNeutralPlaceTransactions(manager),new JdbcNeutralPlacePersistenceStore(jdbc),reader,new com.pinpop.savedplacecard.infrastructure.libraryux.JdbcSavedPlaceLibraryRepository(jdbc),()->environment.getProperty("pinpop.saved-place-library-ux.enabled",Boolean.class,false));}
        @Bean ReadNeutralSavedPlaceUseCase readNeutralSavedPlaceUseCase(JdbcClient jdbc,JdbcTransactionManager manager,NeutralPlaceAccessUseCase access,
                ObjectProvider<com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase> enrichment,ObjectProvider<com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase> shared){return new ReadNeutralSavedPlaceService(new TransactionTemplateNeutralPlaceTransactions(manager),new JdbcNeutralPlacePersistenceStore(jdbc),access).withEnrichment(enrichment.getIfAvailable()).withSharedEnrichment(shared.getIfAvailable(),new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralImageOwnerStore(jdbc));}
    }
}
