package com.pinpop.modelinference.application.port.in;

/** Observes the local physical transport invocation, never provider receipt or success. */
@FunctionalInterface
public interface ModelDispatchObserver {
    void started(int ordinal);
    ModelDispatchObserver NONE = ordinal -> { };
    static void started(ModelDispatchObserver observer, int ordinal) {
        try { observer.started(ordinal); } catch (RuntimeException ignored) { }
    }
}
