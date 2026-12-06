package com.pinpop.savedplacecard.application.port.out.recommendation;
import java.util.*;
public interface RecommendationAssociations {
    default List<MissingCard> missingPublicCards(UUID epoch){return List.of();}
    List<Association> page(UUID afterCard,int limit);
    Optional<Association> card(UUID owner,UUID card);
    record MissingCard(UUID cardId,UUID owner,UUID epoch,UUID binding,String name,String road,String lot){@Override public String toString(){return "MissingPublicCard[redacted]";}}
    record Association(UUID cardId,UUID owner,UUID epoch,UUID binding,UUID publicId,String origin){@Override public String toString(){return "RecommendationAssociation[redacted]";}}
}
