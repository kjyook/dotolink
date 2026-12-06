package com.pinpop.savedplacecard.application.port.out.courseprojection;

import java.util.List;
import java.util.UUID;

public interface CoursePlaceProjectionRepository {
    List<Card> read(UUID owner, List<UUID> ids, boolean lock);
    default List<Card> read(UUID owner,List<UUID> ids,boolean lock,boolean neutral){return read(owner,ids,lock);}
    default List<Card> read(UUID owner,List<UUID> ids,boolean lock,boolean neutral,boolean tiktok){
        if (tiktok) throw new Failure(false,null);
        return read(owner,ids,lock,neutral);
    }
    record Card(UUID id, boolean active, String origin, String name, String privateAddress,
            String road, String lot, String category, String groupCode, String groupName, String preview,UUID dataEpoch,com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Card neutral,String sourcePlatform,String sourceUrl) {
        public Card(UUID id,boolean active,String origin,String name,String privateAddress,String road,String lot,String category,String code,String group,String preview,UUID epoch,com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Card neutral){this(id,active,origin,name,privateAddress,road,lot,category,code,group,preview,epoch,neutral,null,null);}
        public Card(UUID id,boolean active,String origin,String name,String privateAddress,String road,String lot,String category,String code,String group,String preview){this(id,active,origin,name,privateAddress,road,lot,category,code,group,preview,null,null);}
    }
    final class Failure extends RuntimeException {
        private final boolean temporary;
        public Failure(boolean temporary, Throwable cause) { super("course projection unavailable", cause); this.temporary = temporary; }
        public boolean temporary() { return temporary; }
    }
}
