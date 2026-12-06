package com.pinpop.placeenrichment.application.service.consumer;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.util.Set;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
/** One public generation. A redelivery never reacquires lost transient source bodies or image URLs. */
public final class ConsumeSharedEnrichmentService implements ConsumePlaceEnrichmentJobUseCase {
    private final SharedEnrichmentStore store;private final SharedEnrichmentWorkerStore worker;
    private final SharedEnrichmentConfiguration config;private final NeutralEnrichmentTransactions tx;
    private final ReadSharedPlaceInputUseCase input;private final NeutralEnrichmentExecutionPort execution;
    private final NeutralEnrichmentUsageCostPort costs;private final SharedEnrichmentImageStage images;
    public ConsumeSharedEnrichmentService(SharedEnrichmentStore store,SharedEnrichmentWorkerStore worker,SharedEnrichmentConfiguration config,
            NeutralEnrichmentTransactions tx,ReadSharedPlaceInputUseCase input,NeutralEnrichmentExecutionPort execution,
            NeutralEnrichmentUsageCostPort costs,SharedEnrichmentImageStage images){
        this.store=store;this.worker=worker;this.config=config;this.tx=tx;this.input=input;this.execution=execution;this.costs=costs;this.images=images;
    }
    private SharedEnrichmentTelemetry telemetry=SharedEnrichmentTelemetry.noop();
    public ConsumeSharedEnrichmentService withTelemetry(SharedEnrichmentTelemetry value){telemetry=com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.safe(value);return this;}
    private NeutralEnrichmentObserver observer=NeutralEnrichmentObserver.noop();
    private com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase recommendation;
    public ConsumeSharedEnrichmentService withRecommendation(com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase value){recommendation=value;return this;}
    public ConsumeSharedEnrichmentService withObserver(NeutralEnrichmentObserver value){observer=NeutralEnrichmentObserver.safe(value);return this;}
    private boolean finish(SharedEnrichmentStore.Job job,String image){
        return finish(job,image,null);
    }
    private boolean finish(SharedEnrichmentStore.Job job,String image,Reason reason){
        boolean done=reason==null?worker.finishImages(job,image):worker.finishImages(job,image,reason);
        if(done&&job.photoRepair())telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.valueOf("REPAIR_"+image),1);
        if(done)worker.findJob(job.id(),false).ifPresent(this::supervisedTerminal);
        return done;
    }
    public Consumption consume(Request request){
        if(!SHARED.equals(request.profile()))return Consumption.reject();
        SharedEnrichmentStore.Job claim=null;
        boolean verified=false;
        var phase=SharedEnrichmentTelemetry.WorkerPhase.READINESS;
        try{
            var initial=tx.read(()->worker.findJob(request.jobId(),false));
            if(initial.isEmpty())return Consumption.ack();
            if(!initial.get().requestedAt().equals(request.requestedAt()))return Consumption.reject();
            verified=true;
            if(initial.get().terminalAt()!=null)return Consumption.ack();
            if(!tx.read(()->{
                if(config.queryEnabled()&&!config.policyApplied())throw new NeutralEnrichmentTransactions.Unavailable(NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,null);
                return config.workerEnabled();
            }) || !execution.ready())return Consumption.hold(HoldReason.PROVIDER_NOT_READY);
            phase=SharedEnrichmentTelemetry.WorkerPhase.CLAIM;
            var started=tx.write(()->worker.claim(request.jobId()).map(job->{
                if(!worker.owns(job))throw new NeutralEnrichmentExecutionPort.Interrupted();
                if(!config.workerEnabled())throw new NeutralEnrichmentTransactions.Unavailable(
                    NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,null);
                boolean allowed=input.current(job.epoch(),job.input());
                var now=store.now();
                var remaining=SharedPhotoExecution.remaining(job.deadline(),now,
                    job.photoRepair()?SharedPhotoExecution.ACQUISITION:SharedEnrichmentPolicy.TEXT);
                return new Started(job,allowed,remaining,now);
            }).orElse(null));
            if(started==null){tx.write(()->worker.supervise(this::supervisedTerminal));return Consumption.hold(HoldReason.DATABASE_NOT_READY);}
            claim=started.job();
            var job=claim;
            long jobEnd = System.nanoTime() + Math.max(0, java.time.Duration.between(started.now(), job.deadline()).toNanos());
            try(var jobDeadline=tx.deadline(jobEnd); var photos = new ProgressivePhotoTask()){
            telemetry.jobStarted(job.requestedAt(),job.executionStartedAt());
            if(!started.allowed()){telemetry.workerDiagnostic(new SharedEnrichmentTelemetry.WorkerDiagnostic(MapFirstDiagnosticContext.jobTrace(job.id()),phase,SharedEnrichmentTelemetry.WorkerEvent.DENIED,NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null));return fail(job,Reason.CAPABILITY_EXPIRED,true);}
            var budget=started.budget();
            if(budget.isZero())return fail(job,Reason.DEADLINE,false);
            long stageDeadline=System.nanoTime()+budget.toNanos();
            var beforeReservation=new PreReservationDatabaseRetry(tx,worker,job,stageDeadline,telemetry,()->config.policyApplied()&&config.workerEnabled()&&input.current(job.epoch(),job.input()));
            var publicInput=job.input();
            var target=new MapFirstTypes.Target(publicInput.name(),"ROAD".equals(publicInput.addressKind())?publicInput.address():null,
                "LOT".equals(publicInput.addressKind())?publicInput.address():null,null,started.now());
            var matcher=java.util.regex.Pattern.compile("(?:^|\\s)([^\\s]+(?:본점|[0-9]+호점|점))$").matcher(target.name());
            String branch=matcher.find()&&matcher.start(1)>0?matcher.group(1):null;
            boolean progressive = tx.read(() -> worker.progressive(job));
            // The acquisition stage has its own cap. The image task owns a separate DB deadline on its thread.
            NeutralEnrichmentExecutionPort.Run produced=null;
            phase=SharedEnrichmentTelemetry.WorkerPhase.ACQUISITION;
            try(var deadlineScope=tx.deadline(stageDeadline);var session=job.reliablePhotos()?execution.openShared(stageDeadline):execution.open(budget)){
                var access=(job.reliablePhotos()?new SharedEnrichmentCallControl(job,store,worker,beforeReservation,config,input,session,costs,stageDeadline)
                    :new SharedEnrichmentCallControl(job,store,worker,beforeReservation,config,input,session,costs,budget)).withTelemetry(telemetry).withObserver(observer);
                var profile=new MapFirstSourceSelection.TargetProfile(target,branch);
                if (job.photoRepair()) {
                    produced = session.executePhotoRepair(profile, access, progressive);
                } else if (progressive) {
                    produced = session.executeSharedProgressive(profile, access, job.executionProfile(),
                        new NeutralEnrichmentExecutionPort.Progress() {
                            public void textReady(NeutralEnrichmentExecutionPort.TextStage stage, NeutralEnrichmentResult text,
                                    java.util.Map<EnrichmentSourceProfile.Source, java.util.Set<String>> description) {
                                if (!tx.write(() -> config.policyApplied() && input.current(job.epoch(), job.input())
                                        && worker.publishProgress(job, stage, text, config.profiles(), description))) {
                                    throw new NeutralEnrichmentExecutionPort.Interrupted();
                                }
                            }
                            public void photosReady(com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Selection selection) {
                                if (images == null || !config.imageCollectionEnabled()) selection.close();
                                else photos.start(selection, candidates -> {
                                    try (var deadline = tx.deadline(jobEnd)) { return images.collectProgressive(job, candidates); }
                                });
                            }
                        });
                } else {
                    produced = session.executeShared(profile, access, job.executionProfile());
                }
                if(session.cancelled()||Thread.currentThread().isInterrupted()){produced.close();return Consumption.hold(HoldReason.UNEXPECTED_INTERNAL);}
            }catch(RuntimeException|Error failure){if(produced!=null)produced.close();throw failure;}
            phase=SharedEnrichmentTelemetry.WorkerPhase.PUBLISH;
            try(var run=produced){
                boolean published=tx.write(()->{
                    if(!config.policyApplied())throw new NeutralEnrichmentTransactions.Unavailable(NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,null);
                    if(job.photoRepair())return worker.owns(job)&&input.current(job.epoch(),job.input());
                    if(!input.current(job.epoch(),job.input()))return worker.publishText(job,empty(Status.SKIPPED,Reason.CAPABILITY_EXPIRED,null),config.profiles());
                    boolean saved=run.descriptionFields().isEmpty()?worker.publishText(job,run.information(),config.profiles())
                        :worker.publishText(job,run.information(),config.profiles(),run.descriptionFields());
                    if(saved&&recommendation!=null&&Set.of("READY","PARTIAL").contains(worker.findJob(job.id(),false).orElseThrow().textStatus()))recommendation.prepare(job.input().publicPlaceId(),com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Preparation.TEXT_PUBLISHED);
                    return saved;
                });
                if(!published)return Consumption.hold(HoldReason.DATABASE_NOT_READY);
                String imageStatus="SKIPPED";
                if (progressive && !job.photoRepair() && run.information().status() == Status.SKIPPED) {
                    photos.close();
                } else if (progressive || images!=null&&config.imageCollectionEnabled()) {
                    phase=SharedEnrichmentTelemetry.WorkerPhase.IMAGES;
                    try {
                        if (!progressive) imageStatus = images.collect(job, run.images());
                        else if (!job.photoRepair()) imageStatus = photos.await(jobEnd);
                        else if (images != null && config.imageCollectionEnabled()) imageStatus = images.collectProgressive(job, run.images());
                    }
                    catch(NeutralEnrichmentExecutionPort.Interrupted cancelled){return Consumption.hold(HoldReason.UNEXPECTED_INTERNAL);}
                    catch(RuntimeException failed){if(failed instanceof NeutralEnrichmentTransactions.Unavailable)throw failed;diagnostic(job.id(),SharedEnrichmentTelemetry.WorkerPhase.IMAGES,failed);imageStatus="FAILED";}
                }
                if(Thread.currentThread().isInterrupted())return Consumption.hold(HoldReason.UNEXPECTED_INTERNAL);
                String terminal=imageStatus;
                phase=SharedEnrichmentTelemetry.WorkerPhase.FINISH;
                return tx.write(()->finish(job,terminal))?Consumption.ack():Consumption.hold(HoldReason.DATABASE_NOT_READY);
            }
            }
        }catch(NeutralEnrichmentExecutionPort.PermitRejected rejected){
            return claim!=null&&rejected.boundary()==NeutralEnrichmentExecutionPort.PermitBoundary.REQUEST
                ?failAdmission(claim,rejected):Consumption.hold(HoldReason.UNEXPECTED_INTERNAL);
        }catch(NeutralEnrichmentCallAccess.Stopped stopped){
            return claim==null?Consumption.hold(HoldReason.UNEXPECTED_INTERNAL):fail(claim,stopped.reason(),stopped.hardStop());
        }catch(RuntimeException failure){
            diagnostic(verified?request.jobId():null,phase,failure);
            return Consumption.hold(failure instanceof NeutralEnrichmentTransactions.Unavailable
                ?HoldReason.DATABASE_NOT_READY:HoldReason.UNEXPECTED_INTERNAL);
        }
    }
    private record Started(SharedEnrichmentStore.Job job,boolean allowed,java.time.Duration budget,java.time.Instant now){}
    private void diagnostic(java.util.UUID id,SharedEnrichmentTelemetry.WorkerPhase phase,RuntimeException failure){
        var storage=failure instanceof NeutralEnrichmentTransactions.Unavailable value?value:null;
        telemetry.workerDiagnostic(new SharedEnrichmentTelemetry.WorkerDiagnostic(
            id==null?null:MapFirstDiagnosticContext.jobTrace(id),phase,SharedEnrichmentTelemetry.WorkerEvent.FAILURE,
            storage==null?NeutralEnrichmentTransactions.Unavailable.Kind.INTERNAL:storage.kind(),
            storage==null?null:storage.sqlState()));
    }
    private Consumption failAdmission(SharedEnrichmentStore.Job job,NeutralEnrichmentExecutionPort.PermitRejected rejected){
        try{return tx.write(()->{
            worker.findJob(job.id(),true);
            if(Thread.currentThread().isInterrupted()||!worker.owns(job)||!worker.calls(job.id()).isEmpty())
                throw new NeutralEnrichmentExecutionPort.Interrupted();
            if(!config.policyApplied())throw new NeutralEnrichmentTransactions.Unavailable(NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,null);
            if(!config.workerEnabled())throw new NeutralEnrichmentExecutionPort.Interrupted();
            boolean denied=!input.current(job.epoch(),job.input());
            Reason reason=denied?Reason.CAPABILITY_EXPIRED:rejected.failure()==NeutralEnrichmentExecutionPort.PermitFailure.WAIT_TIMEOUT
                ?Reason.DEADLINE:Reason.PROVIDER_UNAVAILABLE;
            if(!job.photoRepair()&&!worker.publishText(job,empty(denied?Status.SKIPPED:Status.FAILED,reason,denied?null:store.now()),config.profiles()))
                throw new NeutralEnrichmentExecutionPort.Interrupted();
            // A failed finish rolls back text publication too; never commit a half-terminal queue rejection.
            if(!finish(job,denied?"SKIPPED":"FAILED",reason))throw new NeutralEnrichmentExecutionPort.Interrupted();
            return Consumption.ack();
        });}catch(RuntimeException unavailable){diagnostic(job.id(),SharedEnrichmentTelemetry.WorkerPhase.FINISH,unavailable);return Consumption.hold(unavailable instanceof NeutralEnrichmentTransactions.Unavailable?HoldReason.DATABASE_NOT_READY:HoldReason.UNEXPECTED_INTERNAL);}
    }
    private Consumption fail(SharedEnrichmentStore.Job job,Reason reason,boolean denied){
        try{
            return tx.write(()->{
                worker.findJob(job.id(),true);
                if(!worker.owns(job))throw new NeutralEnrichmentExecutionPort.Interrupted();
                if(!job.photoRepair()&&!worker.publishText(job,empty(denied?Status.SKIPPED:Status.FAILED,reason,denied?null:store.now()),config.profiles()))
                    throw new NeutralEnrichmentExecutionPort.Interrupted();
                if(!finish(job,denied?"SKIPPED":"FAILED",reason))throw new NeutralEnrichmentExecutionPort.Interrupted();
                return Consumption.ack();
            });
        }catch(RuntimeException unavailable){diagnostic(job.id(),SharedEnrichmentTelemetry.WorkerPhase.FINISH,unavailable);return Consumption.hold(unavailable instanceof NeutralEnrichmentTransactions.Unavailable?HoldReason.DATABASE_NOT_READY:HoldReason.UNEXPECTED_INTERNAL);}
    }
    private void supervisedTerminal(SharedEnrichmentStore.Job job){
        telemetry.jobTerminal(SharedEnrichmentTelemetry.TerminalObservation.from(job));
    }
    public HoldResolution reconcile(HoldState state){
        if(!SHARED.equals(state.profile()))return HoldResolution.resolved(HoldResolution.Status.REJECT_NO_REQUEUE);
        try{tx.write(()->worker.supervise(this::supervisedTerminal));var job=tx.read(()->worker.findJob(state.jobId(),false));
            return HoldResolution.resolved(job.isEmpty()||job.get().terminalAt()!=null?HoldResolution.Status.ACK:HoldResolution.Status.NACK_REQUEUE);}
        catch(RuntimeException unavailable){diagnostic(null,SharedEnrichmentTelemetry.WorkerPhase.RECONCILE,unavailable);return HoldResolution.retry(unavailable instanceof NeutralEnrichmentTransactions.Unavailable?HoldReason.DATABASE_NOT_READY:HoldReason.UNEXPECTED_INTERNAL);}
    }
}
