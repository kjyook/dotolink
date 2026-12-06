package com.pinpop.recommendation.bootstrap;

import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.modelinference.application.port.in.RecommendationModelPolicy;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.transaction.support.*;

public final class RecommendationEmbeddingBatches implements EmbedRecommendationPlacesUseCase,AutoCloseable {
    private final MaintainRecommendationPlacesUseCase places;private final EmbeddingPort embedding;
    private final RecommendationTransactions tx;private final PaidProviderBudgetReservation budget;
    private final RecommendationModelPolicy policy;private final ProviderConcurrencyCoordinator coordinator;
    private final ExecutorService executor=new ThreadPoolExecutor(0,2,30,TimeUnit.SECONDS,new SynchronousQueue<>(),
        Thread.ofPlatform().daemon().name("recommendation-embedding-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
    public RecommendationEmbeddingBatches(MaintainRecommendationPlacesUseCase places,EmbeddingPort embedding,RecommendationTransactions tx,
            PaidProviderBudgetReservation budget,RecommendationModelPolicy policy,ProviderConcurrencyCoordinator coordinator){
        this.places=places;this.embedding=embedding;this.tx=tx;this.budget=budget;this.policy=policy;this.coordinator=coordinator;
    }
    @Override public void afterCommit(List<MaintainRecommendationPlacesUseCase.Update> updates){
        var selected=pending(updates);if(selected.isEmpty())return;
        if(!TransactionSynchronizationManager.isActualTransactionActive()||!TransactionSynchronizationManager.isSynchronizationActive())throw new IllegalStateException("Recommendation handoff requires source transaction");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){try{executor.execute(()->{try{embed(selected);}catch(RuntimeException deferred){/* Manual batch repairs missing vectors. */}});}catch(RejectedExecutionException saturated){/* No durable queue: leave unprepared. */}}
        });
    }
    @Override public int embed(List<MaintainRecommendationPlacesUseCase.Update> updates){
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Embedding must run after source commit");
        var selected=pending(updates);if(selected.isEmpty())return 0;
        if(policy==null||!policy.permitsRecommendationInputs()||budget==null||coordinator==null)return 0;
        var reservation=tx.write(()->budget.reserveEmbedding(selected.size()));if(!reservation.accepted())return 0;
        long deadline=System.nanoTime()+Duration.ofSeconds(15).toNanos();
        var request=coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.RECOMMENDATION_EMBEDDING,deadline,Thread.currentThread()::isInterrupted));
        if(!(request instanceof AdmissionResult.Granted granted))return 0;
        try(var lease=granted.lease()){
            var result=PaidRecommendationCalls.guardedEmbedding(coordinator,lease,embedding,selected.stream().map(MaintainRecommendationPlacesUseCase.Update::document).toList(),Duration.ofNanos(Math.max(1,deadline-System.nanoTime())));
            if(result.failure()!=null||result.vectors().size()!=selected.size())return 0;
            int stored=0;for(int i=0;i<selected.size();i++){
                var update=selected.get(i);var vector=result.vectors().get(i);
                if(tx.write(()->places.storeVector(update.placeId(),update.inputHash(),vector.values())))stored++;
            }return stored;
        }
    }
    private static List<MaintainRecommendationPlacesUseCase.Update> pending(List<MaintainRecommendationPlacesUseCase.Update> updates){
        var byId=new LinkedHashMap<UUID,MaintainRecommendationPlacesUseCase.Update>();for(var u:updates)if(u.needsEmbedding()&&u.placeId()!=null)byId.put(u.placeId(),u);
        if(byId.size()>20)throw new IllegalArgumentException("Embedding batch must be 1..20");return List.copyOf(byId.values());
    }
    @Override public void close(){executor.shutdownNow();}
}
