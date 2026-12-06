package com.pinpop.savedplacecard.worker.enrichmentintent;

import com.pinpop.savedplacecard.application.port.in.enrichmentintent.DrainEnrichmentIntentsUseCase;
import java.util.concurrent.*;

/** Bootstrap-owned DB poller; it never receives provider clients or broker producers. */
public final class EnrichmentIntentPollingTask implements AutoCloseable {
    private final ScheduledExecutorService executor;
    public EnrichmentIntentPollingTask(DrainEnrichmentIntentsUseCase drainer){
        executor=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("saved-place-enrichment-intents").factory());
        executor.scheduleWithFixedDelay(()->{try{drainer.tick();}catch(RuntimeException unavailable){
            org.slf4j.LoggerFactory.getLogger(EnrichmentIntentPollingTask.class).warn("enrichment intent tick unavailable");
        }},5,5,TimeUnit.SECONDS);
    }
    public void close(){executor.shutdownNow();}
}
