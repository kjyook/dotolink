package com.pinpop.opsobservability.application.port.in;

/** Explicit, payload-free boundaries. No framework/SDK object crosses this port. */
public interface RuntimeTelemetry {
    enum Operation { HTTP_REQUEST, ASYNC_ADMISSION, ASYNC_PROCESS, MESSAGING_PUBLISH, PROVIDER_CALL, RESULT_PERSIST }
    record Fields(String operation, String stage, String provider, String group) {
        public static Fields job(String stage) { return new Fields("extraction", stage, null, null); }
    }
    interface Binding extends AutoCloseable { @Override void close(); }
    interface Span extends AutoCloseable {
        String traceparent();
        Binding activate();
        /** Best-effort retention hint; never a business admission or completion. */
        default void retain() { }
        void finish(String outcome, String reason, String method, int status, int retries);
        default void finish(String outcome) { finish(outcome, null, null, 0, 0); }
        @Override default void close() { finish("unknown"); }
    }
    Span begin(Operation operation, Fields fields, String trustedParent, boolean newRoot);
    void completed(Operation operation, Fields fields, String outcome, long elapsedNanos);
    Binding attach(String trustedParent);
    void jobCompleted(Fields fields, String terminalOutcome);
    default void enrichmentDiagnostic(EnrichmentDiagnostic event) { }
    String capture();
    boolean propagationEnabled();
    static RuntimeTelemetry none() {
        return new RuntimeTelemetry() {
            public Span begin(Operation op, Fields fields, String parent, boolean root) { return NO_SPAN; }
            public void completed(Operation op, Fields fields, String outcome, long nanos) { }
            public Binding attach(String parent) { return () -> { }; }
            public void jobCompleted(Fields fields, String outcome) { }
            public String capture() { return null; }
            public boolean propagationEnabled() { return false; }
        };
    }
    Span NO_SPAN = new Span() {
        public String traceparent() { return null; }
        public Binding activate() { return () -> { }; }
        public void finish(String outcome, String reason, String method, int status, int retries) { }
    };
}
