package com.pinpop.recommendation.application.port.in;

import java.util.*;

public interface RecommendationUseCase {
    String preference(UUID owner);
    String preference(UUID owner, String text);
    Result recommend(Request request);
    enum Scope { MY_PLACES, ALL_PLACES }
    enum Mode { PLACE, COURSE; public int limit(){return this==PLACE?5:3;} }
    record Request(UUID owner,Scope scope,Mode mode,String query,String region,String category,long deadlineNanos) {
        @Override public String toString(){return "RecommendationRequest[redacted]";}
    }
    record Item(UUID placeId,UUID cardId,String placeName,String address,String reason) { }
    record Result(String status,Scope scope,Mode mode,String method,List<Item> items) {
        public Result { items=List.copyOf(items); }
    }
    enum Rejection { SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, SYNC_EXTRACTION_CONCURRENCY_LIMITED, SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED }
    final class Rejected extends RuntimeException {
        private final Rejection code;private final int retryAfter;
        public Rejected(Rejection code,int retryAfter){super(code.name());this.code=code;this.retryAfter=retryAfter;}
        public Rejection code(){return code;}public int retryAfter(){return retryAfter;}
    }
    final class Invalid extends RuntimeException { public Invalid(){super("RECOMMENDATION_INVALID_REQUEST");} }
    final class Unavailable extends RuntimeException { public Unavailable(){super("RECOMMENDATION_UNAVAILABLE");} }
}
