package com.pinpop.placeenrichment.bootstrap.worker;

import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import java.time.Duration;

/** Keeps transactional dispatch checks separate from cancellation polling and best-effort diagnostics. */
final class NeutralModelInvocation {
    private NeutralModelInvocation(){}
    static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome outcome(
            ModelInvocationObservation usage,boolean split){
        if(split&&usage.attempts().stream().anyMatch(a->a.completion()==ModelInvocationObservation.Completion.UNKNOWN))
            return com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome.UNKNOWN;
        return com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome.valueOf(usage.outcome().name());
    }
    static RunStructuredPromptResult run(RunStructuredPromptUseCase model,ModelInferenceSession session,
            StructuredPromptProfile profile,StructuredPromptInput input,NeutralEnrichmentCallAccess control,
            NeutralEnrichmentCallAccess.Reservation reservation,AdmissionLease admission){
        boolean split=reservation.splitPermitBudget();
        if(split){reservation.preparePermit();control.check();}else reservation.beforeDispatch();
        var policy=split?new SharedPermitBudget(control.stageDeadlineNanos(),reservation::beforeDispatch,reservation::permitWaitTimedOut):null;
        try{
            var result=model.run(new RunStructuredPromptCommand("naver-direct-enrichment",session,profile,input,
                split?Duration.ofSeconds(30):control.remaining(Duration.ofSeconds(30)),
                ()->Thread.currentThread().isInterrupted()||admission.isCancellationRequested(),admission,
                ModelOutputObserver.NONE,null,RunStructuredPromptCommand.RecoveryPolicy.NONE,null,ModelDispatchObserver.NONE,
                ()->{if(!split)reservation.beforeDispatch();return true;},policy));
            // Only the typed permit-timeout callback may confirm zero dispatch. Other local failures
            // retain the reservation's UNKNOWN close path and cannot silently refund its budget.
            if(split&&result.observation().callCount()==0)throw new NeutralEnrichmentExecutionPort.Interrupted();
            return result;
        }catch(SharedPermitBudget.DispatchDenied denied){throw denied.rejection();}
    }
}
