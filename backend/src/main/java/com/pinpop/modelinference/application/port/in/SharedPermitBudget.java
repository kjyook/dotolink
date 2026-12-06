package com.pinpop.modelinference.application.port.in;

import java.util.Objects;

/** Opt-in split budget for one shared-enrichment call. These callbacks are authority, not telemetry. */
public record SharedPermitBudget(long stageDeadlineNanos, Runnable beforeDispatch, Runnable permitWaitTimedOut) {
    public SharedPermitBudget {
        Objects.requireNonNull(beforeDispatch);Objects.requireNonNull(permitWaitTimedOut);
    }
    public void authorizeDispatch(){
        try{beforeDispatch.run();}
        catch(RuntimeException denied){throw new DispatchDenied(denied);}
    }
    /** Crosses transport failure mapping without turning a failed transaction into a provider result. */
    public static final class DispatchDenied extends RuntimeException {
        public DispatchDenied(RuntimeException cause){super("MODEL_DISPATCH_DENIED",cause,false,false);}
        public RuntimeException rejection(){return (RuntimeException)getCause();}
    }
}
