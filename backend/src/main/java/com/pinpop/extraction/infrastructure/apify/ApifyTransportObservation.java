package com.pinpop.extraction.infrastructure.apify;

import java.time.Duration;

/** Request-local, nonblocking numeric capture. No request, response body or throwable is retained. */
public interface ApifyTransportObservation {
    ApifyTransportObservation NONE = new ApifyTransportObservation() { };
    default void invoked() { }
    default void headers(int status) { }
    default void connectTimeout(Duration value) { }
    static ApifyTransportObservation safe(ApifyTransportObservation delegate) {
        if (delegate == null || delegate == NONE) return NONE;
        return new ApifyTransportObservation() {
            @Override public void invoked() { try { delegate.invoked(); } catch (RuntimeException ignored) { } }
            @Override public void headers(int value) { try { delegate.headers(value); } catch (RuntimeException ignored) { } }
            @Override public void connectTimeout(Duration value) { try { delegate.connectTimeout(value); } catch (RuntimeException ignored) { } }
        };
    }
}
