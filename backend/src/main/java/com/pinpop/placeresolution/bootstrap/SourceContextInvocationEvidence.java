package com.pinpop.placeresolution.bootstrap;

import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionCommand;
import com.pinpop.placeresolution.application.port.out.context.SourceContextInvocationObserver.Evidence;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;

/** Only trusted provenance may settle a flight; public retryability/count zero cannot. */
final class SourceContextInvocationEvidence {
    private SourceContextInvocationEvidence() { }
    static ModelOutputObserver observer(CollectionContextExtractionCommand command) {
        return observer(command, false);
    }
    static ModelOutputObserver observer(CollectionContextExtractionCommand command, boolean aggregateAttempts) {
        return (json, verdict) -> {
            if (!aggregateAttempts) command.invocationObserver().observed(Evidence.CONFIRMED_ENDED);
            if (command.diagnostics().enabled()) command.diagnostics().observe(json,
                    PlaceExtractionDiagnostics.SchemaVerdict.valueOf(verdict.name()));
        };
    }
    static void returned(CollectionContextExtractionCommand command, RunStructuredPromptResult result) {
        if (!result.observation().attempts().isEmpty()) {
            if (result.observation().attempts().stream()
                    .allMatch(a -> a.completion() == ModelInvocationObservation.Completion.ENDED))
                command.invocationObserver().observed(Evidence.CONFIRMED_ENDED);
            // No terminal evidence means UNKNOWN; never clear it after a partial response.
            return;
        }
        if (result instanceof RunStructuredPromptResult.Succeeded)
            command.invocationObserver().observed(Evidence.CONFIRMED_ENDED);
        else if (result instanceof RunStructuredPromptResult.Failed failed) {
            // Exact QUEUE_FULL transport/0/null and TIMED_OUT/0 occur before dispatch; CANCELLED/0 is ambiguous.
            if(failed.observation().callCount()==0 && (failed.reason()==ModelInferenceFailureReason.MISCONFIGURED
                    || failed.reason()==ModelInferenceFailureReason.DISABLED || failed.reason()==ModelInferenceFailureReason.TIMED_OUT
                    || failed.reason()==ModelInferenceFailureReason.TRANSPORT_FAILED && failed.providerReasonCode()==null))
                command.invocationObserver().observed(Evidence.CONFIRMED_NOT_STARTED);
            // These exact current transport branches consume a complete HTTP response/envelope.
            else if(failed.observation().callCount()==1 && (
                    failed.reason()==ModelInferenceFailureReason.RATE_LIMITED && "GEMINI_RATE_LIMITED".equals(failed.providerReasonCode())
                    || failed.reason()==ModelInferenceFailureReason.SAFETY_BLOCKED && "GEMINI_SAFETY_BLOCKED".equals(failed.providerReasonCode())))
                command.invocationObserver().observed(Evidence.CONFIRMED_ENDED);
        }
        // In particular CANCELLED/0 can follow an already-dispatched POST.
    }
}
