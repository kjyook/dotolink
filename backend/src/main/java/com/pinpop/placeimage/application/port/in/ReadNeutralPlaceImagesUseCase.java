package com.pinpop.placeimage.application.port.in;

import java.time.Instant;
import java.util.*;

/** Private set-owned authority references; the composing owner reader checks them before returning images. */
public interface ReadNeutralPlaceImagesUseCase {
    Map<UUID,Current> current(UUID owner,UUID epoch,Collection<UUID> bindings);
    record Current(String status,UUID jobId,UUID inputObservationId,Instant retentionDeadline,List<UUID> sourceUseIds,List<Asset> images){
        public Current {Objects.requireNonNull(status);sourceUseIds=List.copyOf(sourceUseIds);images=List.copyOf(images);}
    }
    record Asset(UUID id,String objectKey,int order,int width,int height){}
}
