package com.pinpop.recommendation.application.port.in;

import java.time.Instant;
import java.util.*;

/** The v2 draft is not a saved card/course. IDs and source data never come from model output. */
public interface DayRecommendationUseCase {
    Result recommend(Request request);
    record Request(UUID owner,RecommendationUseCase.Scope scope,String query,String region,String plannedForDate,String startTime,String endTime,
            boolean allowExternal,String intent,List<Confirmed> confirmedPlaces,List<SearchContext> confirmedSearchContexts,long deadlineNanos) {
        public Request{confirmedPlaces=List.copyOf(confirmedPlaces);confirmedSearchContexts=List.copyOf(confirmedSearchContexts);}
        public boolean external(){return allowExternal||scope==RecommendationUseCase.Scope.ALL_PLACES;}
        @Override public String toString(){return "DayRecommendationRequest[redacted]";}
    }
    record Choice(String kind,UUID placeId,UUID cardId,long expectedRevision) { }
    record Confirmed(String source,UUID cardId,UUID publicPlaceId,UUID searchContextId,String candidateId,Choice identityChoice) { }
    record Coordinate(double lat,double lng,String kind) { }
    record SearchContext(UUID searchId,String selectionProof,Instant expiresAt,UUID dataEpoch) {
        @Override public String toString(){return "DaySearchContext[redacted]";}
    }
    record Item(String candidateId,String source,UUID cardId,UUID publicPlaceId,String name,String address,String category,Coordinate coordinate,
            String reason,String businessHoursStatus,Map<String,Object> naverCandidate,UUID searchContextId) {
        @Override public String toString(){return "DayRecommendationItem[redacted]";}
    }
    record Stop(String candidateId,String arrivalTime,Integer stayMinutes,Integer travelMinutesToNext) { }
    record Timetable(String startTime,String endTime,List<Stop> stops){public Timetable{stops=List.copyOf(stops);}}
    record Issue(String code,String message,List<String> candidateIds){public Issue{candidateIds=List.copyOf(candidateIds);}}
    record Result(String schemaVersion,UUID dataEpoch,String status,String kind,RecommendationUseCase.Scope scope,List<Item> items,
            Timetable timetable,List<Issue> issues,List<SearchContext> searchContexts) {
        public Result{items=List.copyOf(items);issues=List.copyOf(issues);searchContexts=List.copyOf(searchContexts);}
        public Result retain(Set<String> accessible) {
            var kept=items.stream().filter(i->accessible.contains(i.candidateId())).toList();
            if(kept.size()==items.size())return this;
            var warnings=new ArrayList<>(issues);warnings.add(new Issue("REQUIRED_PLACE_MISSING","일부 장소를 더 이상 사용할 수 없어 다시 확인해야 합니다.",List.of()));
            return new Result(schemaVersion,dataEpoch,kept.isEmpty()?"NEEDS_INPUT":"PARTIAL",kind,scope,kept,null,warnings,searchContexts);
        }
        @Override public String toString(){return "DayRecommendationResult[redacted]";}
    }
}
