package com.pinpop.opsobservability.application.port.in;

import java.math.BigDecimal;
import java.util.Map;

/** Numeric-only observations. No identifiers, provider bodies or credentials cross this boundary. */
public interface ProviderTelemetry {
    void activate(String provider, String operation, String model);
    Call open(String provider, String operation, String model);
    interface Call {
        void dispatched();
        void result(String outcome);
        void usage(Map<String, BigDecimal> units, boolean complete, String state, BigDecimal reportedUsd);
    }
}
