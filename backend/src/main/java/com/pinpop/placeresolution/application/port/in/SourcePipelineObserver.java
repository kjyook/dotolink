package com.pinpop.placeresolution.application.port.in;

/** Request-local timing only; caller data and provider payloads never enter this boundary. */
public interface SourcePipelineObserver {
    enum Stage { PIPELINE_START, DIRECT_START, DIRECT_END, FALLBACK_WAIT_START, FALLBACK_WAIT_END,
        APIFY_START, APIFY_END, CACHE_DECISION, GEMINI_REQUEST_START, PRE_MODEL_END }
    enum CacheDecision { HIT, MISS, COALESCED_REUSE, NOT_OBSERVED }
    enum Disposition { DISPATCHED, CACHE_HIT, COALESCED_REUSE, SOURCE_FAILED, CANCELLED,
        PRE_DISPATCH_REJECTED, NOT_OBSERVED }
    default void stage(Stage stage) { }
    default void cacheDecision(CacheDecision decision) { }
    default void geminiRequestStarted(int ordinal) { }
    default void noDispatch(Disposition disposition) { }
    SourcePipelineObserver NONE = new SourcePipelineObserver() { };
    static void stage(SourcePipelineObserver observer, Stage stage) {
        try { observer.stage(stage); } catch (RuntimeException ignored) { }
    }
    static void cache(SourcePipelineObserver observer, CacheDecision decision) {
        try { observer.cacheDecision(decision); } catch (RuntimeException ignored) { }
    }
    static void dispatched(SourcePipelineObserver observer, int ordinal) {
        try { observer.geminiRequestStarted(ordinal); } catch (RuntimeException ignored) { }
    }
    static void noDispatch(SourcePipelineObserver observer, Disposition disposition) {
        try { observer.noDispatch(disposition); } catch (RuntimeException ignored) { }
    }
}
