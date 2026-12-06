package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.placeenrichment.application.port.in.photorepair.OperatorPhotoRepairUseCase;
import org.springframework.security.core.context.SecurityContextHolder;
import com.pinpop.placeenrichment.api.OperatorPhotoRepairController;
import com.pinpop.placeenrichment.application.service.photorepair.OperatorPhotoRepair;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcOperatorPhotoRepairStore;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedEnrichmentStore;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleNeutralEnrichmentService;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import java.time.Instant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.*;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
@Import({NeutralEnrichmentPersistenceConfiguration.Deferred.class,NaverDirectEnrichmentApiConfiguration.Deferred.class,OperatorPhotoRepairController.class})
public class NaverDirectEnrichmentApiConfiguration {
    @Bean OperatorPhotoRepairController.Actor photoRepairActor() {
        return () -> {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            return auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof RequestPrincipal principal
                    ? principal.userId() : null;
        };
    }

    public static class Deferred implements DeferredImportSelector {
        @Override public String[] selectImports(AnnotationMetadata metadata) { return new String[]{Composition.class.getName()}; }
    }
    @ApiRuntime
    @ConditionalOnBean(JdbcClient.class)
    public static class Composition {
        @Bean JdbcOperatorPhotoRepairStore operatorPhotoRepairStore(JdbcClient jdbc, JdbcSharedEnrichmentStore store) {
            return new JdbcOperatorPhotoRepairStore(jdbc, store);
        }

        @Bean
        @ConditionalOnProperty(name = {"pinpop.auth.enabled", "pinpop.auth.serving-enabled",
                "pinpop.place-photo-repair-ops.enabled"}, havingValue = "true")
        OperatorPhotoRepairUseCase operatorPhotoRepair(JdbcOperatorPhotoRepairStore receipts, JdbcSharedEnrichmentStore shared,
                SharedEnrichmentConfiguration config, ReadSharedPlaceInputUseCase input, NeutralEnrichmentAdmissionPort quota,
                NeutralEnrichmentTransactions transactions, JdbcTransactionManager manager,
                OperatorAuthority authority, Environment environment) {
            var write = new TransactionTemplate(manager);
            // One request may admit fifty jobs. Leave time for response delivery inside the Web deadline.
            write.setTimeout(6);
            var operations = new NeutralEnrichmentTransactions() {
                @Override public <T> T read(java.util.function.Supplier<T> action) { return transactions.read(action); }
                @Override public <T> T write(java.util.function.Supplier<T> action) { return write.execute(status -> action.get()); }
            };
            return new OperatorPhotoRepair(receipts, shared, config, input, quota, operations, authority,
                    photoOperators(environment.getProperty("pinpop.place-photo-repair-ops.allowed-user-ids", "")));
        }

        static Set<UUID> photoOperators(String value) {
            try {
                return Arrays.stream(value.split(",", -1)).map(String::strip).map(raw -> {
                    UUID id = UUID.fromString(raw);
                    if (!id.toString().equals(raw)) throw new IllegalArgumentException("invalid operator allowlist");
                    return id;
                }).collect(Collectors.toUnmodifiableSet());
            } catch (IllegalArgumentException invalid) {
                return Set.of();
            }
        }

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService operatorPhotoRepairReceiptCleanup(JdbcOperatorPhotoRepairStore receipts,
                NeutralEnrichmentTransactions transactions) {
            var cleanup = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
                    .name("operator-photo-repair-cleanup").daemon().factory());
            cleanup.scheduleWithFixedDelay(() -> {
                try {
                    transactions.write(receipts::deleteExpired);
                } catch (RuntimeException unavailable) {
                    org.slf4j.LoggerFactory.getLogger(NaverDirectEnrichmentApiConfiguration.class)
                            .warn("operator photo repair receipt cleanup unavailable");
                }
            }, 15, 15, TimeUnit.MINUTES);
            return cleanup;
        }

        @Bean com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase readSharedEnrichment(
                com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore store,
                com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentReadStore reads,
                com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration configuration,
                ObjectProvider<com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase> images,
                org.springframework.core.env.Environment environment) {
            return new com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService(store,reads,configuration,
                ()->environment.getProperty("pinpop.place-images.query-enabled",Boolean.class,false)&&images.getIfAvailable()!=null&&images.getIfAvailable().ready());
        }
        @Bean com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase readNeutralEnrichment(
                NeutralEnrichmentConfigurationPort configuration,NeutralEnrichmentCatalogReadiness catalog,
                NeutralEnrichmentReadPort store,ObjectProvider<ReadNeutralEnrichmentInputUseCase> inputs,NeutralEnrichmentTransactions transactions,
                ObjectProvider<com.pinpop.placeimage.application.port.in.ReadNeutralPlaceImagesUseCase> images){
            ReadNeutralEnrichmentInputUseCase authority=new ReadNeutralEnrichmentInputUseCase(){
                public Result read(Request request){var delegate=inputs.getIfAvailable();return delegate==null?new Result(State.CAPABILITY_EXPIRED,null,Instant.now()):delegate.read(request);}
                public java.util.Map<java.util.UUID,Result> readBatch(java.util.UUID owner,java.util.UUID epoch,java.util.Map<java.util.UUID,java.util.UUID> observations){
                    var delegate=inputs.getIfAvailable();return delegate==null?ReadNeutralEnrichmentInputUseCase.super.readBatch(owner,epoch,observations):delegate.readBatch(owner,epoch,observations);
                }
            };
            return new com.pinpop.placeenrichment.application.service.query.ReadNeutralEnrichmentService(configuration,catalog::queryReady,store,authority,transactions,images.getIfAvailable(),java.time.Clock.systemUTC());
        }
        @Bean ScheduleNeutralEnrichmentUseCase scheduleNeutralEnrichmentUseCase(NeutralEnrichmentConfigurationPort configuration,
                ObjectProvider<ReadNeutralEnrichmentInputUseCase> inputs,NeutralEnrichmentJobPort jobs,NeutralEnrichmentSchedulingPort schedules,
                NeutralEnrichmentAdmissionPort quota,NeutralEnrichmentCatalogReadiness readiness) {
            ReadNeutralEnrichmentInputUseCase authority=request->{
                var input=inputs.getIfAvailable();return input==null
                    ?new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.CAPABILITY_EXPIRED,null,Instant.now()) :input.read(request);
            };
            return new ScheduleNeutralEnrichmentService(configuration,authority,jobs,schedules,quota,readiness::isReady,readiness::isCurrentParserReady);
        }
    }
}
