package com.pinpop.apifycapacity.bootstrap;

import com.pinpop.apifycapacity.domain.CapacityConfiguration;
import org.springframework.core.env.Environment;

final class CapacityProperties {
    private CapacityProperties() { }
    static CapacityConfiguration from(Environment environment) {
        String flag=environment.getProperty("pinpop.apify-capacity.enabled", "false");
        if (!(flag.equals("true") || flag.equals("false"))) throw new IllegalArgumentException("invalid Apify capacity flag");
        String cap=environment.getProperty("pinpop.apify-capacity.max-runs", "1");
        String generation=environment.getProperty("pinpop.apify-capacity.generation", "1");
        if (!cap.matches("[1-4]") || !generation.matches("[1-9][0-9]{0,17}"))
            throw new IllegalArgumentException("invalid Apify capacity settings");
        return new CapacityConfiguration(flag.equals("true"), environment.getProperty("pinpop.apify-capacity.account-scope", ""),
                Integer.parseInt(cap),Long.parseLong(generation));
    }
}
