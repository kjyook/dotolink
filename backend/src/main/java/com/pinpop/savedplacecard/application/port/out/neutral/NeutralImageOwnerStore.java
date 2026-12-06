package com.pinpop.savedplacecard.application.port.out.neutral;
import java.util.*;
/** Bounded owner batch; rights commitment and coverage verification use a constant number of statements. */
public interface NeutralImageOwnerStore {
    List<Card> ownedActive(UUID owner,List<UUID> cards);
    List<NeutralPlacePersistenceStore.Right> rights(UUID owner,UUID epoch,List<UUID> cards);
    default Map<UUID,UUID> publicIds(UUID owner,UUID epoch,List<UUID> cards){return Map.of();}
    default boolean admitSharedRefresh(UUID owner,UUID epoch,UUID request){return false;}
    record Card(UUID id,String origin,UUID epoch,UUID binding){}
}
