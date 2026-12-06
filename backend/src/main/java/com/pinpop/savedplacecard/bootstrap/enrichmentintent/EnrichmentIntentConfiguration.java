package com.pinpop.savedplacecard.bootstrap.enrichmentintent;

import com.pinpop.runtime.bootstrap.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService;
import com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkRightsUseCase;
import com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkDirectSaveUseCase;
import com.pinpop.savedplacecard.application.service.bookmarkimport.SaveNaverBookmarkDirectRowService;
import com.pinpop.savedplacecard.application.service.bookmarkimport.SaveNaverBookmarkImportBatchService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcBookmarkDirectSaveStore;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.*;
import java.util.function.Supplier;

public final class EnrichmentIntentConfiguration {
    private EnrichmentIntentConfiguration() { }
    @ApiRuntime @Import(Deferred.class)
    public static class ApiEntry { }
    @WorkerRuntime @Import(Deferred.class)
    @ConditionalOnProperty(name="pinpop.saved-place-card.enrichment-intents.drainer-enabled",havingValue="true")
    public static class WorkerEntry { }
    public static class Deferred implements DeferredImportSelector {
        public String[] selectImports(AnnotationMetadata metadata){return new String[]{Api.class.getName(),Worker.class.getName()};}
    }
    @ApiRuntime
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class,NeutralPlaceAccessUseCase.class,TryScheduleSharedEnrichmentUseCase.class,ReadSharedEnrichmentJobOutcomesUseCase.class})
    public static class Api extends Composition {
        @Bean SaveNaverBookmarkImportBatchUseCase saveNaverBookmarkImportBatchUseCase(SaveNaverMapPlaceUseCase saves,
                EnrichmentIntentService intents, EnrichmentIntentMetrics metrics, JdbcClient jdbc, JdbcTransactionManager manager,
                NeutralPlaceAccessUseCase access, ObjectProvider<NaverBookmarkRightsUseCase> rightsProvider,
                ObjectProvider<VerifyNaverBookmarkDirectSaveUseCase> proofProvider,
                Environment environment) {
            var rights = rightsProvider.getIfAvailable();
            var proofs = proofProvider.getIfAvailable();
            if (rights == null || proofs == null) return new SaveNaverBookmarkImportBatchService(saves, intents, System::nanoTime, metrics);
            var direct = new SaveNaverBookmarkDirectRowService(
                    environment.getProperty("pinpop.naver-bookmark-import.policy-revision", ""),
                    () -> environment.getProperty("pinpop.naver-bookmark-import.enabled", Boolean.class, false),
                    new TransactionTemplateNeutralPlaceTransactions(manager), new JdbcBookmarkDirectSaveStore(jdbc, access, rights),
                    access, proofs, rights::ready);
            return new SaveNaverBookmarkImportBatchService(saves, intents, System::nanoTime, metrics, direct);
        }
    }
    @WorkerRuntime
    @ConditionalOnProperty(name="pinpop.saved-place-card.enrichment-intents.drainer-enabled",havingValue="true")
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class,NeutralPlaceAccessUseCase.class,TryScheduleSharedEnrichmentUseCase.class,ReadSharedEnrichmentJobOutcomesUseCase.class})
    public static class Worker extends Composition {
        @Bean(destroyMethod="close")
        @ConditionalOnBean(com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace.class)
        AutoCloseable bookmarkLocalVerificationPollingTask(
                JdbcClient jdbc, JdbcTransactionManager manager, NeutralPlaceAccessUseCase access, EnrichmentIntentService intents,
                com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace lookup,
                ObjectProvider<com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation> budget,
                ObjectProvider<io.micrometer.core.instrument.MeterRegistry> metrics) {
            return new com.pinpop.savedplacecard.worker.bookmarkimport.BookmarkLocalVerificationWorker(
                    new com.pinpop.savedplacecard.infrastructure.neutral.JdbcBookmarkLocalVerification(jdbc, access),
                    new TransactionTemplateNeutralPlaceTransactions(manager), lookup, budget::getIfAvailable, intents, metrics.getIfAvailable()).start();
        }
        @Bean(destroyMethod="close") com.pinpop.savedplacecard.worker.enrichmentintent.EnrichmentIntentPollingTask enrichmentIntentPollingTask(EnrichmentIntentService service){
            return new com.pinpop.savedplacecard.worker.enrichmentintent.EnrichmentIntentPollingTask(service);
        }
    }
    public abstract static class Composition {
        @Bean EnrichmentIntentMetrics enrichmentIntentMetrics(org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries){
            return new EnrichmentIntentMetrics(registries.getIfAvailable());
        }
        @Bean EnrichmentIntentService enrichmentIntentService(JdbcClient jdbc,JdbcTransactionManager manager,NeutralPlaceAccessUseCase access,
                TryScheduleSharedEnrichmentUseCase scheduler,ReadSharedEnrichmentJobOutcomesUseCase outcomes,Environment environment,EnrichmentIntentMetrics metrics){
            NeutralPlaceTransactions transactions=new NeutralPlaceTransactions(){
                public <T>T read(long deadline,Supplier<T> action){return execute(deadline,action,true);}
                public <T>T write(long deadline,Supplier<T> action){return execute(deadline,action,false);}
                private <T>T execute(long deadline,Supplier<T> action,boolean read){
                    long millis=Math.min(2000,(deadline-System.nanoTime())/1_000_000L);if(millis<=0){metrics.databaseDeadline();throw new IllegalStateException("intent deadline");}
                    var tx=new TransactionTemplate(manager);tx.setTimeout((int)((millis+999)/1000));tx.setReadOnly(read);
                    if(read)tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
                    try { return tx.execute(status->{
                        jdbc.sql("SELECT set_config('statement_timeout',:timeout,true),set_config('lock_timeout',:timeout,true)").param("timeout",millis+"ms").query().singleRow();
                        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                            public void beforeCommit(boolean ignored){if(System.nanoTime()>=deadline||Thread.currentThread().isInterrupted()){metrics.databaseDeadline();throw new IllegalStateException("intent deadline");}}
                        });
                        T result=action.get();if(System.nanoTime()>=deadline){metrics.databaseDeadline();throw new IllegalStateException("intent deadline");}return result;
                    }); } catch(RuntimeException failed){metrics.databaseFailure(failed);throw failed;}
                }
            };
            return new EnrichmentIntentService(new JdbcEnrichmentIntentStore(jdbc,()->environment.getProperty("pinpop.placeresolution.naver.enabled",Boolean.class,false)&&scheduler.dispatchReady()),new JdbcNeutralPlacePersistenceStore(jdbc),transactions,access,scheduler,outcomes,
                    ()->environment.getProperty("pinpop.naver-bookmark-import.enabled",Boolean.class,false),
                    ()->environment.getProperty("pinpop.saved-place-card.enrichment-intents.query-enabled",Boolean.class,false),
                    ()->environment.getProperty("pinpop.saved-place-card.enrichment-intents.drainer-enabled",Boolean.class,false),
                    System::nanoTime,()->ThreadLocalRandom.current().nextDouble(),metrics)
                    .withDeferredProduction(()->environment.getProperty("pinpop.shared-place-enrichment.deferred-v2-enabled",Boolean.class,false))
                    .withSharedRetry(() -> environment.getProperty("pinpop.shared-place-enrichment.enabled", Boolean.class, false)
                            && environment.getProperty("pinpop.saved-place-card.enrichment-intents.query-enabled", Boolean.class, false));
        }
    }
}
