package com.pinpop.extractionocr.bootstrap;

import com.pinpop.extractionocr.application.port.in.RecognizeImageText;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.bootstrap.WorkerResourceBootstrapConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionOcrConfigurationTest {

    @Test
    void onlyTheWorkerRoleOffersALazyOcrPort() {
        try (var api = context("api");
                var defaultRole = context();
                var combined = context("api", "worker");
                var worker = context("worker")) {
            assertThat(api.getBeanNamesForType(RecognizeImageText.class)).isEmpty();
            assertThat(defaultRole.getBeanNamesForType(RecognizeImageText.class)).isEmpty();
            assertThat(combined.getBeanNamesForType(RecognizeImageText.class)).isEmpty();
            assertThat(worker.getBeanNamesForType(RecognizeImageText.class)).containsExactly("recognizeImageText");
            assertThat(worker.getBeanNamesForType(ImageResourceCapacity.class)).containsExactly("imageResourceCapacity");
            assertThat(worker.getBeanFactory().containsSingleton("cpuImageOcr")).isFalse();
            assertThat(worker.getBean(RecognizeImageText.class)).isNotNull();
        }
    }

    private static AnnotationConfigApplicationContext context(String... profiles) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles(profiles);
        context.register(WorkerResourceBootstrapConfiguration.class, ExtractionOcrConfiguration.class);
        context.refresh();
        return context;
    }
}
