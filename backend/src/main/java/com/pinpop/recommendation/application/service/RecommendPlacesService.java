package com.pinpop.recommendation.application.service;

import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.domain.*;
import java.time.*;
import java.util.*;
import static com.pinpop.recommendation.application.port.in.RecommendationUseCase.*;

/** A short repeatable-read snapshot, provider I/O outside transactions, then access-only recheck. */
public final class RecommendPlacesService implements RecommendationUseCase,PrepareRecommendationUseCase {
    private final RecommendationStore store;
    private final RecommendationTransactions tx;
    private final RecommendationCalls calls;
    private final RecommendationSelection selection;
    private final RecommendationSourcePermissions permissions;
    private final Clock clock;
    public RecommendPlacesService(RecommendationStore store,RecommendationTransactions tx,RecommendationCalls calls,
            RecommendationSelection selection,RecommendationSourcePermissions permissions,Clock clock){
        this.store=store;this.tx=tx;this.calls=calls;this.selection=selection;this.permissions=permissions;this.clock=clock;
    }
    @Override public String preference(UUID owner){return tx.read(()->store.preference(owner).text());}
    @Override public String preference(UUID owner,String text){
        String clean=Objects.requireNonNullElse(RecommendationDocument.optional(text),"");
        if(clean.codePointCount(0,clean.length())>500)throw new Invalid();
        return tx.write(()->{store.preference(owner,clean);return clean;});
    }
    private record Snapshot(RecommendationStore.Preference preference,List<RecommendationStore.Frozen> places) { }
    @Override public Result recommend(Request request){return prepare(request,permissions).complete();}
    @Override public Pending prepare(Request request,RecommendationSourcePermissions access){
        Instant started=clock.instant();
        var allowed=access.permissions().stream().filter(p->p.activeAt(started)).map(p->new RecommendationDocument.SourcePermission(p.source(),p.profileId(),p.revision(),p.validUntil())).toList();
        var snapshot=tx.read(()->new Snapshot(store.preference(request.owner()),access.sharedSnapshots().isEmpty()?store.ready(request.owner(),request.scope()==Scope.MY_PLACES,request.region(),request.category(),started,allowed):store.ready(request.owner(),request.scope()==Scope.MY_PLACES,request.region(),request.category(),started,allowed,access.sharedSnapshots())));
        return ()->complete(request,access,allowed,snapshot);
    }
    private Result complete(Request request,RecommendationSourcePermissions access,List<RecommendationDocument.SourcePermission> allowed,Snapshot snapshot){
        String preference=snapshot.preference().text();
        if(request.query().isEmpty()&&preference.isEmpty())throw new Invalid();
        if(snapshot.places().isEmpty())return empty(request);
        try(var session=calls.open(request.owner(),request.deadlineNanos())){
            Vector768 query=null,pref=snapshot.preference().vector();
            String prefHash=preference.isEmpty()?null:RecommendationDocument.preferenceHash(preference);
            boolean needsPref=!preference.isEmpty()&&(pref==null||!prefHash.equals(snapshot.preference().embeddingHash()));
            var inputs=new ArrayList<String>();
            if(!request.query().isEmpty())inputs.add(RecommendationDocument.query(request.query()));
            if(needsPref)inputs.add(RecommendationDocument.query(preference));
            if(!inputs.isEmpty()){
                var embedded=session.embed(inputs,remaining(request));
                if(embedded.failure()!=null||embedded.vectors().size()!=inputs.size())throw new Unavailable();
                int index=0;if(!request.query().isEmpty())query=embedded.vectors().get(index++);
                if(needsPref){pref=embedded.vectors().get(index);Vector768 cached=pref;
                    tx.write(()->store.preferenceVector(request.owner(),preference,prefHash,cached));}
            }
            var ranked=store.rank(snapshot.places(),query,pref);
            var byId=new HashMap<UUID,RecommendationStore.Frozen>();snapshot.places().forEach(p->byId.put(p.placeId(),p));
            var candidates=ranked.stream().map(r->byId.get(r.placeId())).filter(Objects::nonNull).toList();
            List<RecommendationSelection.Chosen> chosen;String method="AI";
            try {
                String output=session.generate(request.query(),preference,request.mode().name(),candidates.stream()
                        .map(p->new RecommendationCalls.Candidate(p.placeId(),p.document())).toList(),remaining(request));
                chosen=selection.parse(output,candidates.stream().map(RecommendationStore.Frozen::placeId).toList(),request.mode().limit());
            }catch(RuntimeException failed){
                method="SIMILARITY";
                chosen=candidates.stream().limit(request.mode().limit()).map(p->new RecommendationSelection.Chosen(p.placeId(),"요청·선호와 유사한 장소입니다.")).toList();
            }
            var ids=chosen.stream().map(RecommendationSelection.Chosen::placeId).toList();
            var accessible=tx.read(()->access.sharedPlaces().isEmpty()?store.accessible(request.owner(),request.scope()==Scope.MY_PLACES,ids,clock.instant(),allowed):store.accessible(request.owner(),request.scope()==Scope.MY_PLACES,ids,clock.instant(),allowed,access.sharedPlaces()));
            var items=new ArrayList<Item>();
            for(var item:chosen)if(accessible.containsKey(item.placeId())&&RecommendationDocument.before(clock.instant(),byId.get(item.placeId()).permittedUntil())){
                var p=byId.get(item.placeId());
                boolean sameCard=Objects.equals(p.cardId(),accessible.get(p.placeId()));
                if(request.scope()==Scope.MY_PLACES&&!sameCard)continue;
                items.add(new Item(p.placeId(),sameCard?p.cardId():null,p.name(),p.address(),item.reason()));
            }
            return items.isEmpty()?empty(request):new Result("READY",request.scope(),request.mode(),method,items);
        }
    }
    private static Duration remaining(Request request){long nanos=Math.min(Duration.ofSeconds(15).toNanos(),request.deadlineNanos()-System.nanoTime());if(nanos<=0)throw new Unavailable();return Duration.ofNanos(nanos);}
    private static Result empty(Request request){return new Result("EMPTY",request.scope(),request.mode(),null,List.of());}
}
