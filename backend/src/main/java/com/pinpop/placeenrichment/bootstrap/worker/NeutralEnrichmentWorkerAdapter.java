package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.Duration;
import java.util.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.service.mapfirst.NaverDirectEnrichmentService;
import com.pinpop.placeenrichment.application.service.mapfirst.NaverJointEnrichmentService;
import com.pinpop.placeenrichment.application.service.mapfirst.NaverMinimalEnrichmentService;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason;
import com.pinpop.placeenrichment.infrastructure.tavily.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;

/** One provider admission per delivery. Optional providers do not gate direct deterministic completion. */
public final class NeutralEnrichmentWorkerAdapter implements NeutralEnrichmentExecutionPort {
    private final DirectPlaceObservationPort direct;
    private final DirectPlaceEvidencePort joint;
    private final TavilyEndpoint endpoint;
    private final TavilyHttpTransport transport;
    private final RunStructuredPromptUseCase model;
    private final CheckModelInferenceReadinessUseCase modelReadiness;
    private final ProviderConcurrencyCoordinator concurrency;
    public NeutralEnrichmentWorkerAdapter(DirectPlaceObservationPort direct,TavilyEndpoint endpoint,TavilyHttpTransport transport,
            RunStructuredPromptUseCase model,CheckModelInferenceReadinessUseCase modelReadiness,ProviderConcurrencyCoordinator concurrency) {
        this(direct,direct instanceof DirectPlaceEvidencePort evidence?evidence:null,endpoint,transport,model,modelReadiness,concurrency);
    }
    public NeutralEnrichmentWorkerAdapter(DirectPlaceObservationPort direct,DirectPlaceEvidencePort joint,TavilyEndpoint endpoint,TavilyHttpTransport transport,
            RunStructuredPromptUseCase model,CheckModelInferenceReadinessUseCase modelReadiness,ProviderConcurrencyCoordinator concurrency) {
        this.direct=direct;this.joint=joint;this.endpoint=endpoint;this.transport=transport;this.model=model;this.modelReadiness=modelReadiness;this.concurrency=concurrency;
    }
    @Override public boolean ready(){return direct!=null&&concurrency!=null;}
    private ModelInferenceSession modelSession(){
        if(model==null||modelReadiness==null)return null;
        var value=modelReadiness.check();return value instanceof ModelInferenceReadiness.Ready ready?ready.session():null;
    }
    @Override public boolean available(Operation op){return op.model()?modelSession()!=null:op==Operation.NAVER_DIRECT_HTTP?ready():endpoint!=null&&transport!=null;}
    @Override public Session open(Duration budget) {
        return open(System.nanoTime()+Math.max(0,budget.toNanos()),false);
    }
    @Override public Session openShared(long stageDeadlineNanos){return open(stageDeadlineNanos,true);}
    private Session open(long deadline,boolean split){
        if(!ready())throw new Interrupted();
        var admitted=concurrency.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT,deadline,
            ()->Thread.currentThread().isInterrupted(),RequestAdmissionCommand.CallBudgetPolicy.NAVER_DIRECT_ENRICHMENT_V1,
            split?waitDeadline(deadline):deadline));
        if(admitted instanceof AdmissionResult.Rejected rejected)throw rejection(PermitBoundary.REQUEST,rejected.outcome(),split);
        var granted=(AdmissionResult.Granted)admitted;
        var admission=granted.lease();var selectedModel=modelSession();
        return new Session(){
            @Override public boolean cancelled(){return !admission.isActive()||admission.isCancellationRequested();}
            @Override public boolean available(Operation op){return op.model()?selectedModel!=null:op==Operation.NAVER_DIRECT_HTTP||endpoint!=null&&transport!=null;}
            @Override public Permit stage(Operation op){
                if(op.model())return new Permit(){public void dispatched(){}public void complete(String value){}public void close(){}};
                var result=concurrency.acquireStage(new StageAdmissionCommand(admission,op==Operation.NAVER_DIRECT_HTTP?ProviderStage.NAVER_DIRECT_HTTP:ProviderStage.TAVILY,
                    split?waitDeadline(deadline):deadline,()->Thread.currentThread().isInterrupted()||cancelled()));
                if(result instanceof StageAdmissionResult.Rejected rejected)throw rejection(PermitBoundary.STAGE,rejected.outcome(),split);
                var permit=(StageAdmissionResult.Granted)result;
                var lease=permit.lease();
                return new Permit(){
                    @Override public void dispatched(){lease.bindExecutionOwner();lease.recordDispatch(1);}
                    @Override public void complete(String value){lease.complete(switch(value){case "SUCCEEDED","TIMED_OUT","RATE_LIMITED","CANCELLED"->value;default->"FAILED";},"PROVIDER_TERMINAL");}
                    @Override public void close(){lease.close();}
                };
            }
            @Override public Run executePhotoRepair(TargetProfile target, NeutralEnrichmentCallAccess access) {
                return executePhotoRepair(target, access, false);
            }
            @Override public Run executePhotoRepair(TargetProfile target, NeutralEnrichmentCallAccess access, boolean progressive) {
                if (joint == null) throw new Interrupted();
                return new com.pinpop.placeenrichment.application.service.mapfirst.SharedPhotoAcquisitionService(joint)
                    .acquire(target, access, progressive);
            }
            @Override public Run executeSharedProgressive(TargetProfile target, NeutralEnrichmentCallAccess access,
                    String executionProfile, Progress progress) {
                var version = com.pinpop.placeenrichment.domain.persistence.SharedJointExecution.version(executionProfile);
                if (!version.minimal() || joint == null) throw new Interrupted();
                var web = endpoint != null && transport != null
                    ? new TavilyNeutralSourceAdapter(endpoint, transport, access, version) : unavailableWeb();
                var models = new NeutralMinimalModelAdapter(model, selectedModel, admission, access, version);
                return new NaverMinimalEnrichmentService(joint, web, models, access, version)
                    .enrich(target, java.util.Objects.requireNonNull(progress));
            }
            @Override public Run execute(TargetProfile target,NeutralEnrichmentCallAccess access){
                return executeParser(target,access,NaverParserVersion.V1);
            }
            @Override public Run executeShared(TargetProfile target,NeutralEnrichmentCallAccess access){
                return executeParser(target,access,NaverParserVersion.V2);
            }
            @Override public Run executeShared(TargetProfile target,NeutralEnrichmentCallAccess access,String executionProfile){
                return executeParser(target,access,com.pinpop.placeenrichment.domain.persistence.SharedJointExecution.version(executionProfile));
            }
            @Override public Run execute(TargetProfile target,NeutralEnrichmentCallAccess access,
                    com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentPins pins){
                return executeParser(target,access,NaverParserVersion.fromPin(pins.parserVersion()));
            }
            private Run executeParser(TargetProfile target,NeutralEnrichmentCallAccess access,NaverParserVersion version){
                NeutralWebSourcePort web=endpoint!=null&&transport!=null?new TavilyNeutralSourceAdapter(endpoint,transport,access,version):unavailableWeb();
                var models=new NeutralEnrichmentModelAdapter(model,selectedModel,admission,access);
                if(version.joint()) {
                    if(joint==null){web.close();return new Run(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.empty(
                        com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Status.FAILED,Reason.PROVIDER_UNAVAILABLE,access.now()),NaverDirectImageCandidates.empty());}
                    if(version.minimal())return new NaverMinimalEnrichmentService(joint,web,new NeutralMinimalModelAdapter(model,selectedModel,admission,access,version),access,version).enrich(target);
                    return new NaverJointEnrichmentService(joint,web,models,models,access).enrich(target);
                }
                var service=new NaverDirectEnrichmentService(direct,web,models,access);
                var result=service.enrich(target,version);return new Run(result.information(),result.images());
            }
            @Override public void close(){admission.close();}
        };
    }
    private static long waitDeadline(long stage){return Math.min(stage,System.nanoTime()+Duration.ofSeconds(60).toNanos());}
    private static RuntimeException rejection(PermitBoundary boundary,AdmissionOutcome outcome,boolean split){
        if(split&&!Thread.currentThread().isInterrupted()){
            if(outcome==AdmissionOutcome.DEADLINE_EXCEEDED)return new PermitRejected(boundary,PermitFailure.WAIT_TIMEOUT);
            if(outcome==AdmissionOutcome.QUEUE_FULL)return new PermitRejected(boundary,PermitFailure.QUEUE_FULL);
        }
        return new Interrupted();
    }
    private static NeutralWebSourcePort unavailableWeb(){return new NeutralWebSourcePort(){
        public Bundle search(TargetProfile target,Set<Field> missing,NeutralEnrichmentDispatch request){throw new NeutralEnrichmentCallAccess.Stopped(Reason.PROVIDER_UNAVAILABLE,false);}
        public Bundle acquire(TargetProfile target,List<SearchSource> sources,NeutralEnrichmentDispatch request){throw new NeutralEnrichmentCallAccess.Stopped(Reason.PROVIDER_UNAVAILABLE,false);}
        public void close(){}
    };}
}
