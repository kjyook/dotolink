package com.pinpop.savedplacecard.application.port.in.courseprojection;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Owner-scoped current display data and opted-in source summary. */
public interface CoursePlaceProjectionUseCase {
    List<Card> project(Request request);
    default UUID dataEpoch(UUID owner){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}
    default UUID retainRights(Request request,java.time.Instant now){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}
    default void requireRetainedRights(UUID owner,UUID epoch,UUID rights){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}
    record Request(UUID ownerId, List<UUID> cardIds, boolean lock,UUID dataEpoch,String placeContract,boolean tiktok) {
        public Request(UUID owner,List<UUID> ids,boolean lock,UUID epoch,String contract){this(owner,ids,lock,epoch,contract,false);}
        public Request(UUID owner,List<UUID> ids,boolean lock){this(owner,ids,lock,null);}
        public Request(UUID owner,List<UUID> ids,boolean lock,UUID epoch){this(owner,ids,lock,epoch,epoch==null?null:"neutral-v1");}
        public Request {
            Objects.requireNonNull(ownerId); cardIds = List.copyOf(cardIds);
            if (tiktok && (lock || dataEpoch == null || !"neutral-v2".equals(placeContract))) throw new IllegalArgumentException("invalid TikTok course projection");
            if (cardIds.size() > 500 || cardIds.stream().distinct().count() != cardIds.size())
                throw new IllegalArgumentException("invalid projection bounds");
        }
    }
    record Card(UUID cardId, boolean active, String addressKind, String displayName,
            String displayAddress, String road, String lot, String categoryName,
            String categoryGroupCode, String categoryGroupName, String thumbnailUrl,Neutral neutral,Source source) {
        public Card(UUID card,boolean active,String kind,String name,String address,String road,String lot,String category,String code,String group,String thumbnail,Neutral neutral){this(card,active,kind,name,address,road,lot,category,code,group,thumbnail,neutral,null);}
        public Card(UUID card,boolean active,String kind,String name,String address,String road,String lot,String category,String code,String group,String thumbnail){this(card,active,kind,name,address,road,lot,category,code,group,thumbnail,null);}
    }
    /** JDK-only narrow copy; consuming course modules never depend on the wider saved-card DTO graph. */
    record Neutral(UUID cardId,UUID placeId,UUID dataEpoch,String origin,String identityStatus,UUID rewardGroupId,String visitAvailability,
            String name,String roadAddress,String lotAddress,String providerCategoryRaw,Category category,String libraryCategory,String displayCategoryLabel,String categoryPolicyVersion,
            Location location,String coordinateKind,MapAction mapAction,long revision,String identityScheme) { }
    record Source(String platform, String url) { }
    record Category(String name,String groupCode,String groupName) { }
    record Location(String longitude,String latitude) { }
    record MapAction(String provider,String mode,String url,String provenance) { }
    final class Failure extends RuntimeException {
        public enum Kind { TEMPORARILY_UNAVAILABLE, INTERNAL,PLACE_CONTRACT_REQUIRED,PLACE_DATA_EPOCH_EXPIRED,PLACE_CAPABILITY_UNAVAILABLE }
        private final Kind kind;
        public Failure(Kind kind, Throwable cause) { super("course projection failed", cause); this.kind = kind; }
        public Kind kind() { return kind; }
    }
}
