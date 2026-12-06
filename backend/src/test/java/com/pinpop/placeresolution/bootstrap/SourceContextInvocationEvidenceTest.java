package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SourceContextInvocationEvidenceTest {
    @org.junit.jupiter.api.Test void aFirstCallbackCannotSettleTheInvocationWhileSecondAttemptRemainsUnknown() {
        for(var completion:ModelInvocationObservation.Completion.values()) {
            var state=new AtomicReference<SourceContextInvocationObserver.Evidence>();
            var lease=mock(AdmissionLease.class);when(lease.isActive()).thenReturn(true);
            var command=new CollectionContextExtractionCommand("lifecycle","caption",new CollectionContextExtraction.Context(){},
                    Duration.ofSeconds(1),()->false,lease,PlaceExtractionDiagnostics.Capture.NONE,state::set);
            SourceContextInvocationEvidence.observer(command,true).observe("{}",ModelOutputObserver.SchemaVerdict.CONFORMS);
            assertThat(state).hasValue(null);
            var first=new ModelInvocationObservation.Attempt(1,ModelInvocationOutcome.INVALID_OUTPUT,ModelInvocationObservation.Completion.ENDED,"GEMINI_SCHEMA_MISMATCH",1L,2L,3L,null,null);
            var second=new ModelInvocationObservation.Attempt(2,ModelInvocationOutcome.TIMED_OUT,completion,"GEMINI_TIMED_OUT",null,null,null,null,null);
            var observation=new ModelInvocationObservation("fixture","gemini-place-collection-context-v3","fixture","sha256:"+"1".repeat(64),"sha256:"+"2".repeat(64),
                    2,ModelInvocationLatencyBucket.LT_100_MS,ModelInvocationOutcome.TIMED_OUT,"GEMINI_TIMED_OUT",null,null,null,null,java.util.List.of(first,second));
            SourceContextInvocationEvidence.returned(command,new RunStructuredPromptResult.Failed(ModelInferenceFailureReason.TIMED_OUT,"GEMINI_TIMED_OUT",true,observation));
            assertThat(state.get()).isEqualTo(completion==ModelInvocationObservation.Completion.ENDED?SourceContextInvocationObserver.Evidence.CONFIRMED_ENDED:null);
        }
    }

    @ParameterizedTest @CsvSource({
        "MISCONFIGURED,0,,CONFIRMED_NOT_STARTED", "DISABLED,0,,CONFIRMED_NOT_STARTED", "TIMED_OUT,0,,CONFIRMED_NOT_STARTED",
        "TRANSPORT_FAILED,0,,CONFIRMED_NOT_STARTED",
        "CANCELLED,0,,UNKNOWN", "TIMED_OUT,1,GEMINI_TIMED_OUT,UNKNOWN",
        "TRANSPORT_FAILED,1,GEMINI_TRANSPORT_FAILED,UNKNOWN", "RESPONSE_TOO_LARGE,1,GEMINI_RESPONSE_TOO_LARGE,UNKNOWN",
        "RATE_LIMITED,1,GEMINI_RATE_LIMITED,CONFIRMED_ENDED", "RATE_LIMITED,1,UNRECOGNIZED_RATE_REASON,UNKNOWN",
        "SAFETY_BLOCKED,1,GEMINI_SAFETY_BLOCKED,CONFIRMED_ENDED", "SAFETY_BLOCKED,1,UNRECOGNIZED_SAFETY_REASON,UNKNOWN"
    })
    void onlyExactCurrentProvenanceCanSettle(ModelInferenceFailureReason reason,int calls,String code,String expected) {
        var state=new AtomicReference<SourceContextInvocationObserver.Evidence>();
        var lease=mock(AdmissionLease.class);when(lease.isActive()).thenReturn(true);
        var command=new CollectionContextExtractionCommand("lifecycle","caption",new CollectionContextExtraction.Context(){},
            Duration.ofSeconds(1),()->false,lease,PlaceExtractionDiagnostics.Capture.NONE,state::set);
        var observation=new ModelInvocationObservation("fixture","fixture","fixture","sha256:"+"1".repeat(64),"sha256:"+"2".repeat(64),
            calls,ModelInvocationLatencyBucket.LT_100_MS,reason.toOutcome(),code,null,null,null,null);
        SourceContextInvocationEvidence.returned(command,new RunStructuredPromptResult.Failed(reason,code,true,observation));
        assertThat(state.get()==null?"UNKNOWN":state.get().name()).isEqualTo(expected);
    }
}
