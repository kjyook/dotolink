package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.*;

/** V4 source-bound meaning. Optional paths/quotes/local IDs are not adoption authority. */
public record NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability applicability,List<Fact> facts,
        List<SourceDecision> sources,List<Observation> observations,List<Photo> photos,Map<Event,Integer> diagnostics,
        Map<Field,String> fieldSummaries,Map<Field,List<String>> summarySourceIds,Set<String> disputedPhotoSources){
    public NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability applicability,List<Fact> facts,
            List<SourceDecision> sources,List<Observation> observations,List<Photo> photos,Map<Event,Integer> diagnostics,
            Map<Field,String> fieldSummaries,Map<Field,List<String>> summarySourceIds){
        this(applicability,facts,sources,observations,photos,diagnostics,fieldSummaries,summarySourceIds,Set.of());
    }
    public NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability applicability,List<Fact> facts,
            List<SourceDecision> sources,List<Observation> observations,List<Photo> photos,Map<Event,Integer> diagnostics,
            Map<Field,String> fieldSummaries){
        this(applicability,facts,sources,observations,photos,diagnostics,fieldSummaries,Map.of());
    }
    public NaverMinimalModelOutput(NaverPlaceObservation.MenuApplicability applicability,List<Fact> facts,
            List<SourceDecision> sources,List<Observation> observations,List<Photo> photos,Map<Event,Integer> diagnostics){
        this(applicability,facts,sources,observations,photos,diagnostics,Map.of());
    }
    public enum InputVariant { PROJECTED, HTML_FALLBACK }
    public enum Stage { NAVER_SEARCH, NAVER_MOBILE, MODEL_INPUT, MODEL, ROW, DESCRIPTION, PHOTO }
    public enum Reason {
        PROJECTED, PRIMARY_NOT_FOUND, UNSUPPORTED_SCRIPT, INVALID_JSON, UNSUPPORTED_STRUCTURE, PARSER_EXCEPTION, IDENTITY_UNCONFIRMED,
        ID_CONFLICT, CORE_CONFLICT, ACCESS_BLOCKED, TRANSPORT_FAILURE, HTML_NOT_AUTHORIZED, HTML_INPUT_LIMIT,
        ROW_NOT_OBJECT, INVALID_FIELD, UNREQUESTED_FIELD, INVALID_VALUE, INVALID_STATUS, MISSING_SOURCE,
        INVALID_METADATA, ITEM_LIMIT, UNKNOWN_SOURCE, SOURCE_UNRELATED, SOURCE_OTHER_BRANCH, SOURCE_UNKNOWN,
        MODEL_INVALID_JSON, MODEL_PROVIDER_FAILURE, MODEL_SCHEMA_FAILURE, MODEL_NORMALIZATION_FAILURE, DESCRIPTION_ITEM_DROPPED, PHOTO_NOT_OBSERVED,
        REVIEW_SELECTED, REVIEW_DUPLICATE, REVIEW_BRANCH_DROPPED, REVIEW_INPUT_LIMIT, KEYWORD_COUNT, SUMMARY_PRESENT, SUMMARY_DROPPED,
        FACTS_MISSING, FACTS_NULL, FACTS_INVALID_SHAPE, KEYWORD_RAW_COUNT, KEYWORD_NORMALIZED_COUNT, KEYWORD_ADOPTED_COUNT, KEYWORD_SOURCE_REJECTED, KEYWORD_RIGHTS_DENIED, KEYWORD_DUPLICATE, KEYWORD_CITATION_LIMIT, KEYWORD_DISPLACED, KEYWORD_NO_PRACTICAL,
        SUMMARY_ABSENT, SUMMARY_INVALID_SHAPE, SUMMARY_NO_ADOPTED_FACT, SUMMARY_SOURCE_REJECTED, SUMMARY_FALLBACK_ADOPTED,
        DETAIL_INVALID_SHAPE, DETAIL_NORMALIZED_COUNT, DETAIL_ADOPTED_COUNT
    }
    public record Event(Stage stage,Reason reason,Field field){public Event{Objects.requireNonNull(stage);Objects.requireNonNull(reason);}}
    public record Structure(String menuName,String priceText,String label,String value){
        @Override public String toString(){return "PracticalStructure[redacted]";}
    }
    public record Fact(Field field,FieldStatus status,String value,List<String> sourceIds,Structure structure){
        public Fact(Field field,FieldStatus status,String value,List<String> sourceIds){this(field,status,value,sourceIds,null);}
        public Fact{Objects.requireNonNull(field);Objects.requireNonNull(status);Objects.requireNonNull(value);sourceIds=List.copyOf(sourceIds);}
        @Override public String toString(){return "MinimalFact["+field+",<redacted>]";}
    }
    public record SourceDecision(String sourceId,Relation relation,String venueAddress,String observedId){
        public SourceDecision{Objects.requireNonNull(sourceId);Objects.requireNonNull(relation);}
        @Override public String toString(){return "MinimalSource["+relation+",<redacted>]";}
    }
    public record Observation(ObservationKind kind,ObservationTopic topic,String value,List<String> sourceIds){
        public Observation{Objects.requireNonNull(kind);Objects.requireNonNull(topic);Objects.requireNonNull(value);sourceIds=List.copyOf(sourceIds);}
        @Override public String toString(){return "MinimalObservation["+kind+","+topic+",<redacted>]";}
    }
    public enum PhotoList { TOP_PHOTOS, PHOTOS, IMAGES, IMAGE_URL }
    public record PhotoVariant(String url,boolean original,Integer width,Integer height){
        public PhotoVariant{Objects.requireNonNull(url);}
        @Override public String toString(){return "MinimalPhotoVariant[<redacted>]";}
    }
    public record Photo(String sourceId,PhotoList list,int order,String url,String description,List<PhotoVariant> variants,boolean moving,boolean structuralExclusion){
        public Photo(String sourceId,PhotoList list,int order,String url,String description){this(sourceId,list,order,url,description,List.of(),false,false);}
        public Photo{Objects.requireNonNull(sourceId);Objects.requireNonNull(list);Objects.requireNonNull(url);variants=List.copyOf(variants);}
        @Override public String toString(){return "MinimalPhoto["+list+","+order+",<redacted>]";}
    }
    public NaverMinimalModelOutput{
        Objects.requireNonNull(applicability);facts=List.copyOf(facts);sources=List.copyOf(sources);
        observations=List.copyOf(observations);photos=List.copyOf(photos);diagnostics=Map.copyOf(diagnostics);fieldSummaries=Map.copyOf(fieldSummaries);
        disputedPhotoSources=Set.copyOf(disputedPhotoSources);
        var bindings=new EnumMap<Field,List<String>>(Field.class);summarySourceIds.forEach((field,ids)->bindings.put(field,List.copyOf(ids)));summarySourceIds=Map.copyOf(bindings);
    }
    @Override public String toString(){return "MinimalModelOutput[<redacted>]";}
}
