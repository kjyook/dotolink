package com.pinpop.recommendation.application.port.out;

import java.time.*;
import java.util.*;

public interface DayRecommendationCalls {
    Session open(UUID owner,UUID epoch,long deadlineNanos);
    interface Session extends AutoCloseable {
        Interpretation interpret(String query,String preference);
        EmbeddingPort.Result embed(List<String> inputs);
        Search search(String query);
        Search restore(Confirmation place,Context context);
        List<Selection> generate(Generation input);
        boolean accessible(Context context);
        void close();
    }
    record Point(double lat,double lng,String kind) { }
    record IdentityChoice(String kind,UUID placeId,UUID cardId,long expectedRevision) { }
    record Confirmation(String candidateId,IdentityChoice identityChoice) { }
    record Context(UUID searchId,String selectionProof,Instant expiresAt,UUID dataEpoch) {
        @Override public String toString(){return "DaySearchContext[redacted]";}
    }
    record Required(String name,LocalTime arrivalTime) { }
    record Role(String name,String searchQuery,String category) { }
    record Interpretation(String kind,String region,LocalTime startTime,LocalTime endTime,List<Required> requiredPlaces,List<Role> roles) {
        public Interpretation{requiredPlaces=List.copyOf(requiredPlaces);roles=List.copyOf(roles);}
    }
    record External(String candidateId,UUID cardId,UUID publicPlaceId,String name,String address,String category,String providerCategoryRaw,
            Point coordinate,Map<String,Object> wire) { @Override public String toString(){return "ExternalDayCandidate[redacted]";} }
    record Search(List<External> candidates,Context context){public Search{candidates=List.copyOf(candidates);}}
    record ModelCandidate(String candidateId,String name,String address,String category,String description) { }
    record Travel(String from,String to,int minutes) { }
    record Generation(String query,String preference,String kind,String region,String startTime,String endTime,
            List<ModelCandidate> candidates,List<String> requiredIds,Map<String,String> fixedTimes,Map<String,List<String>> roles,List<Travel> travel) { }
    record Selection(String candidateId,String reason,LocalTime arrivalTime,Integer stayMinutes) { }
}
