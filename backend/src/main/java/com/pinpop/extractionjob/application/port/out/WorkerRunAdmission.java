package com.pinpop.extractionjob.application.port.out;

/** Process-local delivery drain boundary; does not prove remote termination. */
public interface WorkerRunAdmission {
    Run register();

    interface Run extends AutoCloseable {
        /** Linearizes claim entry against shutdown; the DB call must happen outside this method. */
        boolean enterClaim();
        boolean cancelled();
        @Override void close();
    }

    static WorkerRunAdmission unrestricted() {
        return () -> new Run() {
            public boolean enterClaim() { return true; }
            public boolean cancelled() { return false; }
            public void close() { }
        };
    }
}
