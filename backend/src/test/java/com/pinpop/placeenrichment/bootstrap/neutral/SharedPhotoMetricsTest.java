package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class SharedPhotoMetricsTest {
    @Test void workerDiagnosticsKeepSafeJobHashAndClosedDimensions(){
        var registry=new SimpleMeterRegistry();
        var logger=(ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SharedEnrichmentMetrics.class);
        var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        var previousLevel=logger.getLevel();appender.start();logger.setLevel(ch.qos.logback.classic.Level.WARN);logger.addAppender(appender);
        try{
            var metrics=new SharedEnrichmentMetrics(registry);var id=java.util.UUID.randomUUID();
            var hash=com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext.jobTrace(id);
            metrics.workerDiagnostic(new SharedEnrichmentTelemetry.WorkerDiagnostic(hash,SharedEnrichmentTelemetry.WorkerPhase.CLAIM,
                SharedEnrichmentTelemetry.WorkerEvent.FAILURE,com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.Kind.CONNECTION,"08001"));
            metrics.workerDiagnostic(new SharedEnrichmentTelemetry.WorkerDiagnostic("private-name",SharedEnrichmentTelemetry.WorkerPhase.READINESS,
                SharedEnrichmentTelemetry.WorkerEvent.FAILURE,com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.Kind.INTERNAL,"private-url"));
            assertThat(appender.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).toList()).anySatisfy(line->assertThat(line).contains(hash,"phase=CLAIM","sql_state=08001"));
            assertThat(appender.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).toList()).allSatisfy(line->assertThat(line).doesNotContain(id.toString(),"private-name","private-url"));
            for(var meter:registry.getMeters())if(meter.getId().getName().equals("pinpop.shared.enrichment.worker.events"))
                for(var tag:meter.getId().getTags())assertThat(tag.getKey()).isIn("phase","outcome","cause");
            assertThat(appender.list).hasSize(2).allSatisfy(event->{
                assertThat(event.getLevel()).isEqualTo(ch.qos.logback.classic.Level.WARN);
                assertThat(event.getThrowableProxy()).isNull();
            });
        }finally{logger.detachAppender(appender);logger.setLevel(previousLevel);appender.stop();registry.close();}
    }
    @Test void invalidPolicySnapshotCannotBecomePermissionDenial(){
        var env=new org.springframework.mock.env.MockEnvironment();env.setActiveProfiles("worker");
        var state=org.mockito.Mockito.mock(com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState.class);
        org.mockito.Mockito.when(state.current()).thenThrow(new IllegalArgumentException("PRIVATE_INVALID_POLICY"));
        var config=new SharedEnrichmentSettings(env,state);
        for(Runnable read:java.util.List.<Runnable>of(()->config.policy(),()->config.policyApplied(),()->config.inputRevokedBefore()))
            assertThatThrownBy(read::run).isInstanceOfSatisfying(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.class,
                failure->assertThat(failure.kind()).isEqualTo(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT));
    }
    @Test void exportsOnlyClosedPhotoLabelsAndBoundsRetryAfter(){
        var registry=new SimpleMeterRegistry();try{
            var metrics=new SharedEnrichmentMetrics(registry);
            for(var reason:SharedEnrichmentTelemetry.ImageReason.values())metrics.imageFailure(reason,1000000);
            for(var event:SharedEnrichmentTelemetry.ImageEvent.values())metrics.imageEvent(event,1);
            assertThat(registry.get("pinpop.shared.enrichment.image.retry.after.seconds").summary().max()).isEqualTo(60);
            for(var meter:registry.getMeters())for(var tag:meter.getId().getTags()){
                switch(tag.getKey()){
                    case "reason" -> assertThatCode(()->SharedEnrichmentTelemetry.ImageReason.valueOf(tag.getValue())).doesNotThrowAnyException();
                    case "event" -> assertThatCode(()->SharedEnrichmentTelemetry.ImageEvent.valueOf(tag.getValue())).doesNotThrowAnyException();
                    case "origin" -> assertThat(tag.getValue()).isIn("USER","OPERATOR");
                    case "state" -> assertThat(tag.getValue()).isIn("READY","RUNNING");
                    default -> fail("unregistered tag");
                }
            }
        }finally{registry.close();}
    }

    @Test void scopedMetricsKeepDistinctFailureAndSkipLabelsAndIsolateObserverErrors() {
        var registry = new SimpleMeterRegistry();
        try {
            var metrics = new SharedEnrichmentMetrics(registry);
            metrics.scopedImageFailure(Source.NAVER, false, 403, FailureReason.ACCESS_DENIED);
            metrics.scopedImageFailure(Source.TAVILY, true, null, FailureReason.HOST_DEFERRED);
            metrics.scopedImageFailure(SharedEnrichmentTelemetry.PhotoPolicy.V3,Source.NAVER,true,429,FailureReason.RATE_LIMITED);
            assertThat(registry.get("pinpop.shared.enrichment.image.scoped.failures")
                .tags("policy","v3","source","NAVER","phase","recovery","status","429","reason","RATE_LIMITED")
                .counter().count()).isEqualTo(1);
            assertThat(registry.get("pinpop.shared.enrichment.image.scoped.failures")
                .tags("policy", "v2", "source", "NAVER", "phase", "first", "status", "403", "reason", "ACCESS_DENIED")
                .counter().count()).isEqualTo(1);
            assertThat(registry.get("pinpop.shared.enrichment.image.scoped.failures")
                .tags("policy", "v2", "source", "TAVILY", "phase", "recovery", "status", "none", "reason", "HOST_DEFERRED")
                .counter().count()).isEqualTo(1);
        } finally {
            registry.close();
        }
        var hostile = SharedEnrichmentTelemetry.safe(new SharedEnrichmentTelemetry() {
            @Override public void scopedImageFailure(Source source, boolean recovery, Integer status, FailureReason reason) {
                throw new IllegalStateException("private_url_and_host_sentinel");
            }
        });
        assertThatCode(() -> hostile.scopedImageFailure(Source.NAVER, false, 429, FailureReason.RATE_LIMITED))
            .doesNotThrowAnyException();
    }
}
