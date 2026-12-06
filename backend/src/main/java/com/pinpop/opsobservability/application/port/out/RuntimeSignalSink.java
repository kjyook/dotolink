package com.pinpop.opsobservability.application.port.out;

import java.util.Map;

/** Receives only the reconstructed closed schema, before SDK enqueue. */
public interface RuntimeSignalSink {
    interface Binding extends AutoCloseable { @Override void close(); }
    interface Span {
        String traceparent();
        Binding activate();
        default void retain() { }
        void finish(Map<String, String> fields, int status, int retries);
    }
    Span begin(String name, Map<String, String> fields, String parent, boolean root, long elapsedNanos);
    Binding attach(String parent);
    void jobCompleted(Map<String, String> fields);
    default void enrichmentDiagnostic(String eventCode, Map<String, String> fields, Map<String, Long> numbers,
            String trustedParent, boolean warning) { }
    String capture();
}
