package com.pinpop.support.worker;

import com.pinpop.support.application.port.in.SupportMaintenanceUseCase;
import java.util.concurrent.atomic.AtomicLong;

/** Scheduler inbound only. Failure retains no exception, identifiers or request material. */
public final class SupportMaintenanceRunner implements Runnable {
    private final SupportMaintenanceUseCase useCase;private final AtomicLong lastSuccess=new AtomicLong();
    private volatile boolean healthy;
    public SupportMaintenanceRunner(SupportMaintenanceUseCase useCase) { this.useCase=useCase; }
    public void initialSweep() { useCase.sweep();healthy=true;lastSuccess.set(System.nanoTime()); }
    @Override public void run() { try { initialSweep(); } catch(RuntimeException f) { healthy=false; } }
    public boolean ready() { return healthy&&System.nanoTime()-lastSuccess.get()<=300_000_000_000L; }
}
