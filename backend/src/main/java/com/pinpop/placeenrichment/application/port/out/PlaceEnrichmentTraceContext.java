package com.pinpop.placeenrichment.application.port.out;

import java.util.function.Supplier;

/** Feature-owned SDK-free boundary; absent binding keeps capture and publication off. */
public interface PlaceEnrichmentTraceContext {
    default Scope persist() { return Scope.NONE; }
    default String capture() { return null; }
    default Scope producer(String originTraceparent) { return Scope.NONE; }

    interface Scope extends AutoCloseable {
        Scope NONE = new Scope() {
            public String traceparent() { return null; }
            public void close() { }
        };
        String traceparent();
        default void written(boolean accepted) { }
        @Override void close();
    }

    static PlaceEnrichmentTraceContext none() { return new PlaceEnrichmentTraceContext() { }; }

    static String capture(PlaceEnrichmentTraceContext context) {
        try { return normalize(context.capture()); }
        catch (RuntimeException ignored) { return null; }
    }

    static Scope producer(PlaceEnrichmentTraceContext context, String origin) {
        return safe(() -> context.producer(normalize(origin)));
    }

    static Scope persist(PlaceEnrichmentTraceContext context) { return safe(context::persist); }

    private static Scope safe(Supplier<Scope> open) {
        Scope scope;
        try { scope = open.get(); }
        catch (RuntimeException ignored) { return Scope.NONE; }
        if (scope == null) return Scope.NONE;
        String carrier;
        try { carrier = normalize(scope.traceparent()); }
        catch (RuntimeException ignored) { close(scope); return Scope.NONE; }
        String normalized = carrier;
        return new Scope() {
            public String traceparent() { return normalized; }
            public void written(boolean accepted) { try { scope.written(accepted); } catch (RuntimeException ignored) { } }
            public void close() { PlaceEnrichmentTraceContext.close(scope); }
        };
    }

    private static void close(Scope scope) {
        try { scope.close(); }
        catch (RuntimeException ignored) { /* Observability never changes a business disposition. */ }
    }

    static String normalize(String value) {
        if (value == null || value.length() != 55 || !value.startsWith("00-")
                || value.charAt(35) != '-' || value.charAt(52) != '-') return null;
        for (int i = 3; i < 55; i++) {
            if (i == 35 || i == 52) continue;
            char c = value.charAt(i);
            if (!(c >= '0' && c <= '9') && !(c >= 'a' && c <= 'f')) return null;
        }
        if (value.substring(3, 35).equals("00000000000000000000000000000000")
                || value.substring(36, 52).equals("0000000000000000")) return null;
        return value;
    }
}
