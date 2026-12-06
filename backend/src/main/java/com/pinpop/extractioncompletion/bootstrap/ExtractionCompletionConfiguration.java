package com.pinpop.extractioncompletion.bootstrap;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort;
import com.pinpop.extractionjob.domain.ExtractionCompletion;
import com.pinpop.extractioncompletion.application.service.CompleteExtractionSaveService;
import com.pinpop.savedplacecard.application.port.in.AutomaticallySaveNaverPlacesUseCase;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Approved narrow adapter exception: extractionjob outbound -> this feature's application -> internal save inbound. */
@WorkerRuntime
@ConditionalOnProperty(name={"pinpop.extraction-jobs.enabled","pinpop.placeresolution.naver.enabled","pinpop.saved-place-card.enabled"},havingValue="true")
public class ExtractionCompletionConfiguration {
    @Bean public ExtractionAutoSavePort extractionAutoSavePort(AutomaticallySaveNaverPlacesUseCase saves,JdbcTransactionManager manager) {
        var application=new CompleteExtractionSaveService(saves);
        return command->{
            if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException("completion transaction required");
            var nested=new TransactionTemplate(manager);nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
            try { return nested.execute(status->{
                var result=application.save(new CompleteExtractionSaveService.Command(command.owner(),command.dataEpoch(),command.jobId(),
                    command.resultRevision(),command.resultDigest(),command.expiresAt(),command.operationKey(),command.deadlineNanos()));
                if(result.reason()!=null){status.setRollbackOnly();return new ExtractionAutoSavePort.Result(
                    ExtractionCompletion.action(ExtractionCompletion.Mode.HYBRID,ExtractionCompletion.Reason.valueOf(result.reason())),null);}
                return new ExtractionAutoSavePort.Result(new ExtractionCompletion(ExtractionCompletion.Mode.HYBRID,
                    ExtractionCompletion.Outcome.AUTO_SAVED,null,result.count(),result.created(),result.linked()),result.digest());
            }); } catch(org.springframework.dao.DataIntegrityViolationException rejectedWrite) {
                // The nested transaction has already rolled back its writes. SQL constraints are
                // definitive rejection, unlike connection/commit uncertainty or authority denial.
                return new ExtractionAutoSavePort.Result(ExtractionCompletion.action(ExtractionCompletion.Mode.HYBRID,
                    ExtractionCompletion.Reason.SAVE_REJECTED),null);
            }
        };
    }
}
