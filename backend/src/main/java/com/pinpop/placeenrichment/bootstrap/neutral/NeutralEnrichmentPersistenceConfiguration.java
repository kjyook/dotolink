package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeenrichment.bootstrap.outbox.NaverDirectEnrichmentSettings;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Reuses the one runtime pool and manager. Construction performs no capability probe or external I/O. */
public final class NeutralEnrichmentPersistenceConfiguration {
    private NeutralEnrichmentPersistenceConfiguration() { }
    public static class Deferred implements DeferredImportSelector {
        @Override public String[] selectImports(AnnotationMetadata metadata) { return new String[]{ApiComposition.class.getName(),WorkerComposition.class.getName()}; }
    }
    @com.pinpop.runtime.bootstrap.ApiRuntime
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class})
    public static class ApiComposition extends Composition {
        @Bean org.springframework.boot.health.contributor.HealthIndicator sharedEnrichmentQueryHealthIndicator(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration config,JdbcSharedEnrichmentStore store){return ()->{try{return !config.queryEnabled()||!config.readPolicyMismatch()&&store.ready()?org.springframework.boot.health.contributor.Health.up().build():org.springframework.boot.health.contributor.Health.down().build();}catch(RuntimeException unavailable){return org.springframework.boot.health.contributor.Health.down().build();}};}
    }
    @com.pinpop.runtime.bootstrap.WorkerRuntime
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class})
    public static class WorkerComposition extends Composition {
        @Bean(destroyMethod="close") SharedEnrichmentMaintenance sharedEnrichmentMaintenance(JdbcSharedEnrichmentStore store,JdbcClient jdbc,
                NeutralEnrichmentTransactions tx,JdbcTransactionManager manager,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration config,
                com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase recommendations,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase> images,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort> execution,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService> consumers,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry telemetry){
            var cleanupTx=new WorkerSharedEnrichmentTransactions(manager,jdbc,10);
            return new SharedEnrichmentMaintenance(store,new SharedEnrichmentMaintenanceStore(jdbc).withRecommendationSources(recommendations::retainedSources),tx,cleanupTx,config,images::getIfAvailable,()->execution.getIfAvailable()!=null&&execution.getIfAvailable().ready()&&consumers.getIfAvailable()!=null,telemetry,recommendations::cleanup);
        }
    }
    /** Shared bean factories are reachable only through an explicit API or Worker configuration. */
    public abstract static class Composition {
        @Bean com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase scheduleSharedEnrichment(
                com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore store,
                com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration configuration,
                ObjectProvider<com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase> inputs,
                NeutralEnrichmentAdmissionPort quota,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry telemetry) {
            var authority=new com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase() {
                public java.util.Optional<Input> cold(java.util.UUID epoch,java.util.UUID id) {var port=inputs.getIfAvailable();return port==null?java.util.Optional.empty():port.cold(epoch,id);}
                public boolean current(java.util.UUID epoch,Input pin) {var port=inputs.getIfAvailable();return port!=null&&port.current(epoch,pin);}
            };
            var scheduler = new com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService(store,configuration,authority,quota).withTelemetry(telemetry);
            // Expose only the legacy port; deferred admission has its own bean.
            return new com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase() {
                @Override public Receipt schedule(Request request) { return scheduler.schedule(request); }
                @Override public java.util.Optional<Receipt> deferredReceipt(Request request) { return scheduler.deferredReceipt(request); }
                @Override public Receipt recordDeferredAcceptance(Request request) { return scheduler.recordDeferredAcceptance(request); }
                @Override public void removePrivateCardReceipts(java.util.UUID owner, java.util.UUID card) {
                    scheduler.removePrivateCardReceipts(owner, card);
                }
            };
        }

        @Bean com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase readSharedEnrichmentJobOutcomes(JdbcSharedEnrichmentStore store){
            return new com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentJobOutcomesService(store);
        }
        @Bean com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase tryScheduleSharedEnrichment(
                JdbcSharedEnrichmentStore store,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration configuration,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase> inputs,
                NeutralEnrichmentAdmissionPort quota,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry telemetry){
            var authority=new com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase(){
                public java.util.Optional<Input> cold(java.util.UUID epoch,java.util.UUID id){var port=inputs.getIfAvailable();return port==null?java.util.Optional.empty():port.cold(epoch,id);}
                public boolean current(java.util.UUID epoch,Input pin){var port=inputs.getIfAvailable();return port!=null&&port.current(epoch,pin);}
            };
            var service=new com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService(store,configuration,authority,quota).withTelemetry(telemetry);
            // Expose only deferred admission; the legacy port is shared by API and Worker.
            return new com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase(){
                @Override public Result trySchedule(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.Request request){
                    return service.trySchedule(request);
                }
                @Override public boolean dispatchReady(){return service.dispatchReady();}
            };
        }
        @Bean
        com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase sharedRecommendationUseCase(
                JdbcClient jdbc,JdbcSharedEnrichmentStore store,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration config,
                com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase inputs,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase> places,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.recommendation.application.port.in.EmbedRecommendationPlacesUseCase> embeddings,
                com.pinpop.recommendation.application.port.in.RecommendationRetentionUseCase retention,
                com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState policies){
            return new com.pinpop.placeenrichment.application.service.recommendation.SharedRecommendationService(new JdbcSharedRecommendationStore(jdbc,store),store,config,inputs,places.getIfAvailable(),embeddings.getIfAvailable(),retention,policies,java.time.Clock.systemUTC());
        }
        @Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
        com.pinpop.recommendation.application.port.in.RecommendationDecorator sharedRecommendationDecorator(
                com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase source,
                com.pinpop.recommendation.application.port.in.RecommendationSourcePermissions permissions,NeutralEnrichmentTransactions tx){
            return (core,preparation)->new SharedRecommendationApiAdapter(core,preparation,source,permissions,tx);
        }
        @Bean com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry sharedEnrichmentTelemetry(
                org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.opsobservability.application.port.in.RuntimeTelemetry> diagnostics){
            return new SharedEnrichmentMetrics(registries.getIfAvailable(),diagnostics::getIfAvailable);
        }
        @Bean com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState sharedUsePolicyState(JdbcClient jdbc,JdbcTransactionManager manager){return new JdbcSharedUsePolicyState(jdbc,manager);}
        @Bean com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration sharedEnrichmentConfiguration(Environment environment,com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState state) { return new SharedEnrichmentSettings(environment,state); }
        @Bean com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.QueryPolicy sharedQueryInputPolicy(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration config,Environment env,com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState state){return new com.pinpop.placeenrichment.application.service.query.SharedQueryInputPolicy(config,"LOCAL_VOLUME".equals(env.getProperty("PINPOP_SHARED_IMAGE_STORAGE_MODE","")),state);}
        @Bean JdbcSharedEnrichmentStore sharedEnrichmentStore(JdbcClient jdbc,JdbcTransactionManager manager, org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext> traceContexts,
                org.springframework.core.env.Environment environment) {
            return new JdbcSharedEnrichmentStore(jdbc, traceContexts.getIfAvailable(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext::none))
                .withReadDataSource(manager.getDataSource())
                .withProgressiveAdmission(() -> "true".equals(environment.getProperty("pinpop.shared-place-enrichment.progressive-admission-enabled")));
        }
        @Bean NeutralEnrichmentConfigurationPort neutralEnrichmentConfiguration(Environment environment) { return new NaverDirectEnrichmentSettings(environment); }
        @Bean JdbcNeutralEnrichmentRepository neutralEnrichmentRepository(JdbcClient jdbc, org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext> traceContexts) { return new JdbcNeutralEnrichmentRepository(jdbc, traceContexts.getIfAvailable(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext::none)); }
        @Bean NeutralEnrichmentAdmissionPort neutralEnrichmentAdmission(JdbcClient jdbc) { return new JdbcNeutralEnrichmentAdmission(jdbc); }
        @Bean NeutralEnrichmentCatalogReadiness neutralEnrichmentCatalogReadiness(JdbcClient jdbc) { return new NeutralEnrichmentCatalogReadiness(jdbc); }
        @Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
        com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase prepareRecommendationInputUseCase(
                NeutralEnrichmentReadPort store,NeutralEnrichmentJobPort jobs,NeutralEnrichmentConfigurationPort configuration,
                com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase inputs) {
            return new com.pinpop.placeenrichment.application.service.recommendation.PrepareRecommendationInputService(store,inputs,configuration,java.time.Clock.systemUTC()).withJobs(jobs);
        }
        @Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
        com.pinpop.recommendation.application.port.in.RecommendationSourcePermissions recommendationSourcePermissions(
                NeutralEnrichmentConfigurationPort configuration) {
            // Export configured windows, including future ones; eligibility is evaluated at request time.
            return new com.pinpop.recommendation.application.port.in.RecommendationSourcePermissions(configuration.profiles().stream()
                .filter(p->p.permitsRecommendation("description",p.validFrom())||p.permitsRecommendation("keywords",p.validFrom()))
                .map(p->new com.pinpop.recommendation.application.port.in.RecommendationSourcePermissions.Permission(p.source().name(),p.profileId(),p.revisionDigest(),p.validFrom(),
                    p.validUntil().isBefore(p.retentionDeadline())?p.validUntil():p.retentionDeadline())).toList());
        }
        @Bean NeutralEnrichmentTransactions neutralEnrichmentTransactions(JdbcTransactionManager manager,JdbcClient jdbc,Environment environment) {
            if(environment.matchesProfiles("worker"))return new WorkerSharedEnrichmentTransactions(manager,jdbc);
            return new NeutralEnrichmentTransactions() {
                @Override public <T>T read(Supplier<T> work) { return execute(work,true); }
                @Override public <T>T write(Supplier<T> work) { return execute(work,false); }
                private <T>T execute(Supplier<T> work,boolean read) {
                    var tx=new TransactionTemplate(manager); tx.setTimeout(2); tx.setReadOnly(read);
                    if(read)tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
                    return tx.execute(status->work.get());
                }
            };
        }
    }
}
