package com.pinpop.placeimage.bootstrap.worker;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import com.pinpop.placeimage.application.port.out.ScopedImageFetch;
import com.pinpop.placeimage.infrastructure.storage.*;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
@WorkerRuntime
public class SharedImageWorkerConfiguration {
    @Bean(destroyMethod="close") SharedImageWorker sharedImageWorker(Environment environment,org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> metrics,
            com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity imageCapacity){
        var store=com.pinpop.placeimage.bootstrap.SharedImageStorageFactory.create(environment,SharedImageWorkloadCredentials.Role.WORKER_WRITE);
        ProcessImageCodec codec=null;
        if(store!=null && environment.getProperty("pinpop.place-images.collection-enabled",Boolean.class,false))
            try{codec=new ProcessImageCodec(new ImageProcessCapacityBridge(imageCapacity)).withTimingObserver((queued,processing)->{var registry=metrics.getIfAvailable();if(registry!=null){registry.timer("pinpop.shared.images.codec.queue").record(queued);if(processing!=null)registry.timer("pinpop.shared.images.codec.processing").record(processing);}});}catch(RuntimeException|LinkageError unavailable){/* Cleanup remains available independently of collection. */}
        return new SharedImageWorker(store,codec);
    }
    public static final class SharedImageWorker implements SharedPlaceImageWorkerUseCase,AutoCloseable {
        private final com.pinpop.placeimage.application.port.out.SharedImageObjectStore store;private final ProcessImageCodec codec;
        SharedImageWorker(com.pinpop.placeimage.application.port.out.SharedImageObjectStore store,ProcessImageCodec codec){this.store=store;this.codec=codec;}
        public boolean cleanupReady(){return store!=null&&store.ready();}
        public boolean ready(){return codec!=null&&store!=null&&store.ready();}
        public Encoded process(java.net.URI source,java.time.Duration remaining){
            if(!ready())throw new IllegalStateException("shared image collection unavailable");
            var encoded=codec.fetchAndEncodeNaverDirect(source,remaining);return new Encoded(encoded.bytes(),encoded.width(),encoded.height());
        }
        public Encoded processReliable(java.net.URI source,java.time.Duration remaining){
            return processReliable(source,remaining,()->{});
        }
        @Override public Encoded processReliable(java.net.URI source,java.time.Duration remaining,Runnable beforeStart){
            if(!ready())throw new Failure(FailureReason.STORAGE,0);
            try{var encoded=codec.fetchAndEncodeShared(source,remaining,beforeStart);return new Encoded(encoded.bytes(),encoded.width(),encoded.height(),encoded.sourceShortSide());}
            catch(com.pinpop.placeimage.application.port.out.ImageFailure failure){throw new Failure(FailureReason.valueOf(failure.reason().name()),failure.retryAfterSeconds());}
        }
        @Override public String scopedHostToken(java.net.URI source) {
            return ScopedImageFetch.hostToken(source);
        }
        @Override public Encoded processScoped(java.net.URI source, java.time.Duration remaining, java.util.Map<String, Long> hostWaits) {
            return processScoped(source,remaining,hostWaits,()->{});
        }
        @Override public Encoded processScoped(java.net.URI source, java.time.Duration remaining, java.util.Map<String, Long> hostWaits, Runnable beforeStart) {
            if (!ready()) throw new Failure(FailureReason.STORAGE, 0);
            try {
                var encoded = codec.fetchAndEncodeScoped(source, remaining, hostWaits, beforeStart);
                return new Encoded(encoded.bytes(), encoded.width(), encoded.height(), encoded.sourceShortSide());
            } catch (com.pinpop.placeimage.application.port.out.ImageFailure failure) {
                var outcome = failure.outcome();
                var result = outcome == null ? null : new ScopedOutcome(
                    outcome.status(), RetryAfterKind.valueOf(outcome.retryAfter().kind().name()),
                    outcome.retryAfter().kind() == ScopedImageFetch.RetryKind.NONE ? 0 : outcome.retryAfter().waitSeconds(),
                    outcome.hostToken(), outcome.requests(), outcome.deferred());
                throw new Failure(FailureReason.valueOf(failure.reason().name()), failure.retryAfterSeconds(), result);
            }
        }
        public String put(java.util.UUID id,byte[] bytes,java.time.Duration remaining){if(!ready())throw new IllegalStateException("shared image collection unavailable");return store.put(id,bytes,remaining);}
        public boolean delete(java.util.UUID id,java.time.Duration remaining){return store!=null&&store.ready()&&store.deleteAllVersions(id,remaining);}
        public void close(){if(codec!=null)codec.close();if(store!=null)store.close();}
    }
}
