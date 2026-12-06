package com.pinpop.extractionjob.application.service;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.GeminiDispatch;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.PipelineTiming;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.placeresolution.application.port.in.SourcePipelineObserver;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One Worker attempt only; no provider decisions, global correlation or private payload. */
final class ExtractionPipelineTiming implements SourcePipelineObserver {
    private final UUID jobId,attemptId;
    private final ExtractionResultProfile profile;
    private final long origin;
    private final LongSupplier nanoTime;
    private final ExtractionJobObservation sink;
    private final EnumMap<Stage,Long> starts=new EnumMap<>(Stage.class);
    private final EnumSet<Stage> stages=EnumSet.noneOf(Stage.class);
    private final EnumSet<CacheDecision> cacheDecisions=EnumSet.noneOf(CacheDecision.class);
    private final boolean[] dispatches=new boolean[3];
    private boolean closed,saturated,knownNotStarted;
    private int emitted;
    private Integer firstOrdinal;
    private Long firstGemini;
    private Disposition disposition=Disposition.NOT_OBSERVED;
    private CacheDecision cacheDecision=CacheDecision.NOT_OBSERVED;

    ExtractionPipelineTiming(UUID jobId,UUID attemptId,ExtractionResultProfile profile,long origin,ExtractionJobObservation sink) {
        this(jobId,attemptId,profile,origin,sink,System::nanoTime);
    }
    ExtractionPipelineTiming(UUID jobId,UUID attemptId,ExtractionResultProfile profile,long origin,
            ExtractionJobObservation sink,LongSupplier nanoTime) {
        this.jobId=java.util.Objects.requireNonNull(jobId);this.attemptId=java.util.Objects.requireNonNull(attemptId);
        this.profile=java.util.Objects.requireNonNull(profile);this.origin=origin;
        this.sink=java.util.Objects.requireNonNull(sink);this.nanoTime=java.util.Objects.requireNonNull(nanoTime);
        stages.add(Stage.PIPELINE_START);
        emit(Stage.PIPELINE_START,0L,null,null,null);
    }
    @Override public synchronized void stage(Stage stage) {
        if(closed||stage==null||stage==Stage.PIPELINE_START||stage==Stage.PRE_MODEL_END
                ||stage==Stage.GEMINI_REQUEST_START||stage==Stage.CACHE_DECISION||!stages.add(stage))return;
        Long now=now();Long duration=null;
        switch(stage) {
            case DIRECT_START,FALLBACK_WAIT_START,APIFY_START -> { if(now!=null)starts.put(stage,now); }
            case DIRECT_END -> duration=between(now,starts.get(Stage.DIRECT_START));
            case FALLBACK_WAIT_END -> duration=between(now,starts.get(Stage.FALLBACK_WAIT_START));
            case APIFY_END -> duration=between(now,starts.get(Stage.APIFY_START));
            default -> { }
        }
        emit(stage,between(now,origin),duration,firstGemini,firstOrdinal);
    }
    @Override public synchronized void cacheDecision(CacheDecision decision) {
        if(closed||decision==null||!cacheDecisions.add(decision))return;
        cacheDecision=decision;
        if(firstOrdinal==null) {
            if(decision==CacheDecision.COALESCED_REUSE) {disposition=Disposition.COALESCED_REUSE;knownNotStarted=true;}
            else if(decision==CacheDecision.HIT&&disposition!=Disposition.COALESCED_REUSE) {disposition=Disposition.CACHE_HIT;knownNotStarted=true;}
        }
        emit(Stage.CACHE_DECISION,between(now(),origin),null,firstGemini,firstOrdinal);
    }
    @Override public synchronized void geminiRequestStarted(int ordinal) {
        if(closed||ordinal<1||ordinal>2||dispatches[ordinal])return;
        dispatches[ordinal]=true;
        Long elapsed=between(now(),origin);
        if(firstOrdinal==null) {firstOrdinal=ordinal;firstGemini=elapsed;}
        disposition=Disposition.DISPATCHED;knownNotStarted=false;
        emit(Stage.GEMINI_REQUEST_START,elapsed,null,elapsed,ordinal);
    }
    @Override public synchronized void noDispatch(Disposition value) {
        if(closed||firstOrdinal!=null||value==null||value==Disposition.DISPATCHED)return;
        disposition=value;knownNotStarted=value!=Disposition.NOT_OBSERVED;
    }
    synchronized void finish(BooleanSupplier cancelled) {
        if(closed)return;
        try {if(firstOrdinal==null&&cancelled.getAsBoolean()) {disposition=Disposition.CANCELLED;knownNotStarted=true;}}
        catch(RuntimeException ignored) { /* Missing cancellation observation is not a provider decision. */ }
        closed=true;
        emit(Stage.PRE_MODEL_END,between(now(),origin),null,firstGemini,firstOrdinal);
    }
    private Long now() {try{return nanoTime.getAsLong();}catch(RuntimeException unavailable){return null;}}
    private Long between(Long end,Long start) {
        if(end==null||start==null)return null;
        long nanos=end-start;
        if(nanos<0)return null;
        long millis=nanos/1_000_000L;
        if(millis>PipelineTiming.MAX_MILLIS) {saturated=true;return PipelineTiming.MAX_MILLIS;}
        return millis;
    }
    private void emit(Stage stage,Long elapsed,Long duration,Long gemini,Integer ordinal) {
        // Reserve the last event for a truthful terminal summary, even under duplicate callbacks.
        if(emitted>=(stage==Stage.PRE_MODEL_END?16:15))return;
        emitted++;
        try {
            sink.pipelineTiming(new PipelineTiming(jobId,attemptId,profile,ExtractionJobObservation.TimingStage.valueOf(stage.name()),
                    ExtractionJobObservation.TimingCacheDecision.valueOf(cacheDecision.name()),elapsed,duration,gemini,ordinal,
                    firstOrdinal!=null?GeminiDispatch.DISPATCHED:knownNotStarted?GeminiDispatch.NOT_STARTED:GeminiDispatch.NOT_OBSERVED,
                    ExtractionJobObservation.TimingDisposition.valueOf(disposition.name()),saturated));
        } catch(RuntimeException ignored) { /* Logging cannot change calls, outcomes, or cleanup. */ }
    }
}
