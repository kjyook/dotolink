package com.pinpop.support.worker;

import com.pinpop.support.application.port.in.SupportDeliveryUseCase;
import java.util.concurrent.atomic.AtomicBoolean;

/** Timer inbound; never retains exception material or identifiers. */
public final class SupportDeliveryRunner implements Runnable {
    private final SupportDeliveryUseCase useCase;
    private final AtomicBoolean active=new AtomicBoolean();
    private volatile long lastSuccess;
    private volatile boolean healthy;
    public SupportDeliveryRunner(SupportDeliveryUseCase useCase) { this.useCase=useCase; }
    public void start() { active.set(true);run(); }
    public void stop() { active.set(false); }
    @Override public void run() {
        if(!active.get()) return;
        try { useCase.tick(active::get);lastSuccess=System.nanoTime();healthy=true; }
        catch(RuntimeException unavailable) { healthy=false; }
    }
    public boolean ready() { return active.get()&&healthy&&System.nanoTime()-lastSuccess<=120_000_000_000L; }
}
