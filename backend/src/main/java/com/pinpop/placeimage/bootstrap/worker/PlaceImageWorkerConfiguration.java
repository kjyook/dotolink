package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.out.ImageCollectionObserver;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.infrastructure.storage.S3ImageObjectStore;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

@WorkerRuntime
@ConditionalOnProperty(name="pinpop.place-images.collection-enabled",havingValue="true")
public class PlaceImageWorkerConfiguration {
    @Bean(destroyMethod="close")
    @ConditionalOnMissingBean(PlaceImageWorkerRuntime.class)
    PlaceImageWorkerRuntime placeImageWorkerRuntime(Environment env, ObjectProvider<JdbcClient> jdbc,
            ObjectProvider<JdbcTransactionManager> transactions, ObjectProvider<MeterRegistry> registries,
            com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity imageCapacity) {
        String bucket=env.getProperty("pinpop.place-images.bucket","");
        String region=env.getProperty("pinpop.place-images.region","");
        if (!bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") || !region.matches("[a-z]{2}(?:-[a-z]+)+-[0-9]+"))
            return PlaceImageWorkerRuntime.disabled();
        JdbcClient database=jdbc.getIfAvailable(); var manager=transactions.getIfAvailable();
        if (database==null || manager==null) return PlaceImageWorkerRuntime.disabled();
        ProcessImageCodec codec=null; S3Client client=null;
        try {
            codec=new ProcessImageCodec(new ImageProcessCapacityBridge(imageCapacity));
            // Explicit region prevents discovery calls. Credentials are resolved only when a bounded put executes.
            client=S3Client.builder().region(Region.of(region)).overrideConfiguration(c -> c
                .retryPolicy(RetryPolicy.none()).apiCallTimeout(Duration.ofSeconds(5)).apiCallAttemptTimeout(Duration.ofSeconds(5))).build();
            MeterRegistry registry=registries.getIfAvailable();
            ImageCollectionObserver observer=registry==null ? ImageCollectionObserver.noop() : new PlaceImageMetrics(registry);
            return PlaceImageWorkerFactory.create(database,manager,codec,new S3ImageObjectStore(client,bucket),client,observer);
        } catch (RuntimeException | LinkageError unavailable) {
            if (codec!=null) codec.close();
            if (client!=null) try { client.close(); } catch (RuntimeException ignored) { }
            return PlaceImageWorkerRuntime.disabled();
        }
    }
}
