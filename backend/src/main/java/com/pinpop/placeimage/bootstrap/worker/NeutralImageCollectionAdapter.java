package com.pinpop.placeimage.bootstrap.worker;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import com.pinpop.placeimage.application.port.in.CollectNeutralPlaceImagesUseCase;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.application.service.NeutralPlaceImageService;
import com.pinpop.placeimage.bootstrap.database.NeutralImageTransactions;
import com.pinpop.placeimage.domain.NeutralImageCandidate;

/** Optional resources are shared with the existing Worker. Authority and each DB write share one transaction. */
public final class NeutralImageCollectionAdapter implements CollectNeutralPlaceImagesUseCase {
    public record Resources(ImageAssetProcessor processor,ImageObjectStore store){}
    private final NeutralImageRepository repository;
    private final NeutralImageTransactions transactions;
    private final Supplier<Resources> resources;
    private final NeutralImageObserver observer;
    private final NeutralImageMetrics metrics;
    private final Semaphore capacity=new Semaphore(1);
    public NeutralImageCollectionAdapter(NeutralImageRepository repository,NeutralImageTransactions transactions,Supplier<Resources> resources){
        this(repository,transactions,resources,NeutralImageObserver.noop());
    }
    public NeutralImageCollectionAdapter(NeutralImageRepository repository,NeutralImageTransactions transactions,Supplier<Resources> resources,NeutralImageObserver observer){
        this.metrics=observer instanceof NeutralImageMetrics value?value:null;
        this.observer=NeutralImageObserver.safe(observer);
        this.repository=repository;this.transactions=transactions;this.resources=resources;
    }
    @Override public void collect(Request request,Authority authority) {
        long start=System.nanoTime();int count=request.candidates().size();
        var policy=new java.util.concurrent.atomic.AtomicReference<String>();
        // Claim provenance, not URL/source guessing. No extra DB read or budget reset.
        var observer=metrics==null?this.observer:NeutralImageObserver.safe(metrics.forRequest(policy::get));
        if(!capacity.tryAcquire()){request.close();observer.collection(NeutralImageObserver.Outcome.SKIPPED,NeutralImageObserver.Reason.CAPACITY,count,0,0,0,0,Duration.ZERO);return;}
        try(request) {
            var available=resources.get();if(available==null){observer.collection(NeutralImageObserver.Outcome.SKIPPED,NeutralImageObserver.Reason.DISABLED,count,0,0,0,0,Duration.ofNanos(System.nanoTime()-start));return;}
            var guarded=new GuardedRepository(authority,policy::set);
            ImageAssetProcessor processor=(url,budget)->{
                long began=System.nanoTime();boolean success=false;Long bytes=null;
                try{var value=available.processor().fetchAndEncode(url,budget);success=true;bytes=(long)value.inputByteCount();return value;}
                finally{observer.transfer(NeutralImageObserver.Transfer.DOWNLOAD_ENCODE,success,Duration.ofNanos(System.nanoTime()-began),bytes);}
            };
            ImageObjectStore store=(key,body,budget)->{
                long began=System.nanoTime();boolean success=false;
                try{available.store().put(key,body,budget);success=true;}
                finally{observer.transfer(NeutralImageObserver.Transfer.UPLOAD,success,Duration.ofNanos(System.nanoTime()-began),success?(long)body.length:null);}
            };
            var service=new NeutralPlaceImageService(guarded,processor,store);
            var candidates=request.candidates().stream().map(c->new NeutralImageCandidate(c.url(),c.sourceUseId(),c.origin(),c.pageDigest(),c.order())).toList();
            var result=service.collect(new NeutralImageRepository.Scope(request.ownerId(),request.epoch(),request.bindingId()),request.jobId(),candidates,guarded::check);
            var reason=result.status()==NeutralPlaceImageService.Status.SKIPPED?NeutralImageObserver.Reason.REUSED_OR_BUSY:NeutralImageObserver.Reason.valueOf(result.reason().name());
            observer.collection(NeutralImageObserver.Outcome.valueOf(result.status().name()),reason,count,result.attempts(),result.stored(),result.qualityExcluded(),result.duplicateExcluded(),Duration.ofNanos(System.nanoTime()-start));
        } finally {capacity.release();}
    }
    @Override public boolean reconcile(UUID owner,UUID epoch,UUID binding,UUID job){
        var scope=new NeutralImageRepository.Scope(owner,epoch,binding);
        return transactions.run(Duration.ofSeconds(2),()->{repository.recoverExpired(scope,job);return repository.settled(scope,job);});
    }
    private final class GuardedRepository implements NeutralImageRepository {
        private final Authority authority;
        private final java.util.function.Consumer<String> policy;
        private long deadline;
        private Set<UUID> sources=Set.of();
        GuardedRepository(Authority authority,java.util.function.Consumer<String> policy){this.authority=authority;this.policy=policy;}
        private Duration remaining(){return Duration.ofNanos(Math.max(0,deadline-System.nanoTime()));}
        void check(Duration remaining,Set<UUID> ids){
            deadline=System.nanoTime()+remaining.toNanos();sources=Set.copyOf(ids);
            authorized(()->null);
        }
        private <T>T authorized(Supplier<T> action){
            Duration budget=remaining();Set<UUID> ids=sources;
            try{return transactions.run(budget,()->{authority.check(budget,ids);return action.get();});}
            catch(Stop stop){throw new NeutralPlaceImageService.Stop(switch(stop.reason()){
                case CAPABILITY_EXPIRED->FinishReason.CAPABILITY_EXPIRED;case STALE_TARGET->FinishReason.STALE_TARGET;case CANCELLED->FinishReason.CANCELLED;
            });}
        }
        public Optional<Claim> claim(Scope scope,UUID job){var claim=authorized(()->repository.claim(scope,job));claim.ifPresent(value->policy.accept(value.policyVersion()));return claim;}
        public boolean reserve(Claim claim,PendingAsset asset){return authorized(()->repository.reserve(claim,asset));}
        public boolean uploaded(Claim claim,UUID asset){return authorized(()->repository.uploaded(claim,asset));}
        public boolean finish(Claim claim,List<UUID> assets,FinishReason reason){
            // Rights failure may clear a claim but must never publish a new pointer.
            if(assets.isEmpty())return transactions.run(remaining(),()->repository.finish(claim,List.of(),reason));
            return authorized(()->repository.finish(claim,assets,reason));
        }
        public boolean recoverExpired(Scope scope,UUID job){return transactions.run(Duration.ofSeconds(2),()->repository.recoverExpired(scope,job));}
        public Map<UUID,Current> current(UUID owner,UUID epoch,Collection<UUID> ids){throw new UnsupportedOperationException("collection-only repository");}
    }
}
