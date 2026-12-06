package com.pinpop.placeresolution.application.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import com.pinpop.placeresolution.application.port.in.MapPlaceSearchUseCase;
import com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase.Selection;
import com.pinpop.placeresolution.application.port.out.lookup.*;
import com.pinpop.placeresolution.application.service.proof.MapPlaceSelectionProofService;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.MapSavedOverlayStore;

/** One bounded search transaction in memory; only the explicit save entry can persist a place. */
public final class MapPlaceSearchService implements MapPlaceSearchUseCase, AutoCloseable {
    // Bound pending DB reads independently of request/provider lanes, including connection waits.
    private final java.util.concurrent.ThreadPoolExecutor overlayReads=new java.util.concurrent.ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,
        new java.util.concurrent.SynchronousQueue<>(),task->{var thread=new Thread(task,"map-saved-overlay");thread.setDaemon(true);return thread;});
    @Override public void close(){overlayReads.shutdownNow();}
    private final BooleanSupplier enabled;private final SyncExtractionAdmission admission;
    private final ProviderConcurrencyCoordinator concurrency;private final KakaoLookupDispatcher dispatcher;
    private final MapPlaceSelectionProofService proofs;private final java.util.function.Supplier<MapSavedOverlayStore> overlays;private final Clock clock;
    public MapPlaceSearchService(BooleanSupplier enabled,SyncExtractionAdmission admission,ProviderConcurrencyCoordinator concurrency,
            KakaoLookupDispatcher dispatcher,MapPlaceSelectionProofService proofs,java.util.function.Supplier<MapSavedOverlayStore> overlays,Clock clock){
        this.enabled=enabled;this.admission=admission;this.concurrency=concurrency;this.dispatcher=dispatcher;this.proofs=proofs;this.overlays=overlays;this.clock=clock;
    }
    public boolean available(){return enabled.getAsBoolean()&&proofs.available()&&overlays.get()!=null;}
    public Result search(Command command){
        try{
            PlaceLookupContract.requireWellFormedUnicode(command.query(),"query");
            if(command.ownerId()==null||command.query().codePointCount(0,command.query().length())<2
                ||PlaceLookupContract.utf8Length(command.query())>512||command.query().codePoints().anyMatch(Character::isISOControl)) return new Rejected(Code.MAP_SEARCH_REQUEST_INVALID);
        }catch(RuntimeException invalid){return new Rejected(Code.MAP_SEARCH_REQUEST_INVALID);}
        if(!enabled.getAsBoolean()||!proofs.available())return new Rejected(Code.MAP_SEARCH_UNAVAILABLE);
        var overlay=overlays.get();if(overlay==null)return new Rejected(Code.MAP_SEARCH_UNAVAILABLE);
        long deadline=Math.min(command.deadlineNanos(),System.nanoTime()+TimeUnit.SECONDS.toNanos(8));
        BooleanSupplier cancelled=()->command.cancelled().getAsBoolean()||System.nanoTime()>=deadline;
        try(var paid=admission.admit(command.ownerId(),PaidExtractionOperation.MAP_PLACE_SEARCH,cancelled);var boundary=paid.enterProviderBoundary()){
            var admitted=concurrency.acquireRequest(new RequestAdmissionCommand(ProviderRoute.MAP_PLACE_SEARCH,deadline,cancelled::getAsBoolean));
            if(!(admitted instanceof AdmissionResult.Granted granted))return new Rejected(Code.MAP_SEARCH_TIMED_OUT);
            AdmissionLease lease=granted.lease();KakaoLookupDispatcher.LookupHandle handle=null;
            try{
                UUID search=UUID.randomUUID();long providerDeadline=deadline-250_000_000L;
                handle=submit(lease,1,command.query(),PlaceLookupCommand.Kind.MAP_KEYWORD,providerDeadline,cancelled);
                var result=await(handle,providerDeadline);
                handle.completionStage().get(Math.max(1,providerDeadline-System.nanoTime()),TimeUnit.NANOSECONDS);if(cancelled.getAsBoolean())return new Rejected(Code.MAP_SEARCH_TIMED_OUT);
                if(!(result instanceof PlaceLookupResult.Delivered delivered))return failure(result);
                var selection=delivered.delivery().select(o->ObservationRetentionPolicy.Decision.RETAIN);
                if(selection.rejectionReasonCounts().malformedDocument()>0||selection.rejectionReasonCounts().invalidPlaceUrl()>0)
                    return new Rejected(Code.MAP_SEARCH_PROVIDER_FAILED);
                var observations=selection.retained();
                if(observations.isEmpty()){
                    handle=submit(lease,2,command.query(),PlaceLookupCommand.Kind.MAP_ADDRESS,providerDeadline,cancelled);
                    result=await(handle,providerDeadline);if(cancelled.getAsBoolean())return new Rejected(Code.MAP_SEARCH_TIMED_OUT);
                    if(!(result instanceof PlaceLookupResult.AddressDelivered addresses))return failure(result);
                    List<Item> items=new ArrayList<>();
                    for(var item:addresses.locations()){
                        String display=item.buildingName()==null||item.buildingName().isBlank()?"주소 위치":item.buildingName();
                        items.add(new Address("map:"+search+":address:"+item.rank(),"ADDRESS",display,item.address(),new BigDecimal(item.longitude()),new BigDecimal(item.latitude())));
                    }
                    if(items.size()>3)return new Rejected(Code.MAP_SEARCH_PROVIDER_FAILED);
                    return response(new Response("pinpop-map-place-search.v1",search,items.isEmpty()?"NO_RESULTS":"FOUND",items,null,null),cancelled);
                }
                long at=clock.instant().getEpochSecond();List<Selection> selections=new ArrayList<>();var seen=new java.util.HashSet<String>();
                for(var o:observations)if(seen.add(o.providerPlaceId()))selections.add(new Selection("map:"+search+":place:"+o.providerPlaceId(),o.providerPlaceId(),o.placeName(),o.categoryName(),
                    o.categoryGroupCode(),o.categoryGroupName(),o.phone(),o.addressName(),o.roadAddressName(),o.longitude(),o.latitude(),o.placeUrl().toString(),o.providerRank(),at));
                Map<String,UUID> saved;
                try{saved=overlay(command,overlay,selections.stream().map(Selection::providerPlaceId).toList(),deadline,cancelled);}
                catch(java.util.concurrent.CancellationException timedOut){return new Rejected(Code.MAP_SEARCH_TIMED_OUT);}
                catch(RuntimeException unavailable){return new Rejected(Code.MAP_SEARCH_UNAVAILABLE);}
                if(cancelled.getAsBoolean())return new Rejected(Code.MAP_SEARCH_TIMED_OUT);
                MapPlaceSelectionProofService.Issued proof;
                try { proof=proofs.issue(command.ownerId(),search,selections); }
                catch(IllegalArgumentException malformed){return new Rejected(Code.MAP_SEARCH_PROVIDER_FAILED);}
                List<Item> items=selections.stream().<Item>map(o->new Place(o.resultId(),"KAKAO_PLACE",o.providerPlaceId(),o.placeName(),o.categoryName(),o.addressName(),o.roadAddressName(),
                    o.longitude(),o.latitude(),o.placeUrl(),saved.get(o.providerPlaceId()))).toList();
                return response(new Response("pinpop-map-place-search.v1",search,"FOUND",items,proof.token(),Instant.ofEpochSecond(proof.expiresAt())),cancelled);
            }finally{finish(lease,handle);}
        }catch(SyncExtractionAdmissionException rejection){
            return new Rejected(rejection.code().status()==429?Code.MAP_SEARCH_RATE_LIMITED:Code.MAP_SEARCH_UNAVAILABLE,
                Math.max(1,Math.min(3600,rejection.retryAfterSeconds())), switch (rejection.code()) {
                    case SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, SYNC_EXTRACTION_CONCURRENCY_LIMITED -> true;
                    default -> false;
                });
        }catch(RecoveryJson.TooLarge oversized){return new Rejected(Code.MAP_SEARCH_RESULT_TOO_LARGE);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();return new Rejected(Code.MAP_SEARCH_TIMED_OUT);}
        catch(java.util.concurrent.TimeoutException|java.util.concurrent.CancellationException timeout){return new Rejected(Code.MAP_SEARCH_TIMED_OUT);}
        catch(java.util.concurrent.ExecutionException failed){return new Rejected(Code.MAP_SEARCH_PROVIDER_FAILED);}
        catch(RuntimeException failed){return new Rejected(Code.MAP_SEARCH_INTERNAL_ERROR);}
    }
    private Map<String,UUID> overlay(Command command,MapSavedOverlayStore store,List<String> ids,long deadline,BooleanSupplier cancelled)
            throws InterruptedException,java.util.concurrent.TimeoutException {
        var pending=overlayReads.submit(()->store.find(command.ownerId(),ids,deadline,cancelled));
        try {
            while(!cancelled.getAsBoolean()) {
                long remaining=deadline-System.nanoTime();if(remaining<=0)break;
                try{return pending.get(Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(25)),TimeUnit.NANOSECONDS);}
                catch(java.util.concurrent.TimeoutException tick){ }
                catch(java.util.concurrent.ExecutionException failed){throw new IllegalStateException("map overlay unavailable");}
            }
            throw new java.util.concurrent.TimeoutException();
        } finally { if(!pending.isDone())pending.cancel(true); }
    }
    private KakaoLookupDispatcher.LookupHandle submit(AdmissionLease lease,int ordinal,String query,PlaceLookupCommand.Kind kind,long deadline,BooleanSupplier cancelled){
        long remaining=deadline-System.nanoTime();if(remaining<=0)throw new java.util.concurrent.CancellationException();
        return dispatcher.submit(lease,ordinal,new PlaceLookupCommand(query,Duration.ofNanos(remaining),cancelled::getAsBoolean,deadline,System::nanoTime,kind),deadline,cancelled::getAsBoolean);
    }
    private static PlaceLookupResult await(KakaoLookupDispatcher.LookupHandle handle,long deadline)throws java.util.concurrent.ExecutionException,InterruptedException,java.util.concurrent.TimeoutException{
        return handle.future().get(Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
    }
    private static Result failure(PlaceLookupResult result){
        if(result instanceof PlaceLookupResult.TooLarge)return new Rejected(Code.MAP_SEARCH_RESULT_TOO_LARGE);
        if(result instanceof PlaceLookupResult.Failed failed)return new Rejected(switch(failed.failure().reason()){
            case CANCELLED,TIMED_OUT->Code.MAP_SEARCH_TIMED_OUT;case RATE_LIMITED->Code.MAP_SEARCH_RATE_LIMITED;case TRANSPORT_FAILED,PROTOCOL_ERROR->Code.MAP_SEARCH_PROVIDER_FAILED;
        });
        return new Rejected(Code.MAP_SEARCH_PROVIDER_FAILED);
    }
    private static Result response(Response response,BooleanSupplier cancelled){
        RecoveryJson.encode(response,65536);return cancelled.getAsBoolean()?new Rejected(Code.MAP_SEARCH_TIMED_OUT):response;
    }
    private void finish(AdmissionLease lease,KakaoLookupDispatcher.LookupHandle handle){
        boolean interrupted=Thread.interrupted();
        try{
            if(handle!=null){
                if(!handle.future().isDone())handle.cancel();
                try{handle.completionStage().get(250,TimeUnit.MILLISECONDS);}
                catch(InterruptedException cancelled){interrupted=true;}
                catch(java.util.concurrent.ExecutionException|java.util.concurrent.TimeoutException pending){ }
                // Completion belongs to the dispatcher even when the caller's lease is already closed.
                handle.completionStage().whenComplete((ignored,failure)->dispatcher.completeRequest(lease));
            }else dispatcher.completeRequest(lease);
        }finally{lease.close();if(interrupted)Thread.currentThread().interrupt();}
    }
}
