package com.pinpop.placeidentity.application.service;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.placeidentity.application.port.out.SharedPlaceInputStore;
import java.time.*;
import java.util.*;
/** The public query-policy port pins only actual limits, without legacy profile synthesis. */
public final class SharedPlaceInputService implements ReadSharedPlaceInputUseCase {
    private final SharedPlaceInputStore store;private final QueryPolicy policy;private final Clock clock;
    public SharedPlaceInputService(SharedPlaceInputStore store,QueryPolicy policy,Clock clock){this.store=store;this.policy=policy;this.clock=clock;}
    public Optional<Input> cold(UUID epoch,UUID id){if(!store.currentEpoch(epoch))return Optional.empty();Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);return policy.pin(now).flatMap(pin->store.cold(id).map(i->i.withQueryRights(pin))).filter(i->i.permitted()&&policy.current(i.queryRights(),now));}
    public Map<UUID,Input> coldBatch(UUID epoch,List<UUID> ids){
        if(ids.isEmpty())return Map.of();if(ids.size()>200)throw new IllegalArgumentException("input batch limit");
        if(!store.currentEpoch(epoch))return Map.of();
        Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var pin=policy.pin(now);if(pin.isEmpty()||!policy.current(pin.orElseThrow(),now))return Map.of();
        var result=new LinkedHashMap<UUID,Input>();
        store.coldBatch(ids).forEach((id,input)->{var bound=input.withQueryRights(pin.orElseThrow());if(bound.permitted())result.put(id,bound);});
        return result;
    }
    public Map<UUID,Boolean> currentBatch(UUID epoch,List<Input> pins){
        if(pins.isEmpty())return Map.of();if(pins.size()>200)throw new IllegalArgumentException("input batch limit");
        boolean currentEpoch=store.currentEpoch(epoch);Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var result=new HashMap<UUID,Boolean>();
        for(var input:pins)result.put(input.publicPlaceId(),currentEpoch&&input.permitted()&&policy.current(epoch,input,now));
        return result;
    }
    public boolean current(UUID epoch,Input input){return input!=null&&input.permitted()&&store.currentEpoch(epoch)&&policy.current(epoch,input,clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));}
    public Optional<String> category(UUID epoch,UUID publicId){
        if(!store.currentEpoch(epoch))return Optional.empty();Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        return policy.pin(now).filter(pin->policy.current(pin,now)).flatMap(pin->store.category(publicId));
    }
}
