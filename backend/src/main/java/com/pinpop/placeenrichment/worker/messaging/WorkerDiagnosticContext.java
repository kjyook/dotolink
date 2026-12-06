package com.pinpop.placeenrichment.worker.messaging;

/** Inbound-owned lifecycle frames; bootstrap translates meaningful boundary reports. */
public final class WorkerDiagnosticContext {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private WorkerDiagnosticContext() { }
    static Scope open(WorkerDiagnosticObserver observer) { return new Scope(observer); }
    static final class Scope implements WorkerDiagnosticObserver.Scope {
        private final Scope previous;
        private final Thread owner = Thread.currentThread();
        private boolean closed;
        private Scope(WorkerDiagnosticObserver observer) {
            this.previous = CURRENT.get(); CURRENT.set(this);
        }
        boolean closeCurrent() {
            if (closed || owner != Thread.currentThread() || CURRENT.get() != this) return false;
            closed = true;
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
            return true;
        }
        public void close() { closeCurrent(); }
    }








}
