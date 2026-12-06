package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;
/** All requested cards are authorized before a shared root, receipt, or object is consulted. */
public final class SharedSavedPlaceEnrichmentService implements SharedSavedPlaceEnrichmentUseCase {
    private final NeutralPlaceTransactions tx;private final NeutralImageOwnerStore owners;
    private final NeutralPlaceAccessUseCase access;private final ReadSharedEnrichmentUseCase reader;private final ScheduleSharedEnrichmentUseCase scheduler;
    public SharedSavedPlaceEnrichmentService(NeutralPlaceTransactions tx,NeutralImageOwnerStore owners,NeutralPlaceAccessUseCase access,
            ReadSharedEnrichmentUseCase reader,ScheduleSharedEnrichmentUseCase scheduler){this.tx=tx;this.owners=owners;this.access=access;this.reader=reader;this.scheduler=scheduler;}
    private java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> intents=()->null;
    public SharedSavedPlaceEnrichmentService withEnrichmentIntents(java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> value){intents=Objects.requireNonNull(value);return this;}
    private record Authorized(UUID epoch,Map<UUID,UUID> publicIds){}
    private Authorized authorize(UUID owner,List<UUID> ids){
        if(ids.isEmpty()||ids.size()>50||new HashSet<>(ids).size()!=ids.size())throw new IllegalArgumentException("shared card scope");
        var cards=owners.ownedActive(owner,ids);
        if(cards.size()!=ids.size()||!new HashSet<>(cards.stream().map(NeutralImageOwnerStore.Card::id).toList()).equals(new HashSet<>(ids)))throw new Rejected(Code.NOT_FOUND);
        if(cards.stream().anyMatch(c->"KAKAO".equals(c.origin())))throw new Rejected(Code.CONTRACT_RETIRED);
        if(cards.stream().anyMatch(c->!Set.of("NAVER","USER_CONFIRMED").contains(c.origin())))throw new Rejected(Code.UNAVAILABLE);
        var state=access.state(owner);var neutral=cards.stream().filter(c->"NAVER".equals(c.origin())).toList();
        if(neutral.stream().anyMatch(c->!state.dataEpoch().equals(c.epoch())))throw new Rejected(Code.DATA_EPOCH_CHANGED);
        var neutralIds=neutral.stream().map(NeutralImageOwnerStore.Card::id).toList();
        if(!neutralIds.isEmpty())access.require(owner,state.dataEpoch(),SaveNaverMapPlaceService.rights(owners.rights(owner,state.dataEpoch(),neutralIds)),false);
        return new Authorized(state.dataEpoch(),owners.publicIds(owner,state.dataEpoch(),neutralIds));
    }
    public Batch query(UUID owner,List<UUID> ids){
        try(var lease=reader.beginRead()){return guarded(()->tx.read(System.nanoTime()+2_000_000_000L,()->{
            var scope=authorize(owner,ids);var batch=reader.read(scope.epoch(),scope.publicIds().values().stream().distinct().toList());
            return new Batch(scope.epoch(),batch.evaluatedAt(),ids.stream().map(id->{
                UUID publicId=scope.publicIds().get(id);return new Row(id,publicId==null?ReadSharedEnrichmentUseCase.Content.absent(null):
                    batch.contents().getOrDefault(publicId,ReadSharedEnrichmentUseCase.Content.absent(publicId)));}).toList());
        }));}
    }
    public ScheduleSharedEnrichmentUseCase.Receipt refresh(UUID owner,UUID card,UUID request){
        return guarded(()->tx.write(System.nanoTime()+2_000_000_000L,()->{
            var scope=authorize(owner,List.of(card));
            if(!owners.admitSharedRefresh(owner,scope.epoch(),request))throw new Rejected(Code.RATE_LIMITED);
            String digest;
            try{digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(("shared-place-v1\n"+card+"\n"+request).getBytes(StandardCharsets.UTF_8)));}
            catch(java.security.NoSuchAlgorithmException unavailable){throw new IllegalStateException("digest unavailable");}
            var command=new ScheduleSharedEnrichmentUseCase.Request(owner,scope.epoch(),card,scope.publicIds().get(card),request,digest);
            var intent=intents.get();
            if(intent!=null&&intent.deferredProductionEnabled()&&command.publicPlaceId()!=null){
                var replay=scheduler.deferredReceipt(command);if(replay.isPresent())return replay.get();
                intent.requestRefresh(owner,card,request.toString(),System.nanoTime()+2_000_000_000L);
                return scheduler.recordDeferredAcceptance(command);
            }
            return scheduler.schedule(command);
        }));
    }
    public ImageGrant image(UUID owner,UUID card,UUID image){
        var projection=query(owner,List.of(card));var item=projection.items().getFirst().content().images().stream()
            .filter(i->i.id().equals(image)).findFirst().orElseThrow(()->new Rejected(Code.NOT_FOUND));
        return new ImageGrant(projection.dataEpoch(),item.objectVersion(),projection.evaluatedAt(),item.displayUntil());
    }
    private static <T>T guarded(Supplier<T> work){
        try{return work.get();}
        catch(NeutralPlaceAccessUseCase.Rejected denied){throw new Rejected(denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Code.DATA_EPOCH_CHANGED:Code.FORBIDDEN);}
        catch(NeutralPlacePersistenceStore.RightsUnavailable denied){throw new Rejected(Code.FORBIDDEN);}
        catch(com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.Rejected denied){
            throw new Rejected(switch(denied.code()){
                case NOT_FOUND -> Code.NOT_FOUND;
                case EPOCH_CHANGED -> Code.DATA_EPOCH_CHANGED;
                case ACCESS_DENIED -> Code.FORBIDDEN;
                case RATE_LIMITED -> Code.RATE_LIMITED;
                case IDEMPOTENCY_CONFLICT, GENERATION_CONFLICT, REQUEST_INVALID -> Code.REQUEST_CONFLICT;
                case UNAVAILABLE -> Code.UNAVAILABLE;
            });
        }
        catch(ScheduleSharedEnrichmentUseCase.Conflict conflict){throw new Rejected(Code.REQUEST_CONFLICT);}
    }
}
