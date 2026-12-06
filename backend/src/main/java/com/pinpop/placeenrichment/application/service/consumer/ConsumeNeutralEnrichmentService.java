package com.pinpop.placeenrichment.application.service.consumer;

import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeimage.application.port.in.CollectNeutralPlaceImagesUseCase;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** Existing queue, one neutral job chain. No provider retries are created by this consumer. */
public final class ConsumeNeutralEnrichmentService implements ConsumePlaceEnrichmentJobUseCase {
    private static final Pattern BRANCH=Pattern.compile("(?:^|\\s)([^\\s]+(?:본점|[0-9]+호점|점))$");
    private final NeutralEnrichmentJobPort jobs;
    private final NeutralEnrichmentResultPort results;
    private final NeutralEnrichmentTransactions transactions;
    private final NeutralEnrichmentAuthority authority;
    private final NeutralEnrichmentExecutionPort execution;
    private final CollectNeutralPlaceImagesUseCase images;
    private final NeutralEnrichmentObserver observer;
    private final NeutralEnrichmentUsageCostPort usageCost;
    private com.pinpop.placeenrichment.application.service.recommendation.RefreshEnrichmentRecommendation recommendation;
    public ConsumeNeutralEnrichmentService withRecommendation(com.pinpop.placeenrichment.application.service.recommendation.RefreshEnrichmentRecommendation value){recommendation=value;return this;}
    public ConsumeNeutralEnrichmentService(NeutralEnrichmentJobPort jobs,NeutralEnrichmentResultPort results,
            NeutralEnrichmentTransactions transactions,NeutralEnrichmentAuthority authority,
            NeutralEnrichmentExecutionPort execution,CollectNeutralPlaceImagesUseCase images) {
        this(jobs,results,transactions,authority,execution,images,NeutralEnrichmentObserver.noop());
    }
    public ConsumeNeutralEnrichmentService(NeutralEnrichmentJobPort jobs,NeutralEnrichmentResultPort results,
            NeutralEnrichmentTransactions transactions,NeutralEnrichmentAuthority authority,
            NeutralEnrichmentExecutionPort execution,CollectNeutralPlaceImagesUseCase images,NeutralEnrichmentObserver observer) {
        this(jobs,results,transactions,authority,execution,images,observer,NeutralEnrichmentUsageCostPort.unknown());
    }
    public ConsumeNeutralEnrichmentService(NeutralEnrichmentJobPort jobs,NeutralEnrichmentResultPort results,
            NeutralEnrichmentTransactions transactions,NeutralEnrichmentAuthority authority,
            NeutralEnrichmentExecutionPort execution,CollectNeutralPlaceImagesUseCase images,NeutralEnrichmentObserver observer,
            NeutralEnrichmentUsageCostPort usageCost){
        this.usageCost=Objects.requireNonNull(usageCost);this.observer=NeutralEnrichmentObserver.safe(observer);
        this.jobs=jobs;this.results=results;this.transactions=transactions;this.authority=authority;this.execution=execution;this.images=images;
    }
    @Override public Consumption consume(Request request) {
        if(!NEUTRAL.equals(request.profile()))return Consumption.reject();
        NeutralEnrichmentJob claimed=null;
        try {
            var found=transactions.read(()->jobs.find(request.jobId(),false));
            if(found.isEmpty())return Consumption.ack();
            if(!found.get().requestedAt().equals(request.requestedAt()))return Consumption.reject();
            var selected=found.get();
            if(selected.terminal())return terminal(selected);
            var start=transactions.write(()->{
                var check=authority.check(selected,true);
                var current=jobs.find(selected.id(),true).orElseThrow();
                if(current.terminal())return new Start(current,false);
                if(current.status()==Status.PROCESSING) {
                    if(jobs.databaseNow().isBefore(current.processingUntil()))return new Start(current,false);
                    current=recoverOrSettle(current,check);
                    if(current.terminal()||current.status()==Status.PROCESSING)return new Start(current,false);
                }
                var claimedJob=jobs.claimDue(current.id(),UUID.randomUUID(),UUID.randomUUID());
                return new Start(claimedJob.orElse(current),claimedJob.isPresent());
            });
            var claim=start.job();
            if(claim.terminal())return terminal(claim);
            if(!start.claimed())
                return hold(claim);
            claimed=claim;
            var initial=transactions.read(()->authority.check(claim,false));
            if(!initial.allowed())return finish(claim,empty(Status.SKIPPED,initial.reason(),null));
            Duration budget=transactions.read(()->Duration.between(jobs.databaseNow(),claim.processingUntil()).minusSeconds(6));
            if(budget.isNegative()||budget.isZero())return finish(claim,empty(Status.FAILED,Reason.DEADLINE,transactions.read(jobs::databaseNow)));
            var original=initial.input();
            var target=new Target(original.name(),original.roadAddress(),original.lotAddress(),original.category(),transactions.read(jobs::databaseNow));
            var matcher=BRANCH.matcher(target.name());String branch=matcher.find()&&matcher.start(1)>0?matcher.group(1):null;
            try(var session=execution.open(budget)) {
                var control=new NeutralEnrichmentCallControl(claim,jobs,transactions,authority,session,budget,observer,usageCost);
                try(var run=session.execute(new MapFirstSourceSelection.TargetProfile(target,branch),control,claim.pins())) {
                    if(Thread.currentThread().isInterrupted()||session.cancelled())return hold(claim);
                    var committed=finish(claim,run.information());
                    if(committed.outcome()!=Outcome.ACK)return committed;
                    // From here onward the immutable text result is complete; no image failure can reschedule it.
                    var terminal=transactions.read(()->jobs.find(claim.id(),false)).orElseThrow();
                    if(terminal.status()!=Status.SKIPPED)collectImages(terminal,run.images());
                    return terminal(terminal);
                }
            }
        } catch(NeutralEnrichmentCallAccess.Stopped stopped) {
            if(claimed==null)return Consumption.hold(HoldReason.UNEXPECTED_INTERNAL);
            try {return finish(claimed,empty(stopped.hardStop()?Status.SKIPPED:Status.FAILED,stopped.reason(),
                    stopped.hardStop()?null:transactions.read(jobs::databaseNow)));}
            catch(RuntimeException unavailable){return hold(claimed);}
        } catch(RuntimeException unavailable) {
            return claimed==null?Consumption.hold(HoldReason.DATABASE_NOT_READY):hold(claimed);
        }
    }
    private record TerminalCommit(boolean saved,Status status,Reason reason) {}
    private record Start(NeutralEnrichmentJob job,boolean claimed) {}
    private Consumption finish(NeutralEnrichmentJob job,NeutralEnrichmentResult result) {
        if(Thread.currentThread().isInterrupted())return hold(job);
        var committed=transactions.write(()->{
            var check=authority.check(job,true);
            var terminal=check.allowed()?result:empty(Status.SKIPPED,check.reason(),null);
            if(check.allowed()&&!NeutralEnrichmentProjectionRights.permits(terminal,
                    jobs.sourceUses(job.id()).stream().map(NeutralEnrichmentSourceUse::profile).toList(),jobs.databaseNow()))
                terminal=empty(Status.SKIPPED,Reason.CAPABILITY_EXPIRED,null);
            boolean saved=results.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),terminal);
            if(saved&&recommendation!=null)recommendation.refresh(job);
            return new TerminalCommit(saved,terminal.status(),terminal.reason());
        });
        if(committed.saved())observer.forParser(job.pins().parserVersion()).terminal(committed.status(),committed.reason());
        return committed.saved()?Consumption.ack():hold(job);
    }
    private NeutralEnrichmentJob recoverOrSettle(NeutralEnrichmentJob current,NeutralEnrichmentAuthority.Check check) {
        Reason reason=!check.allowed()?check.reason():current.attemptCount()>=3?Reason.ATTEMPT_EXHAUSTED:null;
        if(reason==null){
            var recovery=recoveryPlan(current,check);
            if(recovery.viable())return jobs.recoverExpired(current.id()).orElse(current);
            reason=recovery.reason();
        }
        var value=empty(check.allowed()?Status.FAILED:Status.SKIPPED,reason,check.allowed()?jobs.databaseNow():null);
        if(!jobs.settleExpired(current.id(),UUID.randomUUID(),value))return current;
        if(recommendation!=null)recommendation.refresh(current);
        return jobs.find(current.id(),false).orElseThrow();
    }
    private record RecoveryPlan(boolean viable,Reason reason){}
    private RecoveryPlan recoveryPlan(NeutralEnrichmentJob job,NeutralEnrichmentAuthority.Check check) {
        var input=check.input();String address=input.roadAddress()!=null&&!input.roadAddress().isBlank()?"roadAddress":"lotAddress";
        if(!input.permitsQuery(Set.of("name",address)))return new RecoveryPlan(false,spentReason(job));
        if(NeutralEnrichmentCallControl.invalidPaidUpperBound(job))return new RecoveryPlan(false,Reason.BUDGET_EXHAUSTED);
        boolean budgetBlocked=false;
        for(var op:List.of(Operation.NAVER_DIRECT_HTTP,Operation.TAVILY_SEARCH)) {
            if(job.calls().stream().anyMatch(c->c.operation()==op)||!execution.available(op))continue;
            var profile=job.pins().profile(op==Operation.NAVER_DIRECT_HTTP?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB).orElse(null);
            if(profile==null||!authority.current(profile,jobs.databaseNow()))continue;
            var material=Map.of(profile.source(),Set.of("name","address"));
            var query=op==Operation.NAVER_DIRECT_HTTP?Set.of("name","address"):Set.of("name","address","missingFields");
            if(!new NeutralEnrichmentDispatch(op,material,query,Set.of(),Set.of()).permits(Map.of(profile.source(),profile),jobs.databaseNow()))continue;
            if(job.calls().size()>=16){budgetBlocked=true;continue;}
            if(!op.paid())return new RecoveryPlan(true,null);
            var used=job.calls().stream().map(NeutralEnrichmentCall::accountedUsd).reduce(java.math.BigDecimal.ZERO,java.math.BigDecimal::add);
            if(jobs.databaseNow().isBefore(job.pins().budget().validUntil())
                    &&used.add(job.pins().budget().maxDispatchUsd().get(op)).compareTo(job.pins().budget().jobMaxUsd())<=0)return new RecoveryPlan(true,null);
            budgetBlocked=true;
        }
        return new RecoveryPlan(false,budgetBlocked?Reason.BUDGET_EXHAUSTED:spentReason(job));
    }
    private Reason spentReason(NeutralEnrichmentJob job) {
        if(NeutralEnrichmentCallControl.invalidPaidUpperBound(job))return Reason.BUDGET_EXHAUSTED;
        if(job.calls().isEmpty())return Reason.DEADLINE;
        return switch(job.calls().getLast().outcome()) {
            case SUCCEEDED -> Reason.INTERNAL_FAILURE;
            case INVALID_OUTPUT,RESPONSE_TOO_LARGE -> Reason.SOURCE_INCOMPLETE;
            case POLICY_REJECTED -> Reason.ACCESS_BLOCKED;
            default -> Reason.PROVIDER_UNAVAILABLE;
        };
    }
    @Override public HoldResolution reconcile(HoldState state) {
        if(!NEUTRAL.equals(state.profile()))return HoldResolution.resolved(HoldResolution.Status.REJECT_NO_REQUEUE);
        try {
            var found=transactions.read(()->jobs.find(state.jobId(),false));
            if(found.isEmpty())return HoldResolution.resolved(HoldResolution.Status.ACK);
            var job=found.get();
            if(job.terminal())return terminal(job).outcome()==Outcome.ACK?HoldResolution.resolved(HoldResolution.Status.ACK):HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE);
            if(job.status()==Status.PROCESSING && !transactions.read(jobs::databaseNow).isBefore(job.processingUntil())) {
                var recovered=transactions.write(()->{
                    var check=authority.check(job,true);var locked=jobs.find(job.id(),true).orElseThrow();
                    return locked.status()==Status.PROCESSING&&!jobs.databaseNow().isBefore(locked.processingUntil())?recoverOrSettle(locked,check):locked;
                });
                if(recovered.terminal())return HoldResolution.resolved(HoldResolution.Status.ACK);
            }
            return HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE);
        } catch(RuntimeException unavailable){return HoldResolution.retry(HoldReason.DATABASE_NOT_READY);}
    }
    private Consumption terminal(NeutralEnrichmentJob job) {
        if(images==null)return Consumption.ack();
        return images.reconcile(job.scope().ownerId(),job.scope().dataEpoch(),job.scope().ownerBindingId(),job.id())?Consumption.ack():hold(job);
    }
    private static Consumption hold(NeutralEnrichmentJob job) {
        return job.processingFence()>0?Consumption.hold(HoldReason.DATABASE_NOT_READY,
            new HoldState(job.id(),job.processingFence(),job.processingToken(),job.processingToken()==null?HoldState.Kind.RETRY_PUBLISH_UPDATE:HoldState.Kind.FINAL_WRITE,NEUTRAL))
            :Consumption.hold(HoldReason.DATABASE_NOT_READY);
    }
    private void collectImages(NeutralEnrichmentJob job,NaverDirectImageCandidates.Selection selected) {
        if(images==null)return;
        var uses=transactions.read(()->jobs.sourceUses(job.id()));
        var candidates=new ArrayList<CollectNeutralPlaceImagesUseCase.Candidate>();
        for(var candidate:selected.candidates()) {
            Source source=candidate.source()==NaverDirectImageCandidates.Source.NAVER?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB;
            var use=uses.stream().filter(u->u.profile().source()==source).findFirst().orElse(null);
            if(use!=null)candidates.add(new CollectNeutralPlaceImagesUseCase.Candidate(candidate.url(),use.id(),candidate.ordinal(),candidate.origin(),candidate.pageDigest()));
        }
        var scope=job.scope();
        try(var request=new CollectNeutralPlaceImagesUseCase.Request(scope.ownerId(),scope.dataEpoch(),scope.ownerBindingId(),job.id(),candidates)) {
            images.collect(request,(remaining,sourceIds)->{
                if(remaining.isNegative()||remaining.isZero()||Thread.currentThread().isInterrupted())throw new CollectNeutralPlaceImagesUseCase.Stop(CollectNeutralPlaceImagesUseCase.StopReason.CANCELLED);
                transactions.write(()->{
                    var check=authority.check(job,true);
                    if(!check.allowed())throw new CollectNeutralPlaceImagesUseCase.Stop(check.reason()==Reason.CAPABILITY_EXPIRED
                        ?CollectNeutralPlaceImagesUseCase.StopReason.CAPABILITY_EXPIRED:CollectNeutralPlaceImagesUseCase.StopReason.STALE_TARGET);
                    var current=jobs.find(job.id(),true).orElseThrow();
                    if(!current.terminal()||current.status()==Status.SKIPPED)throw new CollectNeutralPlaceImagesUseCase.Stop(CollectNeutralPlaceImagesUseCase.StopReason.STALE_TARGET);
                    for(UUID id:sourceIds) {
                        var use=uses.stream().filter(u->u.id().equals(id)).findFirst().orElseThrow();var profile=use.profile();
                        if(!profile.permits(Capability.FETCH_IMAGE,List.of("photoCandidates"),jobs.databaseNow())
                                ||!profile.permits(Capability.PERSIST_IMAGE,List.of("photoCandidates"),jobs.databaseNow())
                                ||sourceIds.size()>1&&!profile.capabilities().contains(Capability.COMBINE_SOURCES))
                            throw new CollectNeutralPlaceImagesUseCase.Stop(CollectNeutralPlaceImagesUseCase.StopReason.CAPABILITY_EXPIRED);
                    }
                    return null;
                });
            });
        }
    }
}
