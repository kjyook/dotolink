package com.pinpop.placeresolution.application.port.out.neutral;

import java.util.UUID;

@FunctionalInterface
public interface NeutralPlaceAuthorityStore {
    Snapshot current(UUID owner);
    record Snapshot(UUID epoch,long generation,boolean producerEnabled,boolean rightsPurged) {
        public Snapshot{if(epoch==null||generation<0)throw new IllegalArgumentException("invalid neutral authority state");}
    }
}
