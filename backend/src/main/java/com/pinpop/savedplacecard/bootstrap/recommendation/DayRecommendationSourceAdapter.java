package com.pinpop.savedplacecard.bootstrap.recommendation;

import com.pinpop.savedplacecard.application.port.in.recommendation.ReadDayRecommendationPlacesUseCase;
import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase;
import com.pinpop.recommendation.application.port.in.*;
import java.util.*;
import org.springframework.transaction.support.TransactionTemplate;

/** No source lease or database transaction survives into provider I/O. */
public final class DayRecommendationSourceAdapter implements DayRecommendationUseCase {
    private final PrepareDayRecommendationUseCase core;private final ReadDayRecommendationPlacesUseCase places;
    private final SharedRecommendationUseCase shared;private final RecommendationSourcePermissions legacy;private final TransactionTemplate tx;
    public DayRecommendationSourceAdapter(PrepareDayRecommendationUseCase core,ReadDayRecommendationPlacesUseCase places,SharedRecommendationUseCase shared,
            RecommendationSourcePermissions legacy,TransactionTemplate tx){this.core=core;this.places=places;this.shared=shared;this.legacy=legacy;this.tx=tx;}
    private record Start(ReadDayRecommendationPlacesUseCase.Snapshot places,Map<UUID,SharedRecommendationUseCase.Proof> proofs,PrepareDayRecommendationUseCase.Pending pending) { }
    public Result recommend(Request request){
        Start start;
        try(var lease=readLease()){
            start=tx.execute(status->{
                var snapshot=places.freeze(request.owner(),request.external(),request.deadlineNanos());
                var savedBy = request.external() ? Optional.<UUID>empty() : Optional.of(request.owner());
                var proof=shared==null||!shared.enabled()?Map.<UUID,SharedRecommendationUseCase.Proof>of():shared.eligible(savedBy);
                var snapshots=new HashSet<UUID>();proof.values().forEach(p->snapshots.add(p.snapshotId()));
                var basic=snapshot.places().stream().map(p->new PrepareDayRecommendationUseCase.Basic(p.cardId(),p.publicPlaceId(),p.name(),p.address(),p.category(),p.providerCategoryRaw(),
                    p.coordinate()==null?null:new Coordinate(p.coordinate().lat(),p.coordinate().lng(),p.coordinate().kind()))).toList();
                return new Start(snapshot,proof,core.prepare(request,new PrepareDayRecommendationUseCase.Input(snapshot.dataEpoch(),basic,new RecommendationSourcePermissions(legacy.permissions(),snapshots,proof.keySet()))));
            });
        }
        var completed=start.pending().complete();var result=completed.result();if(result.items().isEmpty())return result;
        try(var lease=readLease()){
            var allowed=tx.execute(status->{
                var keys=result.items().stream().filter(i->!"NAVER".equals(i.source())||i.cardId()!=null).map(i->i.cardId()==null?"public:"+i.publicPlaceId():"card:"+i.cardId()).toList();
                var access=places.accessible(request.owner(),start.places(),keys,request.deadlineNanos());
                if(!access.epochMatches())return Set.<String>of();var readable=access.places();
                var used = result.items().stream().map(item -> completed.vectorPlaces().get(item.candidateId()))
                        .filter(Objects::nonNull).distinct().map(start.proofs()::get).filter(Objects::nonNull).toList();
                var permitted=used.isEmpty()?Set.<UUID>of():shared.accessible(used);var ids=new HashSet<String>();
                for(var item:result.items()){
                    var document=completed.vectorPlaces().get(item.candidateId());
                    if(document!=null&&start.proofs().containsKey(document)&&!permitted.contains(document))continue;
                    if(document!=null&&completed.documentOnlyCandidates().contains(item.candidateId())||"NAVER".equals(item.source())&&item.cardId()==null||readable.contains(item.cardId()==null?"public:"+item.publicPlaceId():"card:"+item.cardId()))ids.add(item.candidateId());
                }
                return ids;
            });
            return result.retain(allowed);
        }
    }
    private SharedRecommendationUseCase.Lease readLease(){return shared==null||!shared.enabled()?()->{}:shared.beginRead();}
}
