package com.pinpop.extractionjob.infrastructure.observability;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.*;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MicrometerExtractionJobObservationTest {
    @Test void recordsClosedFailureLocationWithoutExceptionMessagesOrIdentifiers() {
        var logger=mock(Logger.class);
        var observation=new MicrometerExtractionJobObservation(new SimpleMeterRegistry(),"worker",logger);
        observation.workerFailure(ExtractionResultProfile.NAVER_V1,WorkerFailure.PREPARATION_EXCEPTION,
                WorkerPhase.DURABLE_PROJECTION,WorkerCause.INVALID_ARGUMENT,new FailureLocation(FailureComponent.NAVER_DURABLE,42));
        var call=mockingDetails(logger).getInvocations().stream().filter(i->i.getMethod().getName().equals("warn")).findFirst().orElseThrow();
        assertThat(call.getArguments()[0].toString()).contains("event=WORKER_FAILURE","component={}","line={}");
        assertThat((Object[])call.getRawArguments()[1]).containsExactly(ExtractionResultProfile.NAVER_V1,WorkerFailure.PREPARATION_EXCEPTION,
                WorkerPhase.DURABLE_PROJECTION,WorkerCause.INVALID_ARGUMENT,FailureComponent.NAVER_DURABLE,42);
    }
    @Test void brokenLogSinkDoesNotSuppressTheExistingFailureObservation() {
        var logger=mock(Logger.class, invocation->{if(invocation.getMethod().getName().equals("warn"))throw new IllegalStateException("private-sentinel");return null;});
        var registry=new SimpleMeterRegistry();
        var observation=new MicrometerExtractionJobObservation(registry,"worker",logger);
        assertThatCode(()->observation.workerFailure(ExtractionResultProfile.NAVER_V1,WorkerFailure.COMPLETION_REJECTED,
                WorkerPhase.RESULT_COMMIT,WorkerCause.STORE_RETURNED_FALSE,FailureLocation.UNKNOWN)).doesNotThrowAnyException();
        assertThat(registry.get("pinpop.extraction.jobs.worker.failure").counter().count()).isEqualTo(1);
    }
    @Test void timingIsAnOrdinaryBoundedLogAndNeverCreatesIdentifierMetricLabels() {
        var logger=mock(Logger.class);var registry=new SimpleMeterRegistry();
        var observation=new MicrometerExtractionJobObservation(registry,"worker",logger);
        var id=java.util.UUID.randomUUID();var attempt=java.util.UUID.randomUUID();
        observation.pipelineTiming(new PipelineTiming(id,attempt,ExtractionResultProfile.NAVER_V1,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingStage.PRE_MODEL_END,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingCacheDecision.HIT,
                9L,null,null,null,GeminiDispatch.NOT_STARTED,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingDisposition.CACHE_HIT,false));
        assertThat(registry.getMeters()).isEmpty();
        var call=mockingDetails(logger).getInvocations().stream().filter(i->i.getMethod().getName().equals("info")).findFirst().orElseThrow();
        String template=call.getRawArguments()[0].toString();Object[] args=(Object[])call.getRawArguments()[1];
        assertThat(template).startsWith("extraction_pipeline_timing ").contains("cache_decision={}","pipeline_to_gemini_ms={}");
        assertThat(args).contains(id,attempt,GeminiDispatch.NOT_STARTED).containsNull();
        assertThat(template.length()+java.util.Arrays.toString(args).length()).isLessThan(2048);
        for(Object arg:args)assertThat(arg==null||arg instanceof java.util.UUID||arg instanceof Enum<?>||arg instanceof Number||arg instanceof Boolean).isTrue();
    }
    @Test void aBrokenTimingLoggerDoesNotEscapeOrCreateMetrics() {
        var logger=mock(Logger.class,i->{throw new IllegalStateException("private-sentinel");});
        var registry=new SimpleMeterRegistry();var observation=new MicrometerExtractionJobObservation(registry,"worker",logger);
        assertThatCode(()->observation.pipelineTiming(new PipelineTiming(java.util.UUID.randomUUID(),java.util.UUID.randomUUID(),ExtractionResultProfile.NAVER_V1,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingStage.PIPELINE_START,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingCacheDecision.NOT_OBSERVED,
                0L,null,null,null,GeminiDispatch.NOT_OBSERVED,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingDisposition.NOT_OBSERVED,false))).doesNotThrowAnyException();
        assertThat(registry.getMeters()).isEmpty();
    }

}
