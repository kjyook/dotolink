package com.pinpop.recommendation.application.port.in;
import java.util.List;
import java.time.Instant;
/** Immutable source-pushed configuration snapshot; recommendation never calls a source reader. */
public record RecommendationSourcePermissions(List<Permission> permissions,java.util.Set<java.util.UUID> sharedSnapshots,java.util.Set<java.util.UUID> sharedPlaces) {
    public RecommendationSourcePermissions(List<Permission> permissions){this(permissions,java.util.Set.of(),java.util.Set.of());}
    public RecommendationSourcePermissions(List<Permission> permissions,java.util.Set<java.util.UUID> snapshots){this(permissions,snapshots,java.util.Set.of());}
    public record Permission(String source,String profileId,String revision,Instant validFrom,Instant validUntil) {
        public boolean activeAt(Instant now){return !now.isBefore(validFrom)&&now.isBefore(validUntil);}
    }
    public RecommendationSourcePermissions { permissions=List.copyOf(permissions);sharedSnapshots=java.util.Set.copyOf(sharedSnapshots);sharedPlaces=java.util.Set.copyOf(sharedPlaces); }
    @Override public String toString(){return "RecommendationSourcePermissions[redacted]";}
}
