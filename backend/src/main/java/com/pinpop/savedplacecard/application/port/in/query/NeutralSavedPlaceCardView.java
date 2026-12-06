package com.pinpop.savedplacecard.application.port.in.query;
import com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection;

import java.util.UUID;

/** Shared neutral-v1 place branch. Values come from the current authorized stored observation. */
public record NeutralSavedPlaceCardView(UUID cardId,UUID placeId,UUID dataEpoch,String origin,String identityStatus,UUID rewardGroupId,String visitAvailability,
        String name,String roadAddress,String lotAddress,String providerCategoryRaw,NeutralSavedPlaceProjection.Category category,
        String libraryCategory,String displayCategoryLabel,String categoryPolicyVersion,Location location,String coordinateKind,
        NeutralSavedPlaceProjection.MapAction mapAction,long revision,String identityScheme) {
    public record Location(String longitude,String latitude) { }
    public static NeutralSavedPlaceCardView from(NeutralSavedPlaceProjection value) {
        var o=value.observation();
        return new NeutralSavedPlaceCardView(value.cardId(),value.placeId(),o.dataEpoch(),value.origin(),value.identityStatus().name(),value.rewardGroupId(),value.visitAvailability().name(),
                o.name(),o.roadAddress(),o.lotAddress(),o.providerCategoryRaw(),value.category(),o.libraryCategory().name(),value.displayCategoryLabel(),o.categoryPolicyVersion(),
                o.coordinate()==null?null:new Location(value.longitude(),value.latitude()),o.coordinate()==null?null:o.coordinate().kind().name(),o.mapAction(),value.revision(),value.identityScheme().name());
    }
    @Override public String toString(){return "NeutralSavedCardView[redacted]";}
}
