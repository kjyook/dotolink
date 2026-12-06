package com.pinpop.placeidentity.application.port.out;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** W2 supplies this port inside the existing owner-locked JDBC transaction. No external I/O. */
public interface PlaceIdentityStore {
    UUID currentEpoch();
    boolean producerEnabled();
    boolean rightsPurged(UUID owner,UUID epoch);
    Optional<UUID> findAlias(UUID owner,Alias alias);
    Optional<BoundIdentity> findExact(UUID owner,String keyVersion,String digest);
    Optional<BoundSelection> findSelection(UUID owner,UUID epoch,SelectionContext context,String candidateId);
    List<IdentityOption> existingOptions(UUID owner,UUID epoch);
    enum IdentityStatus { CONFIRMED, PROVISIONAL }
    enum ContextKind { MAP_SEARCH, SOURCE_RESULT }
    record Alias(String provider,String externalId) {
        public Alias { if(!"NAVER".equals(provider)||externalId==null||!externalId.matches("[1-9][0-9]{0,31}"))throw new IllegalArgumentException("invalid alias"); }
    }
    record SelectionContext(ContextKind kind,UUID id,long revision) {
        public SelectionContext { java.util.Objects.requireNonNull(kind);java.util.Objects.requireNonNull(id);if(kind==ContextKind.MAP_SEARCH?revision!=0:revision<1||revision>9007199254740991L)throw new IllegalArgumentException("invalid selection context"); }
    }
    record IdentityOption(UUID placeId,UUID cardId,long revision,String name,String address) {
        public IdentityOption { if(placeId==null||placeId.version()!=4||placeId.variant()!=2||cardId==null||revision<1||revision>9007199254740991L||name==null||name.isBlank()||address==null||address.isBlank())throw new IllegalArgumentException("invalid identity option"); }
    }
    record BoundIdentity(UUID placeId,String normalizedName,String addressKind,String addressTuple,IdentityStatus status) {}
    record BoundSelection(UUID placeId,String candidateSelectionDigest) {}
}
