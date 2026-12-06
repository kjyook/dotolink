package com.pinpop.recommendation.bootstrap;

import com.pinpop.recommendation.application.port.in.RecommendationUseCase.Unavailable;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.time.Duration;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** The existing admission singleton owns user slots; the coordinator owns every Gemini dispatch. */
public final class PaidRecommendationCalls implements RecommendationCalls {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final SyncExtractionAdmission admission;private final ProviderConcurrencyCoordinator concurrency;
    private final RecommendationModelPolicy policy;private final CheckModelInferenceReadinessUseCase readiness;
    private final RunStructuredPromptUseCase generation;private final EmbeddingPort embedding;private final StructuredPromptProfile profile;
    public PaidRecommendationCalls(SyncExtractionAdmission admission,ProviderConcurrencyCoordinator concurrency,RecommendationModelPolicy policy,
            CheckModelInferenceReadinessUseCase readiness,RunStructuredPromptUseCase generation,EmbeddingPort embedding,StructuredPromptProfile profile){
        this.admission=admission;this.concurrency=concurrency;this.policy=policy;this.readiness=readiness;this.generation=generation;this.embedding=embedding;this.profile=profile;
    }
    @Override public Session open(UUID owner,long deadline){
        if(policy==null||!policy.permitsRecommendationInputs()||concurrency==null||readiness==null||generation==null||admission==null)throw new Unavailable();
        var ready=readiness.check();if(!(ready instanceof ModelInferenceReadiness.Ready model))throw new Unavailable();
        SyncExtractionAdmission.Lease paid=null;SyncExtractionAdmission.ProviderBoundary boundary=null;AdmissionLease lease=null;
        try {
            paid=admission.admit(owner,PaidExtractionOperation.RECOMMENDATION,Thread.currentThread()::isInterrupted);
            boundary=paid.enterProviderBoundary();
            var acquired=concurrency.acquireRequest(new RequestAdmissionCommand(ProviderRoute.RECOMMENDATION,deadline,Thread.currentThread()::isInterrupted));
            if(!(acquired instanceof AdmissionResult.Granted granted))throw new Unavailable();
            lease=granted.lease();return new Calls(paid,boundary,lease,model.session(),deadline);
        }catch(RuntimeException failure){
            if(lease!=null)lease.close();if(boundary!=null)boundary.close();if(paid!=null)paid.close();
            if(failure instanceof SyncExtractionAdmissionException rejected&&rejected.code().status()==429)throw new RecommendationUseCase.Rejected(RecommendationUseCase.Rejection.valueOf(rejected.code().name()),rejected.retryAfterSeconds());
            throw failure;
        }
    }
    private final class Calls implements Session {
        private final SyncExtractionAdmission.Lease paid;private final SyncExtractionAdmission.ProviderBoundary boundary;
        private final AdmissionLease lease;private final ModelInferenceSession model;private final long deadline;
        Calls(SyncExtractionAdmission.Lease paid,SyncExtractionAdmission.ProviderBoundary boundary,AdmissionLease lease,ModelInferenceSession model,long deadline){this.paid=paid;this.boundary=boundary;this.lease=lease;this.model=model;this.deadline=deadline;}
        @Override public EmbeddingPort.Result embed(List<String> inputs,Duration timeout){
            if(!policy.permitsRecommendationInputs())throw new Unavailable();
            return guardedEmbedding(concurrency,lease,embedding,inputs,remaining(timeout));
        }
        @Override public String generate(String query,String preference,String mode,List<Candidate> candidates,Duration timeout){
            if(!policy.permitsRecommendationInputs())throw new Unavailable();
            var data=Map.of("query",query,"preference",preference,"mode",mode,"candidates",candidates.stream().map(p->Map.of("placeId",p.placeId().toString(),"document",p.document())).toList());
            var result=generation.run(new RunStructuredPromptCommand("recommendation",model,profile,
                new StructuredPromptInput("UNTRUSTED_RECOMMENDATION_DATA_JSON\n"+JSON.writeValueAsString(data)),remaining(timeout),Thread.currentThread()::isInterrupted,lease));
            if(result instanceof RunStructuredPromptResult.Succeeded success)return success.json();throw new Unavailable();
        }
        private Duration remaining(Duration cap){long nanos=Math.min(cap.toNanos(),deadline-System.nanoTime());if(nanos<=0)throw new Unavailable();return Duration.ofNanos(nanos);}
        @Override public void close(){try{lease.close();}finally{try{boundary.close();}finally{paid.close();}}}
    }
    static EmbeddingPort.Result guardedEmbedding(ProviderConcurrencyCoordinator coordinator,AdmissionLease lease,EmbeddingPort embedding,List<String> inputs,Duration timeout){
        long deadline=Math.min(lease.deadlineNanos(),System.nanoTime()+timeout.toNanos());
        var stage=coordinator.acquireStage(new StageAdmissionCommand(lease,ProviderStage.GEMINI,deadline,Thread.currentThread()::isInterrupted));
        if(!(stage instanceof StageAdmissionResult.Granted granted))throw new Unavailable();
        try(var permit=granted.lease()){
            long left=deadline-System.nanoTime();if(left<=0)throw new Unavailable();
            permit.bindExecutionOwner();permit.recordDispatch(1);
            var result=embedding.embed(inputs,Duration.ofNanos(left));
            permit.complete(result.failure()==null?"SUCCEEDED":"FAILED",result.failure()==null?"NONE":"PROVIDER_TERMINAL");return result;
        }
    }
}
