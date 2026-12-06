package com.pinpop.extractionjob.bootstrap;

import org.springframework.core.env.Environment;

/** One validated value for listener, factory and consumer channel budget. */
final class ExtractionWorkerParallelism {
    static int consumers(Environment environment) {
        String value = environment.getProperty("pinpop.extraction-jobs.consumers", "1");
        if (!value.matches("[1-4]")) throw new IllegalArgumentException("extraction consumers must be an integer 1..4");
        int consumers = Integer.parseInt(value);
        if (consumers > 1 && (!"provider-scoped".equals(environment.getProperty(
                "pinpop.provider-concurrency.mode", "provider-scoped"))
                || !"true".equals(environment.getProperty("pinpop.apify-capacity.enabled", "false")))) {
            throw new IllegalArgumentException("parallel extraction requires provider-scoped shared capacity");
        }
        return consumers;
    }
    private ExtractionWorkerParallelism() { }
}
