package com.pinpop.placeidentity.application.port.out;

import java.time.Instant;
import java.util.*;

/** Reads original and current private projections; optional locks join the caller's short transaction. */
public interface NeutralEnrichmentInputStore {
    Inspection inspect(UUID owner, UUID epoch, UUID binding, UUID observation, boolean lock);
    default Map<UUID,Inspection> inspectBatch(UUID owner,UUID epoch,Map<UUID,UUID> observations) {
        var result=new LinkedHashMap<UUID,Inspection>();observations.forEach((binding,input)->result.put(binding,inspect(owner,epoch,binding,input,false)));return Map.copyOf(result);
    }
    record Right(String source, String rightsProfileId, String rightsProfileDigest,
            List<String> effectiveFieldAllowlist, Instant validUntil, Instant retentionDeadline) {
        public Right { effectiveFieldAllowlist=List.copyOf(effectiveFieldAllowlist); }
        @Override public String toString() { return "InputRight[redacted]"; }
    }
    record Projection(UUID id, String name, String roadAddress, String lotAddress, String category,
            String evidenceKind, List<Right> rights, boolean covered, Instant observedAt, UUID publicPlaceId, String identityScheme) {
        public Projection(UUID id,String name,String roadAddress,String lotAddress,String category,String evidenceKind,List<Right> rights,boolean covered) {
            this(id,name,roadAddress,lotAddress,category,evidenceKind,rights,covered,null,null,null);
        }
        public Projection { rights=List.copyOf(rights); }
        @Override public String toString() { return "InputProjection[redacted]"; }
    }
    record Inspection(boolean ownerActive, boolean currentEpoch, boolean rightsPurged,
            Projection input, Projection current, Instant now) {
        @Override public String toString() { return "InputInspection[redacted]"; }
    }
    final class RightsUnavailable extends RuntimeException {
        public RightsUnavailable() { super("input rights unavailable",null,false,false); }
    }
}
