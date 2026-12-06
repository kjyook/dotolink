package com.pinpop.recommendation.application.port.out;
import java.util.*;
/** Consumer-owned validation of a single structured model response. */
@FunctionalInterface public interface RecommendationSelection {
    List<Chosen> parse(String json,List<UUID> candidates,int limit);
    record Chosen(UUID placeId,String reason) { }
}
