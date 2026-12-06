package com.pinpop.savedplacecard.application.service.enrichmentintent;

import com.pinpop.savedplacecard.application.port.in.enrichmentintent.*;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry.*;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.function.*;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.Status;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.Code;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.Rejected;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.JobState;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore.State;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore.Reason;

/** Card transaction owns intent creation. A separate Worker drains only DB admission and exact outcomes. */
public final class EnrichmentIntentService implements EnrichmentIntentUseCase, DrainEnrichmentIntentsUseCase {
    private final EnrichmentIntentStore store;
    private final NeutralPlacePersistenceStore cards;
    private final NeutralPlaceTransactions transactions;
    private final NeutralPlaceAccessUseCase access;
    private final TryScheduleSharedEnrichmentUseCase scheduler;
    private final ReadSharedEnrichmentJobOutcomesUseCase outcomes;
    private final BooleanSupplier producer, reads, drainer;
    private final LongSupplier nanos;
    private final DoubleSupplier jitter;
    private final EnrichmentIntentTelemetry telemetry;
    private BooleanSupplier deferredProduction=()->false;
    public EnrichmentIntentService withDeferredProduction(BooleanSupplier enabled) { deferredProduction=Objects.requireNonNull(enabled);return this; }
    public boolean deferredProductionEnabled() { return deferredProduction.getAsBoolean(); }
    private BooleanSupplier sharedRetryEnabled = () -> false;
    public EnrichmentIntentService withSharedRetry(BooleanSupplier enabled) {
        sharedRetryEnabled = Objects.requireNonNull(enabled);
        return this;
    }
    private int nextLane;
    public EnrichmentIntentService(EnrichmentIntentStore store, NeutralPlacePersistenceStore cards,
            NeutralPlaceTransactions transactions, NeutralPlaceAccessUseCase access, TryScheduleSharedEnrichmentUseCase scheduler,
            ReadSharedEnrichmentJobOutcomesUseCase outcomes, BooleanSupplier producer, BooleanSupplier reads, BooleanSupplier drainer,
            LongSupplier nanos, DoubleSupplier jitter) {
        this(store,cards,transactions,access,scheduler,outcomes,producer,reads,drainer,nanos,jitter,EnrichmentIntentTelemetry.noop());
    }
    public EnrichmentIntentService(EnrichmentIntentStore store, NeutralPlacePersistenceStore cards,
            NeutralPlaceTransactions transactions, NeutralPlaceAccessUseCase access, TryScheduleSharedEnrichmentUseCase scheduler,
            ReadSharedEnrichmentJobOutcomesUseCase outcomes, BooleanSupplier producer, BooleanSupplier reads, BooleanSupplier drainer,
            LongSupplier nanos, DoubleSupplier jitter, EnrichmentIntentTelemetry telemetry) {
        this.store=store;this.cards=cards;this.transactions=transactions;this.access=access;this.scheduler=scheduler;this.outcomes=outcomes;
        this.producer=producer;this.reads=reads;this.drainer=drainer;this.nanos=nanos;this.jitter=jitter;
        this.telemetry=EnrichmentIntentTelemetry.safe(telemetry);
    }
    public boolean available() { return (producer.getAsBoolean()||deferredProductionEnabled()) && store.ready(); }
    public void cancelPending(UUID owner,UUID card){if(store.ready())store.cancelPending(owner,card);}
    public void recordSaved(UUID owner,UUID epoch,UUID card,UUID publicPlace,String digest,Instant rightsDeadline) {
        if(!available())throw new Rejected(Code.UNAVAILABLE);
        recordSaved(owner, epoch, card, publicPlace, digest, rightsDeadline, deferredProductionEnabled());
    }
    @Override
    public void recordAutomaticSave(UUID owner, UUID epoch, UUID card, UUID publicPlace,
            String digest, Instant rightsDeadline) {
        if (!drainer.getAsBoolean() || !store.ready()) throw new Rejected(Code.UNAVAILABLE);
        recordSaved(owner, epoch, card, publicPlace, digest, rightsDeadline, true);
    }
    private void recordSaved(UUID owner, UUID epoch, UUID card, UUID publicPlace,
            String digest, Instant rightsDeadline, boolean deferred) {
        // Existing row saves hold the owner lock. A duplicate never refreshes generation or TTL.
        if (store.find(owner, card, epoch, true).isPresent()) return;
        Instant now = store.now();
        if (!now.isBefore(rightsDeadline)) throw new Rejected(Code.ACCESS_DENIED);
        var created = fresh(UUID.randomUUID(), owner, card, epoch, publicPlace, 1, digest,
                now, rightsDeadline, store.waitingCapacity(owner), deferred);
        store.insert(created);recordTransition(null,created,now);
    }
    /** The Bookmark worker holds the same owner lock as a normal card save. */
    public boolean tryRecordVerifiedBookmark(UUID owner, UUID epoch, UUID card, UUID publicPlace, String digest, Instant rightsDeadline) {
        if (!drainer.getAsBoolean() || !store.ready()) return false;
        if (store.find(owner, card, epoch, true).isPresent()) return true;
        Instant now = store.now();
        if (!now.isBefore(rightsDeadline) || !store.waitingCapacity(owner)) return false;
        var created = fresh(UUID.randomUUID(), owner, card, epoch, publicPlace, 1, digest, now, rightsDeadline, true, true);
        store.insert(created);
        recordTransition(null, created, now);
        return true;
    }
    public List<Status> query(UUID owner,List<UUID> ids,long deadline) {
        return queryDeferred(owner,ids,deadline).stream().map(DeferredStatus::status).toList();
    }
    public List<DeferredStatus> queryDeferred(UUID owner,List<UUID> ids,long deadline) {
        if(owner==null||ids==null||ids.isEmpty()||ids.size()>50||ids.stream().anyMatch(Objects::isNull)||new HashSet<>(ids).size()!=ids.size())throw new Rejected(Code.REQUEST_INVALID);
        return guarded(Operation.QUERY,()->transactions.read(deadline,()->{
            if(!reads.getAsBoolean()||!store.ready())throw new Rejected(Code.UNAVAILABLE);
            UUID epoch=access.readableState(owner).dataEpoch();
            // All-card authorization completes before reading any private intent or job outcome.
            for(UUID id:ids)authorize(owner,id,epoch,false);
            Instant now=store.now();var current=new ArrayList<Intent>();
            for(UUID id:ids)current.add(store.find(owner,id,epoch,false).orElse(null));
            var links=current.stream().filter(Objects::nonNull).map(Intent::job).filter(Objects::nonNull).map(EnrichmentIntentService::link).distinct().toList();
            var observed=new HashMap<ReadSharedEnrichmentJobOutcomesUseCase.Link,ReadSharedEnrichmentJobOutcomesUseCase.Outcome>();
            if(!links.isEmpty())for(var o:outcomes.read(links))observed.put(o.link(),o);
            var result=new ArrayList<DeferredStatus>();
            for(int n=0;n<ids.size();n++) {
                var i=current.get(n);
                var currentIntent=i==null?null:i.job()==null?withoutLink(i,now):observe(i,observed.get(link(i.job())),now);
                result.add(view(ids.get(n),currentIntent,now));
            }
            return List.copyOf(result);
        }));
    }
    public void requestRefresh(UUID owner,UUID card,String key,long deadline){
        guarded(Operation.RETRY,()->transactions.write(deadline,()->{
            if(!deferredProductionEnabled()||!available())throw new Rejected(Code.UNAVAILABLE);
            store.lockOwner(owner);UUID epoch=access.state(owner).dataEpoch();Instant rights=authorize(owner,card,epoch,true);
            var current=store.find(owner,card,epoch,true);
            if(current.isEmpty()){
                var saved=cards.cardById(owner,card).orElseThrow(()->new Rejected(Code.NOT_FOUND));
                String digest=HexFormat.of().formatHex(hash("pinpop.intent-refresh.v2\n"+card+"\n"+key));
                var created=fresh(UUID.randomUUID(),owner,card,epoch,saved.wirePlaceId(),1,digest,store.now(),rights,store.waitingCapacity(owner)).withRequestKind("REFRESH");
                store.insert(created);recordTransition(null,created,created.firstAcceptedAt());
            }else retryObserved(owner,card,current.get().generation(),key,deadline,true);
            return true;
        }));
    }
    public Status retry(UUID owner,UUID card,long expected,String key,long deadline) {
        try { return retryObserved(owner,card,expected,key,deadline,false); }
        catch(Rejected rejected) { telemetry.retry(Retry.REJECTED,RetryReason.valueOf(rejected.code().name()));throw rejected; }
    }
    private Status retryObserved(UUID owner,UUID card,long expected,String key,long deadline,boolean explicitRefresh) {
        if(owner==null||card==null||expected<0||key==null||!key.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw new Rejected(Code.REQUEST_INVALID);
        byte[] keyHash=hash("pinpop.enrichment-retry-key.v1\n"+key),bodyHash=hash("pinpop.enrichment-retry.v1\n"+owner+"\n"+card+"\n"+expected);
        return guarded(Operation.RETRY,()->transactions.write(deadline,()->{
            boolean legacyEnabled = producer.getAsBoolean() || deferredProductionEnabled();
            boolean sharedRetry = !explicitRefresh && sharedRetryEnabled.getAsBoolean();
            if (!(legacyEnabled || sharedRetry) || !store.ready()) throw new Rejected(Code.UNAVAILABLE);
            store.lockOwner(owner);UUID epoch=access.state(owner).dataEpoch();Instant rightsDeadline=authorize(owner,card,epoch,true);Instant now=store.now();
            if (!legacyEnabled && store.find(owner, card, epoch, true).filter(Intent::deferredPolicy).isEmpty())
                throw new Rejected(Code.UNAVAILABLE);
            var replay=store.retryReceipt(owner,card,keyHash);
            if(replay.isPresent()) {
                var r=replay.get();if(!epoch.equals(r.epoch()))throw new Rejected(Code.EPOCH_CHANGED);
                if(!now.isBefore(r.expiresAt())||!MessageDigest.isEqual(bodyHash,r.bodyDigest()))throw new Rejected(Code.IDEMPOTENCY_CONFLICT);
                telemetry.retry(Retry.REPLAY,null);return exposed(r.response());
            }
            var claimed=store.findForRetry(owner,card,epoch).orElseThrow(()->new Rejected(Code.GENERATION_CONFLICT));
            var old=claimed.intent();
            if(old.generation()!=expected)throw new Rejected(Code.GENERATION_CONFLICT);
            var outcome=old.job()==null?null:one(old);
            var current=old.job()==null?withoutLink(old,now):observe(old,outcome,now);
            observeImageTiming(old,outcome,claimed.admission());
            if(current.waiting()||current.state()==EnrichmentIntentStore.State.ADMITTED||current.state()==EnrichmentIntentStore.State.SATISFIED&&!explicitRefresh) {
                var response=status(current,now);store.replace(old,unclaimed(current,now));
                store.recordRetry(owner,epoch,keyHash,bodyHash,stored(response),false,now);
                recordTransition(old,current,now);telemetry.retry(Retry.REUSED,null);return response;
            }
            if(current.unresolved()||current.reason()==EnrichmentIntentStore.Reason.JOB_UNKNOWN||current.state()==EnrichmentIntentStore.State.BLOCKED||current.state()==EnrichmentIntentStore.State.CANCELLED)
                throw new Rejected(Code.ACCESS_DENIED);
            if(current.state()!=EnrichmentIntentStore.State.NOT_QUEUED&&current.state()!=EnrichmentIntentStore.State.EXPIRED&&current.state()!=EnrichmentIntentStore.State.FAILED&&!(explicitRefresh&&current.state()==EnrichmentIntentStore.State.SATISFIED))throw new Rejected(Code.GENERATION_CONFLICT);
            if(current.retryAfter()!=null&&now.isBefore(current.retryAfter()))throw rate(now,current.retryAfter());
            Instant limited=store.retryLimitedUntil(owner,now);if(limited!=null&&now.isBefore(limited))throw rate(now,limited);
            if(current.generation()==Long.MAX_VALUE)throw new Rejected(Code.GENERATION_CONFLICT);
            boolean deferred = deferredProductionEnabled() || !explicitRefresh && old.deferredPolicy();
            var fresh = fresh(old.id(), owner, card, epoch, old.publicPlace(), old.generation()+1,
                    old.digest(), now, rightsDeadline, true, deferred).withRequestKind(explicitRefresh?"REFRESH":current.requestKind());
            Intent updated;
            if(fresh.deferredPolicy()){
                // New generations share the same durable owner turn as ordinary saves.
                // The drainer rechecks cache/JOIN/policy/quota; HTTP retries cannot jump its queue.
                updated=store.waitingCapacity(owner)?fresh:changed(fresh,EnrichmentIntentStore.State.DEFERRED_CAPACITY,
                    EnrichmentIntentStore.Reason.BACKLOG_FULL,now,null,null,null,null,false,null,null,now);
            }else{
                var decision=scheduler.trySchedule(request(fresh));
                if(decision.state()==TryScheduleSharedEnrichmentUseCase.State.BLOCKED)throw new Rejected(Code.ACCESS_DENIED);
                if(decision.state()==TryScheduleSharedEnrichmentUseCase.State.DEFERRED
                        &&decision.reason()==TryScheduleSharedEnrichmentUseCase.Reason.READINESS_UNAVAILABLE
                        &&decision.retryAfter()!=null&&now.isBefore(decision.retryAfter()))throw rate(now,decision.retryAfter());
                updated=admission(fresh,decision,now);
                if(updated.state()==EnrichmentIntentStore.State.WAITING&&!store.waitingCapacity(owner))updated=changed(updated,
                    EnrichmentIntentStore.State.NOT_QUEUED,EnrichmentIntentStore.Reason.BACKLOG_FULL,null,null,null,null,null,false,null,null,now);
            }
            store.retainPriorJob(current);
            store.replace(old,updated);var response=status(updated,now);
            store.recordRetry(owner,epoch,keyHash,bodyHash,stored(response),true,now);
            recordTransition(old,current,now);recordTransition(null,updated,now);telemetry.retry(Retry.ACCEPTED,null);return response;
        }));
    }
    /** One single-process tick. Claim commits before acquiring the owner and shared admission locks. */
    public synchronized int tick() {
        if(!drainer.getAsBoolean()){telemetry.backlogUnavailable();return 0;}
        long deadline=nanos.getAsLong()+2_000_000_000L;int handled=0;
        try {
            if(!transactions.read(deadline,store::ready)){telemetry.backlogUnavailable();return 0;}
            observeBacklog(deadline);
            int emptyLanes=0;
            for(int scanned=0;handled<20&&scanned<80&&nanos.getAsLong()<deadline;scanned++) {
                Lane lane=Lane.values()[nextLane];nextLane=(nextLane+1)%Lane.values().length;
                if(lane==Lane.CLEANUP) {
                    int cleaned=transactions.write(deadline,()->store.cleanup(store.now(),1));
                    handled+=cleaned;emptyLanes=cleaned==0?emptyLanes+1:0;
                    if(emptyLanes>=Lane.values().length)break;
                    continue;
                }
                Optional<Claim> claim=transactions.write(deadline,()->store.claim(lane));
                if(claim.isEmpty()){if(++emptyLanes>=Lane.values().length)break;continue;}
                emptyLanes=0;
                Claim c=claim.get();handled++;
                try { transactions.write(deadline,()->{process(c);return true;}); }
                catch(RuntimeException unavailable) { telemetry.failure(Operation.DRAIN); /* The persisted lease still fences recovery. */ }
            }
        } catch(RuntimeException unavailable) { telemetry.failure(Operation.DRAIN);telemetry.backlogUnavailable(); }
        return handled;
    }
    private void observeBacklog(long deadline) {
        if(!telemetry.observesBacklog())return;
        // Share the existing two-second tick budget. Do not add a scrape-time query,
        // another poller, a new pool or enough work to starve the admission loop.
        if(deadline-nanos.getAsLong()<500_000_000L){telemetry.backlogUnavailable();return;}
        try {
            var observed=transactions.read(Math.min(deadline,nanos.getAsLong()+200_000_000L),store::backlog);
            if(observed.isPresent()){
                telemetry.backlog(observed.get());
            } else telemetry.backlogUnavailable();
        } catch(RuntimeException unavailable) {
            telemetry.failure(Operation.BACKLOG);telemetry.backlogUnavailable();
        }
    }
    private void recordTransition(Intent before,Intent after,Instant now) {
        if(before==null||before.state()!=after.state()||before.reason()!=after.reason()||before.unresolved()!=after.unresolved())
            telemetry.transition(after.state(),after.reason());
        var sinceAccepted=java.time.Duration.between(after.firstAcceptedAt(),now);
        long elapsed=Math.max(0,sinceAccepted.toMillis());
        if((before==null||before.waiting())
                &&(after.state()==EnrichmentIntentStore.State.ADMITTED||after.state()==EnrichmentIntentStore.State.SATISFIED)){
            telemetry.latency(Latency.ADMISSION,elapsed);
            telemetry.timing(Timing.INTENT_QUEUE,sinceAccepted);
        }
        if(completionConfirmed(after)&&(before==null||!completionConfirmed(before))){
            telemetry.latency(Latency.COMPLETION,elapsed);
            if(after.terminalAt()!=null)telemetry.timing(Timing.INTENT_TERMINAL,
                java.time.Duration.between(after.firstAcceptedAt(),after.terminalAt()));
        }
    }
    private static boolean completionConfirmed(Intent value) {
        return !value.unresolved()&&(value.state()==EnrichmentIntentStore.State.SATISFIED
                ||value.state()==EnrichmentIntentStore.State.FAILED);
    }
    private void process(Claim claim) {
        boolean activeOwner=store.lockDrainOwner(claim.owner());var found=store.claimedForDrain(claim);if(found.isEmpty())return;
        var old=found.get().intent();Instant now=store.now();Intent updated;
        if(old.job()!=null) {
            var outcome=one(old);
            updated=observe(old,outcome,now);
            observeImageTiming(old,outcome,found.get().admission());
            if(updated.terminalConfirmedAt()!=null&&!updated.unresolved()&&!now.isBefore(updated.terminalConfirmedAt().plusSeconds(604800)))
                updated=changed(updated,updated.state(),updated.reason(),null,updated.retryAfter(),null,updated.textStatus(),updated.imageStatus(),false,updated.terminalConfirmedAt(),now,now);
        } else if(!old.waiting())updated=old;
        else if(old.expired(now))updated=changed(old,old.deferredPolicy()?EnrichmentIntentStore.State.BLOCKED:EnrichmentIntentStore.State.EXPIRED,old.deferredPolicy()?EnrichmentIntentStore.Reason.ACCESS_DENIED:EnrichmentIntentStore.Reason.DEADLINE_EXCEEDED,null,null,null,null,null,false,null,null,now);
        else if(!activeOwner)updated=changed(old,EnrichmentIntentStore.State.BLOCKED,EnrichmentIntentStore.Reason.ACCESS_DENIED,null,null,null,null,null,false,null,null,now);
        else {
            try {
                UUID epoch=access.state(old.owner()).dataEpoch();
                if(!epoch.equals(old.epoch()))throw new Rejected(Code.EPOCH_CHANGED);
                authorize(old.owner(),old.card(),old.epoch(),true);
                updated=admission(old,scheduler.trySchedule(request(old)),now);
            } catch(Rejected denied) {
                updated=changed(old,denied.code()==Code.NOT_FOUND?EnrichmentIntentStore.State.CANCELLED:EnrichmentIntentStore.State.BLOCKED,
                        denied.code()==Code.NOT_FOUND?EnrichmentIntentStore.Reason.CARD_INACTIVE:denied.code()==Code.EPOCH_CHANGED?EnrichmentIntentStore.Reason.EPOCH_CHANGED:EnrichmentIntentStore.Reason.ACCESS_DENIED,null,null,null,null,null,false,null,null,now);
            } catch(NeutralPlaceAccessUseCase.Rejected denied) {
                if(denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_PRODUCER_UNAVAILABLE||denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE)
                    updated=deferred(old,EnrichmentIntentStore.Reason.READINESS_UNAVAILABLE,null,now);
                else updated=changed(old,EnrichmentIntentStore.State.BLOCKED,denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?EnrichmentIntentStore.Reason.EPOCH_CHANGED:EnrichmentIntentStore.Reason.ACCESS_DENIED,null,null,null,null,null,false,null,null,now);
            }
        }
        store.replace(old,unclaimed(updated,now));
        recordTransition(old,updated,now);
    }
    private void observeImageTiming(Intent intent,ReadSharedEnrichmentJobOutcomesUseCase.Outcome outcome,AdmissionEvidence admission){
        if(intent.terminalAt()!=null||outcome==null||outcome.terminalAt()==null||outcome.imagePublishedAt()==null||admission==null)return;
        var publishedAt=outcome.imagePublishedAt();
        // A leader cannot publish before its own admission commits. A JOIN in the
        // same DB-clock second has no durable ordering unless observed at admission.
        if(publishedAt.isAfter(admission.at())||admission.scheduled()&&publishedAt.equals(admission.at()))
            telemetry.timing(Timing.INTENT_IMAGE_READY,java.time.Duration.between(intent.firstAcceptedAt(),publishedAt));
    }

    private ReadSharedEnrichmentJobOutcomesUseCase.Outcome one(Intent i) {
        var result=outcomes.read(List.of(link(i.job())));return result.size()==1&&link(i.job()).equals(result.getFirst().link())?result.getFirst():null;
    }
    private Intent withoutLink(Intent i,Instant now){
        if(i.waiting()&&i.expired(now))
            return changed(i,i.deferredPolicy()?EnrichmentIntentStore.State.BLOCKED:EnrichmentIntentStore.State.EXPIRED,i.deferredPolicy()?EnrichmentIntentStore.Reason.ACCESS_DENIED:EnrichmentIntentStore.Reason.DEADLINE_EXCEEDED,null,null,null,null,null,false,null,null,now);
        if(i.state()==EnrichmentIntentStore.State.FAILED&&(i.terminalConfirmedAt()==null||i.linkReleasedAt()==null))
            return changed(i,i.state(),EnrichmentIntentStore.Reason.JOB_UNKNOWN,null,i.retryAfter(),null,i.textStatus(),i.imageStatus(),false,null,null,now);
        return i;
    }
    private Intent observe(Intent i,ReadSharedEnrichmentJobOutcomesUseCase.Outcome o,Instant now) {
        if(o==null||!o.found())return changed(i,i.state(),EnrichmentIntentStore.Reason.JOB_UNKNOWN,now.plusSeconds(300),i.retryAfter(),i.job(),i.textStatus(),i.imageStatus(),true,null,null,now);
        boolean terminal=o.terminalAt()!=null;
        EnrichmentIntentStore.State state=!terminal?EnrichmentIntentStore.State.ADMITTED:o.unresolvedProviderCall()||"FAILED".equals(o.textStatus())||"FAILED".equals(o.imageStatus())?EnrichmentIntentStore.State.FAILED:EnrichmentIntentStore.State.SATISFIED;
        EnrichmentIntentStore.Reason reason=o.unresolvedProviderCall()&&terminal?EnrichmentIntentStore.Reason.JOB_UNKNOWN:state==EnrichmentIntentStore.State.FAILED?"ACCESS_BLOCKED".equals(o.terminalReason())?EnrichmentIntentStore.Reason.PROVIDER_BLOCKED:EnrichmentIntentStore.Reason.JOB_FAILED:null;
        Instant confirmed=terminal&&!o.unresolvedProviderCall()?(i.terminalConfirmedAt()==null?now:i.terminalConfirmedAt()):null;
        Instant next=confirmed==null?now.plusSeconds(15):confirmed.plusSeconds(604800);
        return timing(changed(i,state,reason,next,o.retryAfter(),i.job(),o.textStatus(),o.imageStatus(),o.unresolvedProviderCall(),confirmed,null,now),
            o.admittedAt(),o.executionStartedAt(),o.executionDeadline(),o.terminalAt());
    }
    private Intent admission(Intent i,TryScheduleSharedEnrichmentUseCase.Result result,Instant now) {
        if(result.currentImagePublishedAt()!=null&&!result.currentImagePublishedAt().isAfter(now))
            telemetry.timing(Timing.ALREADY_AVAILABLE,java.time.Duration.ZERO);
        return switch(result.state()) {
            case SATISFIED -> changed(i,EnrichmentIntentStore.State.SATISFIED,null,null,null,null,null,null,false,null,null,now);
            case ADMITTED -> changed(i,EnrichmentIntentStore.State.ADMITTED,null,now.plusSeconds(5),null,storedLink(result.job()),"PENDING","PENDING",false,null,null,now);
            case BLOCKED -> changed(i,EnrichmentIntentStore.State.BLOCKED,EnrichmentIntentStore.Reason.valueOf(result.reason().name()),null,null,null,null,null,false,null,null,now);
            case DEFERRED -> deferred(i,EnrichmentIntentStore.Reason.valueOf(result.reason().name()),result.retryAfter(),now);
        };
    }
    private Intent deferred(Intent i,EnrichmentIntentStore.Reason reason,Instant retry,Instant now) {
        int seconds=new int[]{15,30,60,120,300}[Math.min(i.attempts(),4)];
        Instant next=now.plusMillis((long)(seconds*1000*(1+Math.max(0,Math.min(1,jitter.getAsDouble()))*.2)));
        if(retry!=null&&next.isBefore(retry))next=retry;if(i.expiresAt()!=null&&next.isAfter(i.expiresAt()))next=i.expiresAt();
        return changed(i,i.deferredPolicy()?EnrichmentIntentStore.State.DEFERRED_CAPACITY:EnrichmentIntentStore.State.WAITING,reason,next,retry,null,null,null,false,null,null,now);
    }
    private Instant authorize(UUID owner,UUID cardId,UUID epoch,boolean producer) {
        var card=cards.cardById(owner,cardId).orElseThrow(()->new Rejected(Code.NOT_FOUND));
        if(!"ACTIVE".equals(card.storageState()))throw new Rejected(Code.NOT_FOUND);
        if(!epoch.equals(card.epoch()))throw new Rejected(Code.EPOCH_CHANGED);
        var rights=new ArrayList<NeutralPlacePersistenceStore.Right>(card.rights());
        for(var linked:cards.linkedRights(owner,cardId)) { if(linked.isEmpty())throw new Rejected(Code.ACCESS_DENIED);rights.addAll(linked); }
        if(rights.isEmpty())throw new Rejected(Code.ACCESS_DENIED);
        var bindings=rights.stream().distinct().map(r->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(r.source()),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList();
        if(access.require(owner,epoch,bindings,producer).rightsPurged())throw new Rejected(Code.ACCESS_DENIED);
        return bindings.stream().map(r->com.pinpop.placeidentity.application.port.in.NaverServicePolicy.cap(new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding(com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.valueOf(r.source().name()),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline()),Instant.MAX)).min(Comparator.naturalOrder()).orElseThrow();
    }
    private Intent fresh(UUID id,UUID owner,UUID card,UUID epoch,UUID place,long generation,String digest,Instant now,Instant rights,boolean capacity) {
        return fresh(id, owner, card, epoch, place, generation, digest, now, rights, capacity, deferredProductionEnabled());
    }
    private Intent fresh(UUID id,UUID owner,UUID card,UUID epoch,UUID place,long generation,String digest,Instant now,Instant rights,
            boolean capacity,boolean deferred) {
        Instant expires=deferred?(Instant.MAX.equals(rights)?null:rights):rights.isBefore(now.plusSeconds(86400))?rights:now.plusSeconds(86400);
        return new Intent(id,owner,card,epoch,place,generation,UUID.randomUUID(),digest,capacity?EnrichmentIntentStore.State.WAITING:deferred?EnrichmentIntentStore.State.DEFERRED_CAPACITY:EnrichmentIntentStore.State.NOT_QUEUED,capacity?null:EnrichmentIntentStore.Reason.BACKLOG_FULL,
                now,expires,capacity||deferred?now:null,null,0,null,null,null,null,null,false,null,null,now,deferred?QueuePolicy.DEFERRED_V2:QueuePolicy.V1,null,null,null,null);
    }
    private static Intent changed(Intent i,EnrichmentIntentStore.State state,EnrichmentIntentStore.Reason reason,Instant next,Instant retry,EnrichmentIntentStore.Link job,
            String text,String image,boolean unresolved,Instant confirmed,Instant released,Instant now) {
        return new Intent(i.id(),i.owner(),i.card(),i.epoch(),i.publicPlace(),i.generation(),i.requestId(),i.digest(),state,reason,i.firstAcceptedAt(),i.expiresAt(),next,retry,
                Math.min(Integer.MAX_VALUE-1,i.attempts())+1,job,i.claimToken(),i.leaseUntil(),text,image,unresolved,confirmed,released,now,i.queuePolicy(),i.jobAdmittedAt(),i.executionStartedAt(),i.executionDeadline(),i.terminalAt(),i.requestKind());
    }
    private static Intent unclaimed(Intent i,Instant now) {
        return new Intent(i.id(),i.owner(),i.card(),i.epoch(),i.publicPlace(),i.generation(),i.requestId(),i.digest(),i.state(),i.reason(),i.firstAcceptedAt(),i.expiresAt(),i.nextCheckAt(),i.retryAfter(),
                i.attempts(),i.job(),null,null,i.textStatus(),i.imageStatus(),i.unresolved(),i.terminalConfirmedAt(),i.linkReleasedAt(),now,i.queuePolicy(),i.jobAdmittedAt(),i.executionStartedAt(),i.executionDeadline(),i.terminalAt(),i.requestKind());
    }
    private static ScheduleSharedEnrichmentUseCase.Request request(Intent i) { return new ScheduleSharedEnrichmentUseCase.Request(i.owner(),i.epoch(),i.card(),i.publicPlace(),i.requestId(),i.digest(),i.requestKind(),i.deferredPolicy()); }
    private static Intent timing(Intent i,Instant admitted,Instant started,Instant deadline,Instant terminal) {
        return new Intent(i.id(),i.owner(),i.card(),i.epoch(),i.publicPlace(),i.generation(),i.requestId(),i.digest(),i.state(),i.reason(),i.firstAcceptedAt(),i.expiresAt(),i.nextCheckAt(),i.retryAfter(),
            i.attempts(),i.job(),i.claimToken(),i.leaseUntil(),i.textStatus(),i.imageStatus(),i.unresolved(),i.terminalConfirmedAt(),i.linkReleasedAt(),i.updatedAt(),i.queuePolicy(),
            admitted,started,deadline,terminal,i.requestKind());
    }
    private static DeferredStatus view(UUID card,Intent i,Instant now) {
        if(i==null)return new DeferredStatus(absent(card,now),"NONE",null,null,null,null,null);
        return new DeferredStatus(status(i,now),i.waiting()?i.state().name():"NONE",i.firstAcceptedAt(),i.jobAdmittedAt(),i.executionStartedAt(),i.executionDeadline(),i.terminalAt());
    }
    private static Status absent(UUID card,Instant now) { return new Status(card,"0",EnrichmentIntentUseCase.State.NOT_REQUESTED,null,null,null,null,null,null,null,false,now); }
    private static Status status(Intent i,Instant now) {
        JobState job=i.reason()==EnrichmentIntentStore.Reason.JOB_UNKNOWN?JobState.UNKNOWN:i.state()==EnrichmentIntentStore.State.ADMITTED?
                (i.executionStartedAt()!=null||"PROCESSING".equals(i.textStatus())||"PROCESSING".equals(i.imageStatus())?JobState.RUNNING:JobState.PENDING):
                i.state()==EnrichmentIntentStore.State.FAILED?JobState.FAILED:i.state()==EnrichmentIntentStore.State.SATISFIED?
                ("PARTIAL".equals(i.textStatus())?JobState.PARTIAL:JobState.SUCCEEDED):null;
        boolean retry=!i.unresolved()&&i.reason()!=EnrichmentIntentStore.Reason.JOB_UNKNOWN&&(i.state()==EnrichmentIntentStore.State.NOT_QUEUED||i.state()==EnrichmentIntentStore.State.EXPIRED||i.state()==EnrichmentIntentStore.State.FAILED)
                &&(i.retryAfter()==null||!now.isBefore(i.retryAfter()));
        return new Status(i.card(),Long.toString(i.generation()),i.state()==EnrichmentIntentStore.State.DEFERRED_CAPACITY?EnrichmentIntentUseCase.State.WAITING:EnrichmentIntentUseCase.State.valueOf(i.state().name()),job,i.textStatus(),i.imageStatus(),i.reason()==null?null:EnrichmentIntentUseCase.Reason.valueOf(i.reason().name()),i.expiresAt(),i.nextCheckAt(),i.retryAfter(),retry,now);
    }
    private static ReadSharedEnrichmentJobOutcomesUseCase.Link link(EnrichmentIntentStore.Link i){return new ReadSharedEnrichmentJobOutcomesUseCase.Link(i.epoch(),i.publicPlaceId(),i.jobId(),i.incarnation(),i.generation());}
    private static EnrichmentIntentStore.Link storedLink(ReadSharedEnrichmentJobOutcomesUseCase.Link i){return new EnrichmentIntentStore.Link(i.epoch(),i.publicPlaceId(),i.jobId(),i.incarnation(),i.generation());}
    private static EnrichmentIntentStore.Status stored(Status s){return new EnrichmentIntentStore.Status(s.cardId(),s.generation(),EnrichmentIntentStore.State.valueOf(s.state().name()),s.jobState()==null?null:EnrichmentIntentStore.JobState.valueOf(s.jobState().name()),s.textStatus(),s.imageStatus(),s.reason()==null?null:EnrichmentIntentStore.Reason.valueOf(s.reason().name()),s.expiresAt(),s.nextCheckAt(),s.retryAfter(),s.canRetry(),s.evaluatedAt());}
    private static Status exposed(EnrichmentIntentStore.Status s){return new Status(s.cardId(),s.generation(),EnrichmentIntentUseCase.State.valueOf(s.state().name()),s.jobState()==null?null:JobState.valueOf(s.jobState().name()),s.textStatus(),s.imageStatus(),s.reason()==null?null:EnrichmentIntentUseCase.Reason.valueOf(s.reason().name()),s.expiresAt(),s.nextCheckAt(),s.retryAfter(),s.canRetry(),s.evaluatedAt());}
    private static byte[] hash(String value) { try{return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);} }
    private static Rejected rate(Instant now,Instant until) { return new Rejected(Code.RATE_LIMITED,(int)Math.min(Integer.MAX_VALUE,Math.max(1,(java.time.Duration.between(now,until).toMillis()+999)/1000))); }
    private <T>T guarded(Operation operation,Supplier<T> action) {
        try{return action.get();}catch(Rejected e){if(e.code()==Code.UNAVAILABLE)telemetry.failure(operation);throw e;}
        catch(EnrichmentIntentStore.Failed e){throw new Rejected(e.code()==EnrichmentIntentStore.Code.NOT_FOUND?Code.NOT_FOUND:Code.GENERATION_CONFLICT);}
        catch(NeutralPlaceAccessUseCase.Rejected e){
            Code code=e.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Code.EPOCH_CHANGED:
                    e.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE?Code.ACCESS_DENIED:Code.UNAVAILABLE;
            if(code==Code.UNAVAILABLE)telemetry.failure(operation);throw new Rejected(code);
        }
        catch(RuntimeException e){telemetry.failure(operation);throw new Rejected(Code.UNAVAILABLE);}
    }
}
