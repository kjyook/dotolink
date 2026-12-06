package com.pinpop.placeenrichment.domain.mapfirst;

import java.text.Normalizer;
import java.util.*;

/** Request-local review material. The JSON is sanitized selected-subtree data, never durable provenance. */
public record NaverReviewMaterial(List<Review> visitorReviews, String visitorReviewStats,
        List<String> placeKeywords, String visibleReviewSection, int droppedBranches, int duplicateReviews, String mobilePlaceBody) {
    public enum ReviewKind { WRITTEN_REVIEW, TEXT_CANDIDATE }
    public record Review(String id, String body, String json, ReviewKind kind) {
        public Review(String id,String body,String json){this(id,body,json,ReviewKind.WRITTEN_REVIEW);}
        public Review { if(id!=null&&id.isBlank())id=null; Objects.requireNonNull(body); Objects.requireNonNull(json); Objects.requireNonNull(kind); }
        public String bodyKey() { return kind==ReviewKind.WRITTEN_REVIEW?Normalizer.normalize(body,Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s\\uFEFF]+"," ").strip():null; }
        @Override public String toString() { return "VisitorReview[<redacted>]"; }
    }
    public NaverReviewMaterial(List<Review> visitorReviews,String visitorReviewStats,List<String> placeKeywords,String visibleReviewSection,int droppedBranches,int duplicateReviews){
        this(visitorReviews,visitorReviewStats,placeKeywords,visibleReviewSection,droppedBranches,duplicateReviews,null);
    }
    public NaverReviewMaterial(List<Review> visitorReviews,String visitorReviewStats,List<String> placeKeywords,String visibleReviewSection,int droppedBranches){
        this(visitorReviews,visitorReviewStats,placeKeywords,visibleReviewSection,droppedBranches,0);
    }
    public NaverReviewMaterial {
        visitorReviews=List.copyOf(visitorReviews);placeKeywords=List.copyOf(placeKeywords);
        if(visitorReviews.size()>20 || droppedBranches<0 || duplicateReviews<0)throw new IllegalArgumentException("review material bound");
    }
    public static NaverReviewMaterial empty(){return new NaverReviewMaterial(List.of(),null,List.of(),null,0);}
    public boolean present(){return !visitorReviews.isEmpty()||visibleReviewSection!=null||mobilePlaceBody!=null;}
    @Override public String toString(){return "ReviewMaterial[<redacted>]";}
}
