package com.pinpop.opsobservability.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

public interface ProviderPriceLookup {
    boolean valid();
    Set<String> versions();
    Map<String, BigDecimal> estimate(String provider, String operation, String model,
            Map<String, BigDecimal> units, Instant at);
}
