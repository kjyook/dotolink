package com.pinpop.placeenrichment.application.service.consumer;

import java.time.*;
import java.util.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason;

/** A committed UNKNOWN consumes the job's slot even if dispatch subsequently loses authority. */
public final class NeutralEnrichmentCallControl implements NeutralEnrichmentCallAccess {
    private final NeutralEnrichmentJob claimed;
    private final NeutralEnrichmentJobPort jobs;
    private final NeutralEnrichmentTransactions transactions;
    private final NeutralEnrichmentAuthority authority;
    private final NeutralEnrichmentExecutionPort.Session session;
    private final long deadline;
    private final NeutralEnrichmentObserver observer;
    private final NeutralEnrichmentUsageCostPort usageCost;
    public NeutralEnrichmentCallControl(NeutralEnrichmentJob claimed,NeutralEnrichmentJobPort jobs,
            NeutralEnrichmentTransactions transactions,NeutralEnrichmentAuthority authority,
            NeutralEnrichmentExecutionPort.Session session,Duration providerBudget) {
        this(claimed,jobs,transactions,authority,session,providerBudget,NeutralEnrichmentObserver.noop());
    }
    public NeutralEnrichmentCallControl(NeutralEnrichmentJob claimed,NeutralEnrichmentJobPort jobs,
            NeutralEnrichmentTransactions transactions,NeutralEnrichmentAuthority authority,
            NeutralEnrichmentExecutionPort.Session session,Duration providerBudget,NeutralEnrichmentObserver observer) {
        this(claimed,jobs,transactions,authority,session,providerBudget,observer,NeutralEnrichmentUsageCostPort.unknown());
    }
    public NeutralEnrichmentCallControl(NeutralEnrichmentJob claimed,NeutralEnrichmentJobPort jobs,
            NeutralEnrichmentTransactions transactions,NeutralEnrichmentAuthority authority,
            NeutralEnrichmentExecutionPort.Session session,Duration providerBudget,NeutralEnrichmentObserver observer,
            NeutralEnrichmentUsageCostPort usageCost){
        this.usageCost=Objects.requireNonNull(usageCost);this.observer=NeutralEnrichmentObserver.safe(observer).forParser(claimed.pins().parserVersion());
        this.claimed=claimed;this.jobs=jobs;this.transactions=transactions;this.authority=authority;this.session=session;
        this.deadline=System.nanoTime()+Math.max(0,providerBudget.toNanos());
    }
    @Override public NeutralEnrichmentObserver observer(){return observer;}
    @Override public Instant now() { return transactions.read(jobs::databaseNow); }
    @Override public Duration remaining(Duration maximum) {
        check();long nanos=Math.min(maximum.toNanos(),deadline-System.nanoTime());
        if(nanos<=0)throw new Stopped(Reason.DEADLINE,false);return Duration.ofNanos(nanos);
    }
    private void time() {
        if(Thread.currentThread().isInterrupted() || session.cancelled())throw new NeutralEnrichmentExecutionPort.Interrupted();
        if(deadline-System.nanoTime()<=0)throw new Stopped(Reason.DEADLINE,false);
    }
    @Override public void check() { time();transactions.read(()->{checked(false);return null;});time(); }
    private NeutralEnrichmentAuthority.Check checked(boolean lock) {
        var check=authority.check(claimed,lock);
        if(!check.allowed())throw new Stopped(check.reason(),true);
        var current=jobs.find(claimed.id(),lock).orElseThrow(NeutralEnrichmentExecutionPort.Interrupted::new);
        if(!current.owns(claimed.processingFence(),claimed.processingToken(),jobs.databaseNow()))throw new NeutralEnrichmentExecutionPort.Interrupted();
        return check;
    }
    @Override public Optional<EnrichmentSourceProfile> profile(Source source) {
        return transactions.read(()->claimed.pins().profile(source).filter(p->authority.current(p,jobs.databaseNow())));
    }
    @Override public boolean inputPermitsQuery(Set<String> fields) {
        return transactions.read(()->checked(false).input().permitsQuery(fields));
    }
    @Override public boolean inputPermitsModel(Set<String> fields) {
        return transactions.read(()->checked(false).input().permitsModel(fields));
    }
    @Override public boolean available(Operation operation) {
        if(!session.available(operation))return false;
        return transactions.read(()->{
            checked(false);var job=jobs.find(claimed.id(),false).orElseThrow();
            if(job.calls().size()>=16 || count(job,operation)>=operation.maxDispatch())return false;
            if(!operation.paid())return true;
            if(invalidPaidUpperBound(job))return false;
            if(!jobs.databaseNow().isBefore(job.pins().budget().validUntil()))return false;
            var used=job.calls().stream().map(NeutralEnrichmentCall::accountedUsd).reduce(java.math.BigDecimal.ZERO,java.math.BigDecimal::add);
            return used.add(job.pins().budget().maxDispatchUsd().get(operation)).compareTo(job.pins().budget().jobMaxUsd())<=0;
        });
    }
    @Override public Reason unavailableReason(Operation operation) {
        if(!session.available(operation))return Reason.PROVIDER_UNAVAILABLE;
        return transactions.read(()->{
            var job=jobs.find(claimed.id(),false).orElseThrow(NeutralEnrichmentExecutionPort.Interrupted::new);
            if(operation.paid()&&invalidPaidUpperBound(job))return Reason.BUDGET_EXHAUSTED;
            if(count(job,operation)>0) {
                var last=job.calls().stream().filter(c->c.operation()==operation).reduce((a,b)->b).orElseThrow();
                return switch(last.outcome()) {
                    case POLICY_REJECTED -> Reason.ACCESS_BLOCKED;
                    case INVALID_OUTPUT,RESPONSE_TOO_LARGE -> Reason.SOURCE_INCOMPLETE;
                    default -> Reason.PROVIDER_UNAVAILABLE;
                };
            }
            return Reason.BUDGET_EXHAUSTED;
        });
    }
    // Provider MISCONFIGURED reports zero sends. A neutral paid call with one send marks
    // a confirmed invalid configured upper bound; its usage remains durable across recovery.
    static boolean invalidPaidUpperBound(NeutralEnrichmentJob job) {
        return job.calls().stream().anyMatch(call->call.operation().paid()&&call.outcome()==Outcome.MISCONFIGURED
            &&Objects.equals(call.actualCallCount(),1));
    }
    private static long count(NeutralEnrichmentJob job,Operation op) {return job.calls().stream().filter(c->c.operation()==op).count();}
    private void authorize(NeutralEnrichmentDispatch request,boolean lock) {
        if(request.purpose()!=NeutralEnrichmentDispatch.Purpose.LEGACY
                && !NaverParserVersion.fromPin(claimed.pins().parserVersion()).joint())
            throw new IllegalArgumentException("joint request requires a persisted v3 job");
        var current=checked(lock);Instant now=jobs.databaseNow();
        if(request.operation().paid()&&invalidPaidUpperBound(jobs.find(claimed.id(),lock).orElseThrow()))
            throw new Stopped(Reason.BUDGET_EXHAUSTED,false);
        var profiles=new EnumMap<Source,EnrichmentSourceProfile>(Source.class);
        for(var pin:claimed.pins().prospectiveAuthorizations())if(authority.current(pin,now))profiles.put(pin.source(),pin);
        if(!request.permits(profiles,now))throw new Stopped(Reason.CAPABILITY_EXPIRED,false);
        String address=current.input().roadAddress()!=null && !current.input().roadAddress().isBlank()?"roadAddress":"lotAddress";
        if(request.queryFields().contains("name") && !current.input().permitsQuery(Set.of("name",address)))
            throw new Stopped(Reason.CAPABILITY_EXPIRED,request.operation()==Operation.NAVER_DIRECT_HTTP);
        if(!request.inputModelFields().isEmpty()) {
            var fields=new HashSet<>(request.inputModelFields());if(fields.remove("address"))fields.add(address);
            if(!current.input().permitsModel(fields))throw new Stopped(Reason.CAPABILITY_EXPIRED,false);
        }
    }
    private java.math.BigDecimal calculatedUsd(NeutralEnrichmentCall pin,Observation value){
        if(!Objects.equals(value.actualCallCount(),1))return null;
        try{
            return usageCost.actualUsd(claimed.pins().budget().priceRevision(),claimed.requestedAt(),pin.operation(),value)
                .filter(amount->amount.signum()>=0).orElse(null);
        }catch(RuntimeException unavailable){return null;}
    }
    @Override public Reservation reserve(NeutralEnrichmentDispatch request) {
        time();
        var reserved=transactions.write(()->{
            authorize(request,true);
            if(request.purpose()==NeutralEnrichmentDispatch.Purpose.JOINT_NAVER
                    && count(jobs.find(claimed.id(),true).orElseThrow(),Operation.MODEL_MAP)>0)
                throw new Stopped(Reason.BUDGET_EXHAUSTED,false);
            var sources=request.operation().model()?request.materialFields().keySet():Set.of(
                request.operation()==Operation.NAVER_DIRECT_HTTP?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB);
            return jobs.reserveCall(claimed.id(),claimed.processingFence(),claimed.processingToken(),request.operation(),
                sources.stream().sorted().map(source->claimed.pins().profile(source).orElseThrow()).toList());
        });
        if(reserved.status()!=NeutralEnrichmentJobPort.ReservationStatus.RESERVED)throw switch(reserved.status()) {
            case FENCE_LOST -> new NeutralEnrichmentExecutionPort.Interrupted();
            case CAPABILITY_EXPIRED -> new Stopped(Reason.CAPABILITY_EXPIRED,true);
            default -> new Stopped(Reason.BUDGET_EXHAUSTED,false);
        };
        // The transaction has committed before any stage admission or provider send.
        return new Reservation() {
            private NeutralEnrichmentExecutionPort.Permit permit;
            private boolean closed,completed,dispatched,measured;
            private final long started=System.nanoTime();
            @Override public void beforeDispatch() {
                if(closed)throw new IllegalStateException("closed neutral call");time();
                if(permit==null)permit=session.stage(request.operation());
                transactions.write(()->{authorize(request,true);return null;});time();
                if(!dispatched){permit.dispatched();dispatched=true;}
            }
            @Override public void complete(Observation value) {
                if(closed||completed)throw new IllegalStateException("neutral call already completed");
                // UNKNOWN stays unchanged; no fabricated zero-cost result from missing usage.
                var pin=reserved.call();
                var amount=value.outcome()==Outcome.UNKNOWN?null:calculatedUsd(pin,value);
                boolean invalidBound=amount!=null&&amount.compareTo(pin.reservedUsd())>0;
                var outcome=invalidBound?Outcome.MISCONFIGURED:value.outcome();
                if(!measured){observer.call(request.operation(),invalidBound?new Observation(outcome,value.durationMillis(),
                    value.actualCallCount(),value.tavilyCredits(),value.promptTokens(),value.outputTokens(),value.totalTokens(),
                    value.thinkingTokens(),value.physicalGets(),value.wireBytes(),value.decodedBytes()):value,pin.reservedUsd());measured=true;}
                if(value.outcome()==Outcome.UNKNOWN)return;
                var observed=new NeutralEnrichmentCall(pin.operation(),pin.ordinal(),outcome,value.durationMillis(),
                    value.actualCallCount(),value.tavilyCredits(),value.promptTokens(),value.outputTokens(),value.totalTokens(),
                    value.thinkingTokens(),pin.reservedUsd(),invalidBound||amount!=null&&amount.scale()>12?null:amount,pin.sourceUseIds());
                boolean saved=transactions.write(()->{
                    authority.check(claimed,true); // lock order also on usage-only settlement
                    return jobs.completeCall(claimed.id(),claimed.processingFence(),claimed.processingToken(),observed);
                });
                if(!saved)throw new NeutralEnrichmentExecutionPort.Interrupted();completed=true;
                if(permit!=null)permit.complete(value.outcome().name());
            }
            @Override public void close() {if(!closed){closed=true;try{if(!measured)observer.call(request.operation(),new Observation(Outcome.UNKNOWN,Math.min(240000,Duration.ofNanos(System.nanoTime()-started).toMillis()),null,null,null,null,null,null,0,0,0),reserved.call().reservedUsd());}finally{if(permit!=null)permit.close();}}}
        };
    }
}
