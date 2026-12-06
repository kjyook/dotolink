package com.pinpop.placeresolution.application.port.out.neutral;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read-only identities and current card revisions. Provider observations are never reconstructed from candidate IDs. */
@FunctionalInterface
public interface NeutralIdentityLookupStore {
    final class RightsUnavailable extends RuntimeException { public RightsUnavailable(){super("identity dependency rights unavailable");} }
    List<Identity> find(UUID owner,UUID epoch,com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple tuple,long deadlineNanos);
    record Binding(String source,String rightsProfileId,String rightsProfileDigest,List<String> effectiveFieldAllowlist,Instant validUntil,Instant retentionDeadline) {
        public Binding{effectiveFieldAllowlist=List.copyOf(effectiveFieldAllowlist);}
        @Override public String toString(){return "StoredNeutralRights[redacted]";}
    }
    record Identity(UUID ownerBindingId,UUID publicPlaceId,UUID cardId,long revision,String status,String storageState,String name,String roadAddress,String lotAddress,
            BigDecimal longitude,BigDecimal latitude,String coordinateKind,UUID privateObservationId,String identityScheme,List<Binding> rights) {
        public Identity{rights=List.copyOf(rights);}
        @Override public String toString(){return "StoredNeutralIdentity[redacted]";}
    }
}
