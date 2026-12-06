package com.pinpop.placeenrichment.application.service.operator;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;
import static com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.*;
import static com.pinpop.placeenrichment.application.service.operator.OperatorEnrichmentMapping.value;
import static com.pinpop.placeenrichment.application.service.operator.OperatorEnrichmentInventory.iso;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.placeenrichment.application.port.in.operator.DrainOperatorEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentAdmissionPort;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore;
import com.pinpop.placeenrichment.application.service.operator.OperatorEnrichmentInventory.Snapshot;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/** Durable acceptance and single-transaction scheduling under the shared admission lock. */
public final class OperatorEnrichmentOperations implements OperatorEnrichmentUseCase, DrainOperatorEnrichmentUseCase {
    private static final Set<OperatorAuthority.Capability> CAPABILITIES = Set.of(
            OperatorAuthority.Capability.SUPPORT_MANAGE, OperatorAuthority.Capability.ANNOUNCEMENT_MANAGE);
    private static final int OUTSTANDING_LIMIT = 20;
    private static final long READ_NANOS = 2_000_000_000L;
    private static final long LIST_SCAN_NANOS = 1_400_000_000L;
    private static final long WRITE_NANOS = 3_000_000_000L;
    private static final long DRAIN_NANOS = 500_000_000L;
    private static final int DRAIN_LIMIT = 4;

    private final OperatorEnrichmentStore store;
    private final Transactions transactions;
    private final SharedEnrichmentStore shared;
    private final SharedEnrichmentConfiguration config;
    private final NeutralEnrichmentAdmissionPort quota;
    private final OperatorAuthority authority;
    private final Set<UUID> allowed;
    private final BooleanSupplier enabled;
    private final OperatorEnrichmentInventory inventory;
    private final ToIntFunction<Page> pageBytes;
    private final java.util.function.LongSupplier scanClock;
    private final Semaphore operatorReads = new Semaphore(1);

    public OperatorEnrichmentOperations(OperatorEnrichmentStore store, Transactions transactions, SharedEnrichmentStore shared,
            SharedEnrichmentConfiguration config, ReadSharedPlaceInputUseCase inputs, NeutralEnrichmentAdmissionPort quota,
            OperatorAuthority authority, Set<UUID> allowed, BooleanSupplier enabled, ToIntFunction<Page> pageBytes) {
        this(store,transactions,shared,config,inputs,quota,authority,allowed,enabled,pageBytes,null);
    }
    public OperatorEnrichmentOperations(OperatorEnrichmentStore store,Transactions transactions,SharedEnrichmentStore shared,
            SharedEnrichmentConfiguration config,ReadSharedPlaceInputUseCase inputs,NeutralEnrichmentAdmissionPort quota,
            OperatorAuthority authority,Set<UUID> allowed,BooleanSupplier enabled,ToIntFunction<Page> pageBytes,
            com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState policies){
        this(store,transactions,shared,config,inputs,quota,authority,allowed,enabled,pageBytes,policies,System::nanoTime);
    }
    OperatorEnrichmentOperations(OperatorEnrichmentStore store,Transactions transactions,SharedEnrichmentStore shared,
            SharedEnrichmentConfiguration config,ReadSharedPlaceInputUseCase inputs,NeutralEnrichmentAdmissionPort quota,
            OperatorAuthority authority,Set<UUID> allowed,BooleanSupplier enabled,ToIntFunction<Page> pageBytes,
            com.pinpop.placeenrichment.application.port.out.persistence.SharedUsePolicyState policies,java.util.function.LongSupplier scanClock){
        this.store=store; this.transactions=transactions; this.shared=shared; this.config=config; this.quota=quota;
        this.authority=authority; this.allowed=Set.copyOf(allowed); this.enabled=enabled; this.pageBytes=pageBytes;this.scanClock=scanClock;
        inventory=new OperatorEnrichmentInventory(store,transactions,config,inputs,policies);
    }

    /** Read-only eligibility probe for the bounded operator backlog observation. */
    public boolean hasCurrentQueueInput(UUID epoch, UUID place, Instant now) {
        transactions.checkBudget();
        return inventory.processingInput(epoch,place,shared.root(epoch,place,false).orElse(null),now)!=null;
    }

    @Override public void authorizeSubmission(UUID actor) {
        read(actor, false, () -> Boolean.TRUE);
    }

    @Override public Page list(UUID actor, Filters requested) {
        long scanUntil=scanClock.getAsLong()+LIST_SCAN_NANOS;
        var filters=OperatorEnrichmentSelection.normalize(requested);
        return read(actor,true,()->{
            UUID epoch=currentEpoch();UUID after=OperatorEnrichmentSelection.after(epoch,filters);
            var items=new ArrayList<Row>();UUID returned=null;Instant now=store.clock();
            while(true){
                if(scanClock.getAsLong()>=scanUntil)return continuation(items,epoch,filters,returned);
                transactions.checkBudget();
                var places=store.scan(epoch,after,SCAN_LIMIT,filters.status().name(),filters.updatedFrom(),filters.updatedTo());
                if(places.isEmpty())return new Page(items,null);
                var snapshots=inventory.snapshots(epoch,places,now);
                for(int index=0;index<snapshots.size();index++){
                    transactions.checkBudget();var snapshot=snapshots.get(index);UUID id=snapshot.row().publicPlaceId();
                    boolean end=places.size()<SCAN_LIMIT&&index==snapshots.size()-1;
                    if(inventory.matches(snapshot,filters)){
                        var tentative=new ArrayList<>(items);tentative.add(snapshot.row());
                        if(pageBytes.applyAsInt(new Page(tentative,OperatorEnrichmentSelection.cursor(epoch,filters,id)))>RESPONSE_BYTES)
                            return continuation(items,epoch,filters,returned);
                        items.add(snapshot.row());returned=id;
                        if(items.size()==filters.limit())return new Page(items,end?null:OperatorEnrichmentSelection.cursor(epoch,filters,returned));
                    }
                    after=id;
                    if(end)return new Page(items,null);
                    if(scanClock.getAsLong()>=scanUntil)return continuation(items,epoch,filters,returned);
                }
            }
        });
    }
    private Page continuation(List<Row> items,UUID epoch,Filters filters,UUID returned){
        if(items.isEmpty()||returned==null)throw new Rejected(Failure.UNAVAILABLE);
        return new Page(items,OperatorEnrichmentSelection.cursor(epoch,filters,returned));
    }

    @Override public Detail detail(UUID actor, UUID placeId) {
        return read(actor,true,()->{
            UUID epoch=currentEpoch();
            var place=store.place(placeId).orElseThrow(()->new Rejected(Failure.NOT_FOUND));
            var snapshot=inventory.snapshots(epoch,List.of(place),store.clock()).getFirst();
            var attempt=snapshot.view().active()!=null?snapshot.view().active():snapshot.view().lastTerminal();
            return new Detail(snapshot.row(),snapshot.row().lastTerminalSummary(),attempt!=null&&attempt.traceAvailable());
        });
    }

    @Override public Batch submit(UUID actor, String rawKey, List<Selection> selections) {
        requireEnabled(actor);
        var digest=OperatorEnrichmentSelection.bodyDigest(selections);
        return safely(()->transactions.transact(System.nanoTime()+WRITE_NANOS,false,()->{
            authorize(actor,true);
            shared.lockAdmission(null);
            Instant now=store.clock();
            var key=OperatorEnrichmentSelection.key(rawKey,now);
            var replay=store.receipt(actor,key.id(),now);
            if (replay.isPresent()) {
                var receipt=replay.orElseThrow();
                if (!MessageDigest.isEqual(digest,receipt.bodyDigest()) || !MessageDigest.isEqual(key.digest(),receipt.keyDigest())) {
                    throw new Rejected(Failure.KEY_CONFLICT);
                }
                return batch(receipt,store.epoch().orElse(null));
            }
            UUID epoch=currentEpoch();
            // Lock order is independent of client selection order; the receipt preserves that order.
            var locks=selections.stream().map(Selection::publicPlaceId).sorted(Comparator.comparing(UUID::toString)).toList();
            for (UUID place:locks) shared.lockPlaceAfterAdmission(place);
            var results=new ArrayList<StoredAccepted>(selections.size());
            var links=new ArrayList<RequestRef>(selections.size());
            for (var selection:selections) {
                var accepted=accept(actor,epoch,now,selection);
                results.add(accepted.result());
                links.add(accepted.link());
            }
            var receipt=new Receipt(key.id(),epoch,key.digest(),digest,List.copyOf(results),
                    Collections.unmodifiableList(links),key.issuedAt(),key.expiresAt());
            store.insertReceipt(actor,receipt,now);
            return batch(receipt,epoch);
        }));
    }

    private record AcceptanceLink(StoredAccepted result, RequestRef link) {}

    private AcceptanceLink accept(UUID actor,UUID epoch,Instant now,Selection selection) {
        UUID id=selection.publicPlaceId();
        var place=store.place(id).orElse(null);
        if (place==null) return skipped(id,null,BlockReason.SOURCE_NOT_ALLOWED,null);
        var existing=store.activeRequest(epoch,id).orElse(null);
        var snapshot=inventory.snapshot(epoch,place,now,true,existing,false);
        var row=snapshot.row();
        Mode mode=row.expectedMode();
        if (!snapshot.rootCurrent()) return skipped(id,mode,BlockReason.RIGHTS_REVOKED,null);
        if (snapshot.input()==null) return skipped(id,mode,BlockReason.SOURCE_NOT_ALLOWED,null);
        if (existing!=null) {
            if (existing.unresolved() || existing.state()==StoredState.UNKNOWN)
                return skipped(id,mode,BlockReason.UNKNOWN_EXECUTION,null);
            return accepted(id,StoredAcceptance.ALREADY_QUEUED,existing);
        }
        var job=snapshot.view().active();
        if (job==null) {
            if (!selection.selectionVersion().equals(row.selectionVersion())) return skipped(id,mode,BlockReason.STALE_SELECTION,null);
            if (!row.retryEligible()) return skipped(id,mode,row.retryBlockedReason(),row.retryAfter());
        }
        // An already-counted operator job is replaced by its tracking row, with no net increase.
        if (shared.operatorOutstandingExcept(job==null?null:job.link().jobId())>=OUTSTANDING_LIMIT)
            return skipped(id,mode,BlockReason.OPERATOR_BACKLOG_FULL,null);
        var request=new Request(UUID.randomUUID(),actor,epoch,id,1,job==null?value(StoredMode.class,mode):job.mode(),row.selectionVersion(),
                job==null?StoredState.WAITING:StoredState.ADMITTED,null,now,now,null,0,job==null?null:job.link(),
                null,null,job==null?null:job.text(),job==null?null:job.image(),false,now);
        store.insert(request);
        return accepted(id,job==null?StoredAcceptance.ACCEPTED:StoredAcceptance.ALREADY_QUEUED,request);
    }

    private static AcceptanceLink accepted(UUID place,StoredAcceptance status,Request request) {
        return new AcceptanceLink(new StoredAccepted(place,status,request.mode(),null,iso(request.retryAfter())),RequestRef.of(request));
    }

    private static AcceptanceLink skipped(UUID place,Mode mode,BlockReason reason,String retryAfter) {
        return new AcceptanceLink(new StoredAccepted(place,StoredAcceptance.SKIPPED,value(StoredMode.class,mode),
                value(StoredReason.class,reason),retryAfter),null);
    }

    @Override public Batch batch(UUID actor, UUID batchId) {
        return read(actor,false,()->batch(store.receipt(actor,batchId,store.clock())
                .orElseThrow(()->new Rejected(Failure.NOT_FOUND)),store.epoch().orElse(null)));
    }

    private Batch batch(Receipt receipt,UUID epoch) {
        if (receipt.acceptance().size()!=receipt.links().size() || receipt.links().size()>BATCH_LIMIT) throw new Rejected(Failure.UNAVAILABLE);
        var progress=new ArrayList<Progress>();
        for (int index=0;index<receipt.links().size();index++) {
            var ref=receipt.links().get(index);
            if (ref==null) continue;
            var place=receipt.acceptance().get(index).publicPlaceId();
            var request=store.request(ref,false).filter(value->value.place().equals(place)&&value.epoch().equals(receipt.epoch())).orElse(null);
            if (request==null || !receipt.epoch().equals(epoch)) {
                progress.add(new Progress(place,ProgressState.UNAVAILABLE,request==null?BlockReason.MISSING:BlockReason.EPOCH_CHANGED,
                        null,null,null,null,null,null));
                continue;
            }
            progress.add(progress(request));
        }
        return new Batch(receipt.batchId(),receipt.acceptance().stream()
                .map(OperatorEnrichmentMapping::accepted).toList(),progress);
    }

    private Progress progress(Request request) {
        Attempt job=request.job()==null?null:store.outcome(request.epoch(),request.place(),request.job()).orElse(null);
        var state=value(ProgressState.class,request.state());
        var reason=value(BlockReason.class,request.reason());
        if (state==ProgressState.ADMITTED || state==ProgressState.UNKNOWN) {
            if (job==null && state==ProgressState.ADMITTED) {
                state=ProgressState.UNAVAILABLE;
                reason=BlockReason.MISSING;
            } else if (job!=null && job.terminalAt()!=null) {
                state=terminalState(job);
                reason=terminalBlock(job);
            }
        }
        return new Progress(request.place(),state,reason,iso(request.acceptedAt()),job==null?null:iso(job.startedAt()),
                iso(job==null?request.terminalAt():job.terminalAt()),iso(job!=null&&job.terminalAt()!=null?retryAfter(request):request.retryAfter()),
                value(TextStatus.class,job==null?request.text():job.text()),
                value(ImageStatus.class,job==null?request.image():job.image()));
    }

    /** Dedicated Worker tick: bounded list plus transactions share the same 500ms deadline. */
    @Override public int drain() {
        if (!enabled.getAsBoolean()) return 0;
        long deadline=System.nanoTime()+DRAIN_NANOS;
        List<Request> due;
        try {
            due=transactions.transact(deadline,true,()->store.ready()?store.due(store.clock(),DRAIN_LIMIT):List.of());
        } catch (RuntimeException unavailable) {
            return 0;
        }
        int count=0;
        for (var candidate:due) {
            if (System.nanoTime()>=deadline || Thread.currentThread().isInterrupted()) break;
            try {
                if (Boolean.TRUE.equals(transactions.transact(deadline,false,()->drainOne(candidate)))) count++;
            } catch (RuntimeException unavailable) {
                // DB or lock uncertainty cannot authorize a dispatch or permanently revoke an actor.
                if (System.nanoTime()>=deadline) break;
            }
        }
        return count;
    }

    private boolean drainOne(Request candidate) {
        if (!enabled.getAsBoolean()) return false;
        boolean authorized=authorized(candidate.actor(),true);
        shared.lockAdmission(null);
        shared.lockPlaceAfterAdmission(candidate.place());
        var request=store.request(RequestRef.of(candidate),true).orElse(null);
        Instant now=store.clock();
        if (request==null || request.nextCheckAt()==null || request.nextCheckAt().isAfter(now)) return false;
        if (request.state()==StoredState.ADMITTED || request.state()==StoredState.UNKNOWN) {
            reconcile(request,now);
            return true;
        }
        if (request.state()!=StoredState.WAITING) return false;
        if (!authorized) { block(request,BlockReason.OPERATOR_REVOKED,now); return true; }
        if (!store.epoch().filter(request.epoch()::equals).isPresent()) {
            block(request,BlockReason.EPOCH_CHANGED,now);
            return true;
        }
        var place=store.place(request.place()).orElse(null);
        if (place==null) { block(request,BlockReason.SOURCE_NOT_ALLOWED,now); return true; }
        var snapshot=inventory.snapshot(request.epoch(),place,now,true,request,true);
        var row=snapshot.row();
        if (!snapshot.rootCurrent()) { block(request,BlockReason.RIGHTS_REVOKED,now); return true; }
        if (snapshot.input()==null) { block(request,BlockReason.SOURCE_NOT_ALLOWED,now); return true; }
        if (snapshot.view().active()!=null) {
            admit(request,snapshot.view().active().link(),now);
            return true;
        }
        if (row.retryBlockedReason()==BlockReason.ALREADY_COMPLETE) {
            store.change(request.withState(StoredState.SATISFIED,null,null,null,null,now,now,
                    value(StoredTextStatus.class,row.textStatus()),value(StoredImageStatus.class,row.imageStatus()),false,now));
            return true;
        }
        if (value(StoredMode.class,row.expectedMode())!=request.mode() || !row.selectionVersion().equals(request.selectionVersion())) {
            block(request,BlockReason.STALE_SELECTION,now);
            return true;
        }
        if (row.retryBlockedReason()==BlockReason.COOLDOWN) {
            waitAgain(request,BlockReason.COOLDOWN,Instant.parse(row.retryAfter()),now);
            return true;
        }
        if (!row.retryEligible()) { block(request,row.retryBlockedReason(),now); return true; }
        if (!config.deferredAdmissionEnabled()) { waitAgain(request,BlockReason.ADMISSION_PAUSED,now.plusSeconds(15),now); return true; }
        var budget=config.budget().filter(value->now.isBefore(value.validUntil())).orElse(null);
        if (budget==null || !shared.maintenanceHealthy() || !shared.deferredReady()
                || request.mode()==StoredMode.PHOTO_REPAIR && !shared.photoWorkerReady()) {
            waitAgain(request,BlockReason.WORKER_UNAVAILABLE,now.plusSeconds(15),now);
            return true;
        }
        if (!shared.readyCapacity() || !shared.operatorReadyCapacity() || shared.active(request.place()).isPresent()) {
            waitAgain(request,BlockReason.GLOBAL_CAPACITY,now.plusSeconds(5),now);
            return true;
        }
        var limit=quota.detailedDecision(null,now);
        if (limit.limit()!=NeutralEnrichmentAdmissionPort.Limit.ALLOWED) {
            waitAgain(request,BlockReason.GLOBAL_QUOTA,limit.retryAfter()==null?now.plusSeconds(15):limit.retryAfter(),now);
            return true;
        }
        transactions.checkBudget();
        var root=snapshot.view().root();
        if (root==null) root=shared.createRoot(request.epoch(),snapshot.input());
        var job=shared.scheduleOperator(root,config.profiles(),budget,request.mode()==StoredMode.FULL
                ?SharedEnrichmentStore.OperatorJob.FULL:SharedEnrichmentStore.OperatorJob.PHOTO_REPAIR);
        admit(request,Link.of(job),now);
        return true;
    }

    private void reconcile(Request request, Instant now) {
        var outcome=store.outcome(request.epoch(),request.place(),request.job()).orElse(null);
        if (outcome==null) {
            // No positive terminal proof. Keep the exact link and do not create another job.
            store.change(request.withState(StoredState.UNKNOWN,StoredReason.MISSING,now.plusSeconds(60),
                    request.retryAfter(),request.job(),request.terminalAt(),null,request.text(),request.image(),true,now));
        } else if (outcome.terminalAt()==null) {
            store.change(request.withState(StoredState.ADMITTED,null,now.plusSeconds(5),null,request.job(),
                    null,null,outcome.text(),outcome.image(),false,now));
        } else {
            var state=terminalState(outcome);
            boolean unresolved=state==ProgressState.UNKNOWN;
            store.change(request.withState(value(StoredState.class,state),value(StoredReason.class,terminalBlock(outcome)),unresolved?now.plusSeconds(60):null,
                    retryAfter(request),request.job(),outcome.terminalAt(),unresolved?null:now,
                    outcome.text(),outcome.image(),unresolved,now));
        }
    }

    private Instant retryAfter(Request request) {
        var link=request.job();
        return link==null?request.retryAfter():shared.root(request.epoch(),request.place(),false)
                .filter(root->root.incarnation().equals(link.incarnation())&&root.generation()==link.generation())
                .map(SharedEnrichmentStore.Root::retryAfter).orElse(request.retryAfter());
    }

    private static ProgressState terminalState(Attempt attempt) {
        if (attempt.unresolved()) return ProgressState.UNKNOWN;
        if (attempt.text()==StoredTextStatus.FAILED || attempt.image()==StoredImageStatus.FAILED) return ProgressState.FAILED;
        if ("CAPABILITY_EXPIRED".equals(attempt.reason()) || "ACCESS_BLOCKED".equals(attempt.reason())) return ProgressState.BLOCKED;
        return ProgressState.SATISFIED;
    }

    private static BlockReason terminalBlock(Attempt attempt) {
        return switch (terminalState(attempt)) {
            case UNKNOWN -> BlockReason.UNKNOWN_EXECUTION;
            case BLOCKED -> BlockReason.RIGHTS_REVOKED;
            default -> null;
        };
    }

    private void admit(Request request,Link job,Instant now) {
        store.change(request.withState(StoredState.ADMITTED,null,now.plusSeconds(5),null,job,
                null,null,null,null,false,now));
    }

    private void block(Request request,BlockReason reason,Instant now) {
        store.change(request.withState(StoredState.BLOCKED,value(StoredReason.class,reason),null,null,null,now,now,null,null,false,now));
    }

    private void waitAgain(Request request,BlockReason reason,Instant check,Instant now) {
        store.change(request.withState(StoredState.WAITING,value(StoredReason.class,reason),check,reason==BlockReason.COOLDOWN?check:null,
                null,null,null,null,null,false,now));
    }

    private UUID currentEpoch() { return store.epoch().orElseThrow(()->new Rejected(Failure.UNAVAILABLE)); }

    private <T> T read(UUID actor,boolean policyRead,Supplier<T> operation) {
        requireEnabled(actor);
        long deadline=System.nanoTime()+READ_NANOS;
        return safely(()->{
            if (!policyRead) return transactions.transact(deadline,true,()->{authorize(actor,false);return operation.get();});
            if (!operatorReads.tryAcquire()) throw new Rejected(Failure.UNAVAILABLE);
            try (var lease=shared.beginRead()) {
                return transactions.transact(deadline,true,()->{authorize(actor,false);return operation.get();});
            } finally {
                operatorReads.release();
            }
        });
    }

    private void requireEnabled(UUID actor) {
        if (!enabled.getAsBoolean()) throw new Rejected(Failure.NOT_FOUND);
        if (actor==null || !allowed.contains(actor)) throw new Rejected(Failure.FORBIDDEN);
    }

    private void authorize(UUID actor,boolean lock) {
        requireEnabled(actor);
        if (!authorized(actor,lock)) throw new Rejected(Failure.FORBIDDEN);
        if (!store.ready()) throw new Rejected(Failure.UNAVAILABLE);
    }

    private boolean authorized(UUID actor,boolean lock) {
        if (!allowed.contains(actor)) return false;
        boolean active=lock?authority.lockAccounts(List.of(actor)).get(actor)==OperatorAuthority.AccountState.ACTIVE:store.accountActive(actor);
        return active&&authority.capabilities(actor).stream().anyMatch(CAPABILITIES::contains);
    }

    private static <T> T safely(Supplier<T> operation) {
        try { return operation.get(); }
        catch (Rejected expected) { throw expected; }
        catch (RuntimeException unavailable) { throw new Rejected(Failure.UNAVAILABLE); }
    }
}
