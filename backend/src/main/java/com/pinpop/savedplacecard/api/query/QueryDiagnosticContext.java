package com.pinpop.savedplacecard.api.query;

/** API-owned lifecycle frames; no domain/application implementation dependency or raw value output. */
public final class QueryDiagnosticContext {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private QueryDiagnosticContext() { }
    static Scope open(QueryDiagnosticObserver observer) { return new Scope(observer); }
    static final class Scope implements QueryDiagnosticObserver.Scope {
        private final Scope previous;
        private final Thread owner = Thread.currentThread();
        private boolean closed;
        private Scope(QueryDiagnosticObserver observer) {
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
