package com.pinpop.recommendation.application.port.in;

import java.util.*;

/** Source pushes an authorized start snapshot and rechecks access after the pending provider work. */
public interface PrepareDayRecommendationUseCase {
    Pending prepare(DayRecommendationUseCase.Request request,Input input);
    interface Pending {Completed complete();}
    record Completed(DayRecommendationUseCase.Result result,Map<String,UUID> vectorPlaces,Set<String> documentOnlyCandidates){
        public Completed(DayRecommendationUseCase.Result result,Map<String,UUID> vectorPlaces){this(result,vectorPlaces,Set.of());}
        public Completed{vectorPlaces=Map.copyOf(vectorPlaces);documentOnlyCandidates=Set.copyOf(documentOnlyCandidates);}
    }
    record Basic(UUID cardId,UUID publicPlaceId,String name,String address,String category,String providerCategoryRaw,DayRecommendationUseCase.Coordinate coordinate) {
        public String key(){return cardId==null?"public:"+publicPlaceId:"card:"+cardId;}
        @Override public String toString(){return "DayRecommendationBasic[redacted]";}
    }
    record Input(UUID dataEpoch,List<Basic> places,RecommendationSourcePermissions permissions){public Input{places=List.copyOf(places);}}
}
