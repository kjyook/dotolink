package com.pinpop.placeenrichment.application.service.scheduling;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.util.*;
/** Called inside the save/refresh transaction. A hit/join never reserves provider budget. */
public final class ScheduleSharedEnrichmentService implements ScheduleSharedEnrichmentUseCase, com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase {
    private final SharedEnrichmentStore store;
    private final SharedEnrichmentConfiguration config;
    private final ReadSharedPlaceInputUseCase inputs;
    private final NeutralEnrichmentAdmissionPort quota;
    public ScheduleSharedEnrichmentService(SharedEnrichmentStore store,SharedEnrichmentConfiguration config,
            ReadSharedPlaceInputUseCase inputs,NeutralEnrichmentAdmissionPort quota) {
        this.store=store;this.config=config;this.inputs=inputs;this.quota=quota;
    }
    private com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry telemetry=com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.noop();
    public ScheduleSharedEnrichmentService withTelemetry(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry value){telemetry=com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.safe(value);return this;}
    public void removePrivateCardReceipts(UUID owner,UUID card){store.removePrivateCardReceipts(owner,card);}
    public Receipt schedule(Request request) { return run(request,false).receipt(); }
    public com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase.Result trySchedule(Request request) {
        try {
            if(!store.ready())return deferred(Reason.READINESS_UNAVAILABLE,null);
            var result=run(request,true);var receipt=result.receipt();
            return switch(receipt.decision()) {
                case "CACHE_HIT" -> new Result(State.SATISFIED,null,null,null);
                case "JOINED","SCHEDULED" -> result.link()==null
                    ? new Result(State.BLOCKED,null,Reason.JOB_UNKNOWN,null)
                    : new Result(State.ADMITTED,result.link(),null,null,result.currentImagePublishedAt());
                case "COOLDOWN" -> deferred(Reason.READINESS_UNAVAILABLE,receipt.retryAfter());
                default -> new Result(State.BLOCKED,null,"NEEDS_PLACE_RECONFIRMATION".equals(receipt.reason())
                    || "NOT_ELIGIBLE".equals(receipt.reason()) ? Reason.NEEDS_PLACE_RECONFIRMATION : Reason.ACCESS_DENIED,null);
            };
        } catch(Deferred decision) { return decision.result; }
    }
    public boolean dispatchReady() {
        var now=store.now();
        return config.policy().filter(policy->policy.localQueryInput().active(now)).isPresent()
            && admissionReady(now,config.deferredAdmissionEnabled(),config.profiles());
    }
    private boolean admissionReady(java.time.Instant now,boolean enabled,List<SharedEnrichmentSourceProfile> profiles){
        return enabled && store.scopedPhotoReady() && store.maintenanceHealthy()
            && config.budget().filter(budget->now.isBefore(budget.validUntil())).isPresent()
            && profiles.stream().anyMatch(profile->profile.permitsPlaceEnrichment(false,now));
    }
    public Optional<Receipt> deferredReceipt(Request request){
        store.lockAdmission(request.publicPlaceId());
        return store.receipt(request).map(r->{
            if(!r.cardId().equals(request.cardId())||!r.digest().equals(request.bodyDigest()))throw new Conflict();
            return r.value();
        });
    }
    public Receipt recordDeferredAcceptance(Request request){
        var replay=deferredReceipt(request);if(replay.isPresent())return replay.get();
        var root=store.root(request.epoch(),request.publicPlaceId(),true).orElse(null);
        if(root==null){
            var input=inputs.cold(request.epoch(),request.publicPlaceId()).orElseThrow(()->new IllegalStateException("shared input unavailable"));
            root=store.createRoot(request.epoch(),input);
        }
        // SCHEDULED remains a durable acceptance, without inventing a running job or charging quota.
        var accepted=receipt(request,root,"SCHEDULED",null,null);
        store.recordReceipt(request,accepted,null,false);return accepted;
    }
    private record Scheduled(Receipt receipt,com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase.Link link,
            java.time.Instant currentImagePublishedAt) {
        Scheduled(Receipt receipt,com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase.Link link){
            this(receipt,link,null);
        }
    }
    private static final class Deferred extends RuntimeException {
        final Result result; Deferred(Result result){super("shared admission deferred");this.result=result;}
    }
    private static Result deferred(Reason reason,java.time.Instant retry){return new Result(State.DEFERRED,null,reason,retry);}
    private Scheduled temporary(Request request,SharedEnrichmentStore.Root root,boolean waiting,Reason reason,java.time.Instant retry,HttpResult legacy) {
        if(waiting)throw new Deferred(deferred(reason,retry));
        return remember(request,skipped(request,root,"CAPABILITY_UNAVAILABLE").withHttpResult(legacy),null,false,waiting);
    }
    private Scheduled run(Request request,boolean waiting) {
        if(!store.ready())throw new IllegalStateException("shared receipt storage unavailable");
        // Shared pool lock precedes root locks, including calls from the legacy scheduler.
        store.lockAdmission(request.publicPlaceId());
        var replay=store.receipt(request);
        if(replay.isPresent()) {
            var r=replay.get();
            if(!r.cardId().equals(request.cardId()) || !r.digest().equals(request.bodyDigest()))throw new Conflict();
            var link=waiting && store instanceof SharedEnrichmentJobOutcomeStore outcomes ? outcomes.receiptJob(new SharedEnrichmentJobOutcomeStore.ReceiptLookup(request.owner(),request.epoch(),request.cardId(),request.publicPlaceId(),request.requestId(),request.bodyDigest())).map(l->new com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase.Link(l.epoch(),l.publicPlaceId(),l.jobId(),l.incarnation(),l.generation())).orElse(null) : null;
            return new Scheduled(r.value().withHttpResult(HttpResult.GOOD),link);
        }
        if(request.publicPlaceId()==null)return remember(request,skipped(request,null,"NOT_ELIGIBLE"),null,false,waiting);
        var root=store.root(request.epoch(),request.publicPlaceId(),true).orElse(null);
        var now=store.now();
        var current=config.profiles();
        if(!config.queryEnabled())return temporary(request,root,waiting,Reason.READINESS_UNAVAILABLE,null,HttpResult.BAD);
        // Replays above retain their original decision. New HTTP refreshes honor the
        // admission switch even when an existing generation could be hit or joined.
        boolean admissionEnabled=waiting?config.deferredAdmissionEnabled():config.admissionEnabled();
        if(request.kind().equals("REFRESH") && !admissionEnabled)
            return temporary(request,root,waiting,Reason.READINESS_UNAVAILABLE,null,HttpResult.BAD);
        var input=root==null?inputs.cold(request.epoch(),request.publicPlaceId()).orElse(null):root.input();
        if(root!=null && !inputs.current(request.epoch(),input) && request.kind().equals("SAVE") && store.active(request.publicPlaceId()).isEmpty()){
            var fresh=inputs.cold(request.epoch(),request.publicPlaceId());
            if(fresh.isPresent()){root=store.reconfirmInput(root,fresh.get());input=root.input();}
        }
        if(input==null || !inputs.current(request.epoch(),input))
            return remember(request,skipped(request,root,"NEEDS_PLACE_RECONFIRMATION"),null,false,waiting);
        boolean repair=false;
        if(root!=null) {
            var active=store.active(request.publicPlaceId());
            if(active.isPresent()) {
                var job=active.get();
                // Never join another epoch's flight. The supervisor must fence/drain it first.
                if(!job.rootId().equals(root.id()))return temporary(request,root,waiting,Reason.READINESS_UNAVAILABLE,null,HttpResult.BAD);
                return remember(request,receipt(request,root,"JOINED",null,null),job,false,waiting);
            }
            var freshness=store.freshUntil(root,current,now);
            if(freshness.filter(now::isBefore).isPresent()){
                repair=store.photoRepairEligible(root,current,now);
                if(!repair)return remember(request,receipt(request,root,"CACHE_HIT",null,null),null,false,waiting);
            }
            if(freshness.isPresent())telemetry.decision(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Decision.STALE);
        }
        if(root!=null&&store.unresolvedExecution(root)){
            if(waiting)throw new Deferred(new Result(State.BLOCKED,null,Reason.JOB_UNKNOWN,null));
            return remember(request,skipped(request,root,"CAPABILITY_UNAVAILABLE"),null,false,waiting);
        }
        boolean ready=admissionReady(now,admissionEnabled,current);
        if(repair)ready=ready&&store.photoWorkerReady()&&config.policyApplied()&&current.stream().anyMatch(p->
            p.source()==EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML&&p.collects(false,now)&&p.collects(true,now)
            &&p.permits(EnrichmentSourceProfile.Capability.FETCH_IMAGE,List.of("photoCandidates"),now));
        if(waiting && !current.stream().anyMatch(p->p.source()==EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML
                && p.permits(List.of("name","address"),false,now) && p.permitsQuery(List.of("name","address"),now)))
            throw new Deferred(new Result(State.BLOCKED,null,Reason.ACCESS_DENIED,null));
        if(!ready)return temporary(request,root,waiting,Reason.READINESS_UNAVAILABLE,null,HttpResult.BAD);
        var retry=root==null?null:(repair?store.photoRetryAfter(root).orElse(null):root.retryAfter());
        if(retry!=null && now.isBefore(retry)) {
            if(waiting)throw new Deferred(deferred(Reason.READINESS_UNAVAILABLE,retry));
            return remember(request,receipt(request,root,"COOLDOWN",null,retry),null,false,waiting);
        }
        if(store.active(request.publicPlaceId()).isPresent())
            return temporary(request,root,waiting,Reason.READINESS_UNAVAILABLE,null,HttpResult.BAD);
        if(!store.readyCapacity()||request.deferredExecution()&&!store.deferredReady())
            return temporary(request,root,waiting,Reason.GLOBAL_ACTIVE_LIMIT,null,HttpResult.BAD);
        if(waiting) {
            var admission=quota.detailedDecision(request.owner(),now);
            if(admission.limit()!=NeutralEnrichmentAdmissionPort.Limit.ALLOWED)
                throw new Deferred(deferred(Reason.valueOf(admission.limit().name()),admission.retryAfter()));
        } else {
            var admission=quota.decision(request.owner(),now);
            if(admission!=NeutralEnrichmentAdmissionPort.Decision.ALLOWED)
                return remember(request,skipped(request,root,"CAPABILITY_UNAVAILABLE").withHttpResult(
                    admission==NeutralEnrichmentAdmissionPort.Decision.USER_QUOTA ? HttpResult.EXCLUDED : HttpResult.BAD),null,false,waiting);
        }
        if(root==null)root=store.createRoot(request.epoch(),input);
        var job=request.deferredExecution()?store.scheduleDeferred(root,current,config.budget().orElseThrow(),repair):store.scheduleReliable(root,current,config.budget().orElseThrow(),repair);
        if(repair)telemetry.imageEvent(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.ImageEvent.REPAIR_ADMITTED,1);
        var scheduled=store.root(request.epoch(),request.publicPlaceId(),true).orElseThrow();
        return remember(request,receipt(request,scheduled,"SCHEDULED",null,null),job,true,waiting);
    }
    private Scheduled remember(Request request,Receipt receipt,SharedEnrichmentStore.Job job,boolean charged,boolean waiting) {
        // The HTTP acceptance already counts the refresh attempt. Internal intent admission
        // keeps charged-leader attribution without counting a second HTTP refresh.
        var recorded=waiting?new Request(request.owner(),request.epoch(),request.cardId(),request.publicPlaceId(),
            request.requestId(),request.bodyDigest(),"SAVE",request.deferredExecution()):request;
        store.recordReceipt(recorded,receipt,job==null?null:job.id(),charged);telemetry.decision(com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Decision.valueOf(switch(receipt.decision()){case "CACHE_HIT"->"HIT";case "JOINED"->"JOIN";case "SCHEDULED"->"MISS";default->receipt.decision();}));return new Scheduled(receipt,job==null?null:new
            com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase.Link(
                job.epoch(),request.publicPlaceId(),job.id(),job.incarnation(),job.generation()),job==null?null:job.currentImagePublishedAt());}
    private static Receipt skipped(Request request,SharedEnrichmentStore.Root root,String reason){return receipt(request,root,"SKIPPED",reason,null);}
    private static Receipt receipt(Request r,SharedEnrichmentStore.Root root,String decision,String reason,java.time.Instant retry) {
        return new Receipt(r.epoch(),r.cardId(),r.requestId(),decision,reason,r.publicPlaceId(),root==null?null:root.incarnation(),
            root==null?"0":Long.toString(root.generation()),root==null?"0":Long.toString(root.revision()),retry);
    }
}
