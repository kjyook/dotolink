package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extractionjob.domain.ExtractionBacklogPolicy;
import org.springframework.core.env.Environment;

final class ExtractionBacklogConfiguration {
    static ExtractionBacklogPolicy from(Environment environment) {
        String enabled = environment.getProperty("pinpop.extraction-jobs.backlog-enabled", "false");
        String maximum = environment.getProperty("pinpop.extraction-jobs.backlog-cap", "6");
        if (!enabled.matches("true|false") || !maximum.matches("[1-6]"))
            throw new IllegalArgumentException("invalid extraction backlog configuration");
        return new ExtractionBacklogPolicy(Boolean.parseBoolean(enabled), Integer.parseInt(maximum));
    }
    private ExtractionBacklogConfiguration() { }
}
