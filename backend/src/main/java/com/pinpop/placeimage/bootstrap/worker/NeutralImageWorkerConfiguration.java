package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.placeimage.application.port.in.CollectNeutralPlaceImagesUseCase;
import com.pinpop.placeimage.bootstrap.database.*;
import com.pinpop.placeimage.infrastructure.persistence.JdbcNeutralImageRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.*;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Reconciliation exists even when collection is off; no codec or S3 resources are created here. */
@WorkerRuntime
@Import(NeutralImageWorkerConfiguration.Deferred.class)
public class NeutralImageWorkerConfiguration {
    public static class Deferred implements DeferredImportSelector {
        public String[] selectImports(AnnotationMetadata metadata){return new String[]{Composition.class.getName()};}
    }
    @WorkerRuntime
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class})
    public static class Composition {
        @Bean CollectNeutralPlaceImagesUseCase collectNeutralPlaceImages(JdbcClient jdbc,JdbcTransactionManager manager,
                ObjectProvider<PlaceImageWorkerRuntime> runtime,ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registry){
            var readiness=new BoundedImageReadiness(new NeutralImageDatabaseReadiness(jdbc)::isReady,manager);
            return new NeutralImageCollectionAdapter(new JdbcNeutralImageRepository(jdbc,TransactionSynchronizationManager::isActualTransactionActive),
                new NeutralImageTransactions(manager),()->{
                    var value=runtime.getIfAvailable();return value!=null&&readiness.isReady()?value.neutralResources():null;
                },registry.getIfAvailable()==null?com.pinpop.placeimage.application.port.out.NeutralImageObserver.noop():new NeutralImageMetrics(registry.getIfAvailable()));
        }
    }
}
