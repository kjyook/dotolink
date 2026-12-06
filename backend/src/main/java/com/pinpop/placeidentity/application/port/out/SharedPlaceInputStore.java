package com.pinpop.placeidentity.application.port.out;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase.Input;
import java.util.*;
public interface SharedPlaceInputStore {
    boolean currentEpoch(UUID epoch);
    Optional<Input> cold(UUID publicPlaceId);
    default Map<UUID,Input> coldBatch(List<UUID> ids){
        var result=new LinkedHashMap<UUID,Input>();for(var id:ids)cold(id).ifPresent(input->result.put(id,input));return result;
    }
    default Optional<String> category(UUID publicPlaceId){return Optional.empty();}
}
