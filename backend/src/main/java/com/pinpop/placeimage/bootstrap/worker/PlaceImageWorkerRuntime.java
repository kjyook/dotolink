package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.in.*;
import java.util.List;
import java.util.UUID;

/** Optional image resources do not contribute to the text Worker's health or delivery outcome. */
public final class PlaceImageWorkerRuntime implements PlaceImageCollectionUseCase, PlaceImageReadiness, AutoCloseable {
    private final PlaceImageCollectionUseCase collector;
    private final PlaceImageReadiness readiness;
    private final AutoCloseable codec, store;
    private final NeutralImageCollectionAdapter.Resources neutral;
    private volatile boolean closed;
    PlaceImageWorkerRuntime(PlaceImageCollectionUseCase collector, PlaceImageReadiness readiness,
            AutoCloseable codec, AutoCloseable store) {
        this(collector,readiness,codec,store,null);
    }
    PlaceImageWorkerRuntime(PlaceImageCollectionUseCase collector,PlaceImageReadiness readiness,AutoCloseable codec,AutoCloseable store,
            NeutralImageCollectionAdapter.Resources neutral) {
        this.collector=collector;this.readiness=readiness;this.codec=codec;this.store=store;this.neutral=neutral;
    }
    NeutralImageCollectionAdapter.Resources neutralResources(){return closed?null:neutral;}
    static PlaceImageWorkerRuntime disabled() { return new PlaceImageWorkerRuntime(null, () -> false, null, null); }
    @Override public boolean isReady() {
        try { return !closed && collector != null && readiness.isReady(); }
        catch (RuntimeException unavailable) { return false; }
    }
    @Override public PlaceImages.Result collect(UUID place, UUID delivery, List<PlaceImages.Candidate> candidates) {
        try {
            return closed || collector == null ? new PlaceImages.Result(PlaceImages.Status.SKIPPED,0,"DISABLED")
                : collector.collect(place,delivery,candidates);
        } finally { release(candidates); }
    }
    @Override public PlaceImages.Result collect(UUID place, UUID delivery, List<PlaceImages.Candidate> candidates,
            PlaceImages.SelectionSummary selection) {
        try {
            return closed || collector == null ? new PlaceImages.Result(PlaceImages.Status.SKIPPED,0,"DISABLED")
                : collector.collect(place,delivery,candidates,selection);
        } finally { release(candidates); }
    }
    @Override public void recover(UUID place, UUID delivery) {
        if (isReady()) try { collector.recover(place,delivery); } catch (RuntimeException ignored) { }
    }
    private static void release(List<PlaceImages.Candidate> candidates) {
        if (candidates != null) for (var candidate:candidates) if (candidate != null) candidate.release();
    }
    @Override public void close() {
        closed=true;
        for (var resource:new AutoCloseable[]{codec,store}) if (resource!=null) try { resource.close(); } catch (Exception ignored) { }
    }
}
