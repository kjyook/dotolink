package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.recommendation.application.port.in.*;
import java.util.*;

/** Source-pushed access snapshots bracket model I/O; no lease/transaction spans the provider call. */
public final class SharedRecommendationApiAdapter implements RecommendationUseCase {
    private final RecommendationUseCase core;
    private final PrepareRecommendationUseCase preparation;
    private final SharedRecommendationUseCase source;
    private final RecommendationSourcePermissions legacy;
    private final NeutralEnrichmentTransactions tx;
    public SharedRecommendationApiAdapter(RecommendationUseCase core,PrepareRecommendationUseCase preparation,SharedRecommendationUseCase source,
            RecommendationSourcePermissions legacy,NeutralEnrichmentTransactions tx){this.core=core;this.preparation=preparation;this.source=source;this.legacy=legacy;this.tx=tx;}
    public String preference(UUID owner){return core.preference(owner);}
    public String preference(UUID owner,String text){return core.preference(owner,text);}
    private record Start(Map<UUID,SharedRecommendationUseCase.Proof> proof,PrepareRecommendationUseCase.Pending pending){}
    public Result recommend(Request request){
        if(!source.enabled())return core.recommend(request);
        Start start;
        try(var lease=source.beginRead()){
            start=tx.read(()->{
                var savedBy = request.scope() == Scope.MY_PLACES ? Optional.of(request.owner()) : Optional.<UUID>empty();
                var proof=source.eligible(savedBy);var ids=new HashSet<UUID>();proof.values().forEach(p->ids.add(p.snapshotId()));
                return new Start(proof,preparation.prepare(request,new RecommendationSourcePermissions(legacy.permissions(),ids,proof.keySet())));
            });
        }catch(RecommendationUseCase.Unavailable unavailable){throw unavailable;}
        catch(RuntimeException unavailable){throw new RecommendationUseCase.Unavailable();}
        var result=start.pending().complete();if(result.items().isEmpty())return result;
        Set<UUID> allowed;
        try(var lease=source.beginRead()){
            var selected=result.items().stream().map(Item::placeId).filter(start.proof()::containsKey).map(start.proof()::get).toList();
            allowed=tx.read(()->source.accessible(selected));
        }catch(RuntimeException unavailable){throw new RecommendationUseCase.Unavailable();}
        var items=result.items().stream().filter(i->!start.proof().containsKey(i.placeId())||allowed.contains(i.placeId())).toList();
        return new Result(items.isEmpty()?"EMPTY":result.status(),result.scope(),result.mode(),items.isEmpty()?null:result.method(),items);
    }
}
