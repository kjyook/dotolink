package com.pinpop.support.bootstrap;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
/** Shared lite beans are imported explicitly by the API or Worker bootstrap. */
public class SupportConfiguration {
    @Bean SupportSettings supportSettings(Environment environment) { return SupportSettings.from(environment); }
}
