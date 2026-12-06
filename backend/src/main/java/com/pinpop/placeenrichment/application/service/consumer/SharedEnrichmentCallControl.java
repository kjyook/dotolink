package com.pinpop.placeenrichment.application.service.consumer;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.NeutralEnrichmentDispatch;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason;

/** Public authority, durable reservations, and the existing provider/account concurrency permits. */
public final class SharedEnrichmentCallControl implements NeutralEnrichmentCallAccess {
    private final SharedEnrichmentStore.Job job;private final SharedEnrichmentStore store;
    private final SharedEnrichmentWorkerStore worker;private final NeutralEnrichmentTransactions tx;
    private final SharedEnrichmentConfiguration config;private final ReadSharedPlaceInputUseCase input;
    private final NeutralEnrichmentExecutionPort.Session session;private final NeutralEnrichmentUsageCostPort costs;
    private final long deadline;
    public SharedEnrichmentCallControl(SharedEnrichmentStore.Job job,SharedEnrichmentStore store,SharedEnrichmentWorkerStore worker,
            NeutralEnrichmentTransactions tx,SharedEnrichmentConfiguration config,ReadSharedPlaceInputUseCase input,
            NeutralEnrichmentExecutionPort.Session session,NeutralEnrichmentUsageCostPort costs,Duration budget){
        this(job,store,worker,tx,config,input,session,costs,System.nanoTime()+Math.max(0,budget.toNanos()));
    }
    public SharedEnrichmentCallControl(SharedEnrichmentStore.Job job,SharedEnrichmentStore store,SharedEnrichmentWorkerStore worker,
            NeutralEnrichmentTransactions tx,SharedEnrichmentConfiguration config,ReadSharedPlaceInputUseCase input,
            NeutralEnrichmentExecutionPort.Session session,NeutralEnrichmentUsageCostPort costs,long stageDeadline){
        this.job=job;this.store=store;this.worker=worker;this.tx=tx;this.config=config;this.input=input;this.session=session;this.costs=costs;
        deadline=stageDeadline;
    }
    private SharedEnrichmentTelemetry telemetry=SharedEnrichmentTelemetry.noop();
    public SharedEnrichmentCallControl withTelemetry(SharedEnrichmentTelemetry value){telemetry=com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.safe(value);return this;}
    private NeutralEnrichmentObserver observer=NeutralEnrichmentObserver.noop();
    public SharedEnrichmentCallControl withObserver(NeutralEnrichmentObserver value){observer=NeutralEnrichmentObserver.safe(value).forParser(SharedJointExecution.version(job.executionProfile()).pin());return this;}
    @Override public NeutralEnrichmentObserver observer(){return observer;}
    public boolean reliablePhotos(){return job.reliablePhotos();}
    @Override public long stageDeadlineNanos(){return deadline;}
    public boolean scopedPhotoRecovery(){return job.scopedPhotoRecovery();}
    public Instant now(){return tx.read(store::now);}
    private void time(){
        if(Thread.currentThread().isInterrupted()||session.cancelled())throw new NeutralEnrichmentExecutionPort.Interrupted();
        if(System.nanoTime()>=deadline)throw new Stopped(Reason.DEADLINE,false);
    }
    public void check(){time();tx.read(()->{authorize(null);return null;});time();}
    public Duration remaining(Duration max){check();long nanos=Math.min(max.toNanos(),deadline-System.nanoTime());if(nanos<=0)throw new Stopped(Reason.DEADLINE,false);return Duration.ofNanos(nanos);}
    public Optional<EnrichmentSourceAuthority> profile(Source source){
        return tx.read(()->{authorize(null);Instant now=store.now();var current=config.profiles();
        return job.profiles().stream().filter(p->p.source()==source && current.stream().anyMatch(c->c.revisionDigest().equals(p.revisionDigest())) &&
            p.collects(false,now)&&p.permits(List.of("name","address"),false,now)).map(this::authority).findFirst();});
    }
    public boolean inputPermitsQuery(Set<String> fields){
        return Set.of("name","address","roadAddress","lotAddress").containsAll(fields) && tx.read(()->input.current(job.epoch(),job.input()));
    }
    public boolean inputPermitsModel(Set<String> fields){
        if(fields.isEmpty())return true;
        return SharedJointExecution.joint(job.executionProfile()) && Set.of("name","address","roadAddress","lotAddress").containsAll(fields)
            && tx.read(()->input.current(job.epoch(),job.input()));
    }
    private boolean inputPermitsModelInTransaction(Set<String> fields){
        return fields.isEmpty()||SharedJointExecution.joint(job.executionProfile())
            &&Set.of("name","address","roadAddress","lotAddress").containsAll(fields)&&input.current(job.epoch(),job.input());
    }
    private EnrichmentSourceAuthority authority(SharedEnrichmentSourceProfile policy){return SharedJointExecution.authority(policy,job.executionProfile());}
    private void authorize(NeutralEnrichmentDispatch request){
        if(!worker.owns(job))throw new NeutralEnrichmentExecutionPort.Interrupted();
        if(!config.policyApplied())throw new NeutralEnrichmentTransactions.Unavailable(NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,null);
        if(!config.workerEnabled())throw new NeutralEnrichmentExecutionPort.Interrupted();
        if(!input.current(job.epoch(),job.input()))throw new Stopped(Reason.CAPABILITY_EXPIRED,true);
        if(request==null)return;
        if(request.purpose()!=NeutralEnrichmentDispatch.Purpose.LEGACY&&!SharedJointExecution.joint(job.executionProfile()))
            throw new IllegalArgumentException("joint request requires a persisted shared execution pin");
        Instant now=store.now();var current=config.profiles();var profiles=new EnumMap<Source,EnrichmentSourceAuthority>(Source.class);
        for(var pinned:job.profiles())if(current.stream().anyMatch(p->p.revisionDigest().equals(pinned.revisionDigest())) &&
            authority(pinned).activeAt(now)&&authority(pinned).fieldAllowlist().containsAll(request.materialFields().getOrDefault(pinned.source(),Set.of())))
            profiles.put(pinned.source(),authority(pinned));
        if(!request.permits(profiles,now) || !inputPermitsModelInTransaction(request.inputModelFields()))throw new Stopped(Reason.CAPABILITY_EXPIRED,job.reliablePhotos());
    }
    public boolean available(Operation operation){
        if(job.photoRepair()&&operation!=Operation.NAVER_DIRECT_HTTP||!session.available(operation))return false;
        return tx.read(()->{
            authorize(null);var calls=worker.calls(job.id());
            if(calls.size()>=16 || calls.stream().filter(c->c.operation()==operation).count()>=operation.maxDispatch())return false;
            if(calls.stream().anyMatch(c->c.operation().paid()&&c.observation()!=null&&c.observation().outcome()==Outcome.MISCONFIGURED))return false;
            BigDecimal amount;
            try{amount=job.budget().reservation(operation,store.now());}catch(IllegalArgumentException unavailable){return false;}
            return calls.stream().map(SharedEnrichmentWorkerStore.Call::accounted).reduce(BigDecimal.ZERO,BigDecimal::add).add(amount).compareTo(job.budget().jobMaxUsd())<=0;
        });
    }
    public Reason unavailableReason(Operation operation){return session.available(operation)?Reason.BUDGET_EXHAUSTED:Reason.PROVIDER_UNAVAILABLE;}
    public Reservation reserve(NeutralEnrichmentDispatch request){
        time();
        var call=tx.write(()->{worker.findJob(job.id(),true);authorize(request);
            if(request.purpose()==NeutralEnrichmentDispatch.Purpose.JOINT_NAVER&&worker.calls(job.id()).stream().anyMatch(c->c.operation()==Operation.MODEL_MAP))
                throw new Stopped(Reason.BUDGET_EXHAUSTED,false);
            return worker.reserve(job,request.operation());})
            .orElseThrow(()->new Stopped(Reason.BUDGET_EXHAUSTED,false));
        telemetry.reservation();
        return new Reservation(){
            private NeutralEnrichmentExecutionPort.Permit permit;private boolean sent,done,closed;
            private final long started=System.nanoTime();
            public boolean splitPermitBudget(){return job.reliablePhotos();}
            public void preparePermit(){
                if(!splitPermitBudget()){beforeDispatch();return;}
                if(closed||done)throw new IllegalStateException("closed shared reservation");
                time();
                try{if(permit==null)permit=session.stage(request.operation());}
                catch(NeutralEnrichmentExecutionPort.PermitRejected rejected){
                    if(rejected.boundary()==NeutralEnrichmentExecutionPort.PermitBoundary.STAGE
                        && rejected.failure()==NeutralEnrichmentExecutionPort.PermitFailure.WAIT_TIMEOUT)permitWaitTimedOut();
                    throw new NeutralEnrichmentExecutionPort.Interrupted();
                }
            }
            public void permitWaitTimedOut(){
                if(!splitPermitBudget()||sent||done||closed)throw new NeutralEnrichmentExecutionPort.Interrupted();
                long elapsed=Math.min(240000,Duration.ofNanos(System.nanoTime()-started).toMillis());
                boolean saved=tx.write(()->{
                    worker.findJob(job.id(),true);authorize(request);
                    return worker.cancelUndispatchedPermitTimeout(job,call.id(),elapsed);
                });
                if(!saved)throw new NeutralEnrichmentExecutionPort.Interrupted();
                done=true;
                var value=new Observation(Outcome.CANCELLED,elapsed,0,null,null,null,null,null,0,0,0);
                observer.call(request.operation(),value,call.reserved());
                if(permit!=null)permit.complete("CANCELLED");
                throw new Stopped(Reason.DEADLINE,false);
            }
            public void beforeDispatch(){
                if(closed)throw new IllegalStateException("closed shared reservation");time();
                if(permit==null){if(splitPermitBudget())preparePermit();else permit=session.stage(request.operation());}
                tx.write(()->{worker.findJob(job.id(),true);authorize(request);
                    if(!sent&&!worker.dispatch(job,call.id()))throw new NeutralEnrichmentExecutionPort.Interrupted();return null;});
                if(!sent){permit.dispatched();sent=true;telemetry.dispatch();}time();
            }
            public void complete(Observation observation){
                if(done||closed)throw new IllegalStateException("closed shared reservation");
                if(splitPermitBudget()&&!sent)throw new NeutralEnrichmentExecutionPort.Interrupted();
                BigDecimal actual=null;
                if(observation.outcome()!=Outcome.UNKNOWN && Objects.equals(observation.actualCallCount(),1))
                    actual=costs.actualUsd(job.budget().priceRevision(),job.requestedAt(),request.operation(),observation).orElse(null);
                boolean invalid=actual!=null && (actual.signum()<0 || actual.scale()>12 || actual.compareTo(call.reserved())>0);
                Observation value=invalid?new Observation(Outcome.MISCONFIGURED,observation.durationMillis(),observation.actualCallCount(),observation.tavilyCredits(),
                    observation.promptTokens(),observation.outputTokens(),observation.totalTokens(),observation.thinkingTokens(),observation.physicalGets(),observation.wireBytes(),observation.decodedBytes()):observation;
                BigDecimal measured=invalid?null:actual;
                if(!tx.write(()->worker.complete(job,call.id(),value,measured)))throw new NeutralEnrichmentExecutionPort.Interrupted();
                done=true;observer.call(request.operation(),value,call.reserved());if(permit!=null)permit.complete(value.outcome().name());
            }
            public void close(){
                if(closed)return;
                try{if(!done)tx.write(()->worker.complete(job,call.id(),new Observation(Outcome.UNKNOWN,
                    Math.min(240000,Duration.ofNanos(System.nanoTime()-started).toMillis()),null,null,null,null,null,null,0,0,0),null));}
                finally{closed=true;if(permit!=null){try{if(!done)permit.complete("UNKNOWN");}finally{permit.close();}}}
            }
        };
    }
}
