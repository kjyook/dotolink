package com.pinpop.savedplacecard.application.service.recommendation;
import com.pinpop.savedplacecard.application.port.out.recommendation.RecommendationAssociations;
import com.pinpop.recommendation.application.port.in.*;
import java.util.UUID;
/** Reuses the exact retained wire identity when the disposable public cache no longer owns its FK. */
public final class SavedRecommendationCardLinks implements LinkRecommendationCardsUseCase {
    private final RecommendationAssociations cards;
    private final MaintainRecommendationPlacesUseCase places;
    private final java.util.function.Function<RecommendationAssociations.MissingCard,UUID> identity;
    public SavedRecommendationCardLinks(RecommendationAssociations cards,MaintainRecommendationPlacesUseCase places,java.util.function.Function<RecommendationAssociations.MissingCard,UUID> identity){this.cards=cards;this.places=places;this.identity=identity;}
    public void link(UUID epoch,UUID publicId,UUID placeId){
        for(var card:cards.missingPublicCards(epoch))if(publicId.equals(identity.apply(card)))places.linkCard(card.owner(),card.cardId(),placeId);
    }
}
