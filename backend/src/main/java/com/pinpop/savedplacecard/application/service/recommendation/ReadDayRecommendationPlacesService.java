package com.pinpop.savedplacecard.application.service.recommendation;

import com.pinpop.savedplacecard.application.port.in.recommendation.ReadDayRecommendationPlacesUseCase;
import com.pinpop.savedplacecard.application.port.out.recommendation.DayRecommendationPlacesStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import java.time.Clock;
import java.util.*;

public final class ReadDayRecommendationPlacesService implements ReadDayRecommendationPlacesUseCase {
    private final DayRecommendationPlacesStore store;private final NeutralPlaceAccessUseCase access;private final Clock clock;
    public ReadDayRecommendationPlacesService(DayRecommendationPlacesStore store,NeutralPlaceAccessUseCase access,Clock clock){this.store=store;this.access=access;this.clock=clock;}
    public Snapshot freeze(UUID owner,boolean includePublic,long deadline){
        check(deadline);var epoch=access.state(owner).dataEpoch();var result=new ArrayList<Place>();var ownedPublic=new HashSet<UUID>();
        for(var row:store.owned(owner,epoch)){
            if(!row.active())continue;
            if("USER_CONFIRMED".equals(row.origin())){result.add(new Place(row.id(),null,row.name(),row.privateAddress(),"OTHER",null,null,List.of()));continue;}
            var card=row.neutral();if(card==null||!epoch.equals(card.epoch()))continue;
            var o=card.observation();
            if(!"NAVER_LOCAL_PUBLIC_V1".equals(card.identityScheme()))continue;
            UUID publicId=NaverPublicPlaceIdentity.fromProjection(o.name(),o.roadAddress(),o.lotAddress()).publicId().value();
            var place=basic(row.id(),publicId,o,card.rights());
            if(permitted(owner,epoch,place,false)){result.add(place);ownedPublic.add(publicId);}
        }
        if(includePublic)for(var entry:store.shared().entrySet()){
            if(ownedPublic.contains(entry.getKey())||!entry.getValue().freshAt(clock.instant()))continue;
            var o=entry.getValue().observation();
            if(!entry.getKey().equals(NaverPublicPlaceIdentity.fromProjection(o.name(),o.roadAddress(),o.lotAddress()).publicId().value()))continue;
            var place=basic(null,entry.getKey(),o,List.of(entry.getValue().right()));
            if(permitted(owner,epoch,place,true))result.add(place);
        }
        check(deadline);return new Snapshot(epoch,result);
    }
    private static Place basic(UUID card,UUID publicId,Observation o,List<com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right> stored){
        var fields=new TreeSet<>(List.of("name","libraryCategory","categoryPolicyVersion"));
        if(o.roadAddress()!=null)fields.add("roadAddress");if(o.lotAddress()!=null)fields.add("lotAddress");
        if(o.providerCategoryRaw()!=null)fields.add("providerCategoryRaw");if(o.longitude()!=null)fields.add("coordinate");
        var rights=stored.stream().filter(r->"NAVER_LOCAL".equals(r.source())&&r.effectiveFieldAllowlist().containsAll(fields))
            .map(r->new ReadDayRecommendationPlacesUseCase.Right("NAVER_LOCAL",r.rightsProfileId(),r.rightsProfileDigest(),List.copyOf(fields),r.validUntil(),r.retentionDeadline())).toList();
        var coordinate=o.longitude()==null?null:new Coordinate(o.latitude().doubleValue(),o.longitude().doubleValue(),o.coordinateKind());
        return new Place(card,publicId,o.name(),o.roadAddress()==null?o.lotAddress():o.roadAddress(),o.libraryCategory(),o.providerCategoryRaw(),coordinate,rights);
    }
    private boolean permitted(UUID owner,UUID epoch,Place p,boolean shared){
        if(p.publicPlaceId()==null)return p.cardId()!=null;
        if(p.rights().isEmpty())return false;
        try{var bindings=p.rights().stream().map(r->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(r.source()),r.profileId(),r.revision(),r.fields(),r.validUntil(),r.retentionDeadline())).toList();
            if(shared)for(var right:bindings)access.requireShared(owner,epoch,right,false);else access.require(owner,epoch,bindings,false);return true;}
        catch(NeutralPlaceAccessUseCase.Rejected denied){return false;}
    }
    public Access accessible(UUID owner,Snapshot snapshot,List<String> selected,long deadline){
        check(deadline);if(!snapshot.dataEpoch().equals(access.state(owner).dataEpoch()))return new Access(false,Set.of());
        var places=snapshot.places().stream().filter(p->selected.contains(p.key())).toList();
        var cards=store.activeCards(owner,snapshot.dataEpoch(),places.stream().map(Place::cardId).filter(Objects::nonNull).toList());
        var publics=store.existingPublic(places.stream().filter(p->p.cardId()==null).map(Place::publicPlaceId).toList());
        var result=new HashSet<String>();for(var p:places)if((p.cardId()!=null?cards.contains(p.cardId()):publics.contains(p.publicPlaceId()))&&permitted(owner,snapshot.dataEpoch(),p,p.cardId()==null))result.add(p.key());
        return new Access(true,result);
    }
    private static void check(long deadline){if(Thread.currentThread().isInterrupted()||deadline-System.nanoTime()<=0)throw new IllegalStateException("Day place deadline exceeded");}
}
