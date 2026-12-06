package com.pinpop.extractionjob.bootstrap;

import static org.mockito.Mockito.*;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import org.junit.jupiter.api.Test;

class TracingExtractionJobObservationTest {
    @Test void onlyThePostCommitCallbackEmitsAJobCompletionEvent() {
        var metrics=mock(ExtractionJobObservation.class);
        var traces=mock(RuntimeTelemetry.class);
        var observer=new TracingExtractionJobObservation(metrics,traces);
        var profile=ExtractionResultProfile.values()[0];
        observer.record(ExtractionJobObservation.Stage.RESULT_COMMIT,profile,ExtractionJobObservation.Outcome.ATTEMPTED,10);
        verify(traces,never()).jobCompleted(any(),any());
        var id=java.util.UUID.randomUUID();
        observer.committed(id,profile,ExtractionJobObservation.Outcome.NO_CANDIDATE,20);
        verify(metrics).committed(id,profile,ExtractionJobObservation.Outcome.NO_CANDIDATE,20);
        verify(traces).jobCompleted(RuntimeTelemetry.Fields.job("result"),"no_candidate");
    }
    @Test void timingIsForwardedWithoutCreatingATraceOrDependingOnSampling() {
        var metrics=mock(ExtractionJobObservation.class);var traces=mock(RuntimeTelemetry.class);
        var observer=new TracingExtractionJobObservation(metrics,traces);
        var event=new ExtractionJobObservation.PipelineTiming(java.util.UUID.randomUUID(),java.util.UUID.randomUUID(),ExtractionResultProfile.NAVER_V1,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingStage.PIPELINE_START,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingCacheDecision.NOT_OBSERVED,
                0L,null,null,null,ExtractionJobObservation.GeminiDispatch.NOT_OBSERVED,
                com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.TimingDisposition.NOT_OBSERVED,false);
        observer.pipelineTiming(event);verify(metrics).pipelineTiming(event);verifyNoInteractions(traces);
        try(var capture=new com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs(TracingExtractionJobObservation.class)) {
            new TracingExtractionJobObservation(ExtractionJobObservation.NO_OP,RuntimeTelemetry.none()).pipelineTiming(event);
            org.assertj.core.api.Assertions.assertThat(capture.messages()).hasSize(1);
            org.assertj.core.api.Assertions.assertThat(capture.messages().getFirst()).contains("extraction_pipeline_timing");
        }
    }

}
