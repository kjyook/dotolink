package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import java.util.*;
/** Validate every basic card before optional enrichment reads. One snapshot; no provider or mutation. */
public final class QueryNeutralPlaceImagesService implements QueryNeutralPlaceImagesUseCase {
    private final NeutralPlaceTransactions transactions;private final NeutralImageOwnerStore owners;
    private final NeutralPlaceAccessUseCase access;private final ReadNeutralEnrichmentUseCase enrichment;private final String origin;
    public QueryNeutralPlaceImagesService(NeutralPlaceTransactions tx,NeutralImageOwnerStore owners,NeutralPlaceAccessUseCase access,ReadNeutralEnrichmentUseCase enrichment,String origin){
        transactions=tx;this.owners=owners;this.access=access;this.enrichment=enrichment;
        String safe;try{safe=PlaceImageBatch.origin(origin);}catch(RuntimeException unavailable){safe=null;}this.origin=safe;
    }
    @Override public Result query(PlaceImageBatch.Query query,boolean neutralContract){
        try{return transactions.read(System.nanoTime()+2_000_000_000L,()->read(query,neutralContract));}
        catch(NeutralPlaceAccessUseCase.Rejected denied){return denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Rejected.EPOCH_CHANGED:Rejected.RIGHTS_UNAVAILABLE;}
        catch(NeutralPlacePersistenceStore.RightsUnavailable denied){return Rejected.RIGHTS_UNAVAILABLE;}
        catch(RuntimeException failed){return Rejected.UNAVAILABLE;}
    }
    private Result read(PlaceImageBatch.Query query,boolean neutralContract){
        var cards=new LinkedHashMap<UUID,NeutralImageOwnerStore.Card>();
        for(var c:owners.ownedActive(query.ownerId(),query.cardIds()))if(!query.cardIds().contains(c.id())||cards.put(c.id(),c)!=null)throw new IllegalStateException("image owner scope");
        if(cards.size()!=query.cardIds().size())return Rejected.NOT_FOUND;
        boolean naver=cards.values().stream().anyMatch(c->"NAVER".equals(c.origin()));
        if(!neutralContract)return naver?Rejected.CONTRACT_REQUIRED:Legacy.INSTANCE;
        if(cards.values().stream().anyMatch(c->"KAKAO".equals(c.origin())))return Rejected.CONTRACT_RETIRED;
        if(cards.values().stream().anyMatch(c->!Set.of("NAVER","USER_CONFIRMED").contains(c.origin())))return Rejected.UNAVAILABLE;
        if(access==null)return Rejected.UNAVAILABLE;
        var state=access.state(query.ownerId());var neutral=cards.values().stream().filter(c->"NAVER".equals(c.origin())).toList();
        if(neutral.stream().anyMatch(c->!state.dataEpoch().equals(c.epoch())))return Rejected.EPOCH_CHANGED;
        if(neutral.stream().anyMatch(c->c.binding()==null))return Rejected.RIGHTS_UNAVAILABLE;
        var rights=owners.rights(query.ownerId(),state.dataEpoch(),neutral.stream().map(NeutralImageOwnerStore.Card::id).toList());
        if(!neutral.isEmpty())access.require(query.ownerId(),state.dataEpoch(),SaveNaverMapPlaceService.rights(rights),false);
        var bindings=neutral.stream().map(NeutralImageOwnerStore.Card::binding).distinct().toList();
        Map<UUID,ReadNeutralEnrichmentUseCase.ImageSet> current=Map.of();
        if(enrichment!=null&&origin!=null&&!bindings.isEmpty()){
            current=enrichment.images(query.ownerId(),state.dataEpoch(),bindings);
            if(!current.keySet().equals(new HashSet<>(bindings)))return Rejected.UNAVAILABLE;
        }
        var items=new ArrayList<PlaceImageBatch.Item>();
        for(var id:query.cardIds()){
            var c=cards.get(id);
            var set=c.binding()==null?new ReadNeutralEnrichmentUseCase.ImageSet("NOT_COLLECTED",List.of()):current.getOrDefault(c.binding(),ReadNeutralEnrichmentUseCase.ImageSet.skipped());
            var status=PlaceImageBatch.Status.valueOf(set.status());
            if(set.images().size()>3||status==PlaceImageBatch.Status.READY&&set.images().isEmpty()||(status==PlaceImageBatch.Status.NOT_COLLECTED||status==PlaceImageBatch.Status.SKIPPED)&&!set.images().isEmpty())return Rejected.UNAVAILABLE;
            var projection=new ArrayList<PlaceImageBatch.Image>();var seen=new HashSet<UUID>();
            for(var a:set.images()){
                if(a.id()==null||!seen.add(a.id())||a.order()!=projection.size()+1||a.width()<1||a.height()<1||a.width()>1280||a.height()>1280||!("place-images/v1/"+a.id()+".webp").equals(a.objectKey()))return Rejected.UNAVAILABLE;
                projection.add(new PlaceImageBatch.Image(a.id(),origin+"/"+a.objectKey(),a.width(),a.height(),a.order(),"장소 사진 "+a.order()));
            }
            items.add(new PlaceImageBatch.Item(id,status,projection));
        }
        return new Found(state.dataEpoch(),items);
    }
}
