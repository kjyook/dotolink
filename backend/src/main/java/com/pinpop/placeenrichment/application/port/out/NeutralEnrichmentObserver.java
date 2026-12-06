package com.pinpop.placeenrichment.application.port.out;
import java.math.BigDecimal;
import java.util.Set;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult;
/** Closed, low-cardinality measurements. No input, URL, identifier, body or exception text. */
public interface NeutralEnrichmentObserver {
    default NeutralEnrichmentObserver forParser(String pin) {
        com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.fromPin(pin); return this;
    }
    default void call(Operation operation, NeutralEnrichmentCallAccess.Observation observation, BigDecimal reservedUsd) {}
    default void acquisition(NaverPlaceObservation.Layout layout,NaverPlaceObservation.ParseStatus status,NaverPlaceObservation.Failure failure,Set<Field> missing) {}
    default void selection(int sourceReturned,int sourceAccepted,int naverImages,int tavilyImages,int metadataExcluded) {}
    default void imageExclusions(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.ImageExclusionReason,Integer> counts) {}
    default void sourceRelations(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.Relation,Integer> counts) {}
    default void jointRejections(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.NaverJointPracticalCompletion.Rejection,Integer> counts) {}
    default void minimalInput(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Stage stage,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.InputVariant variant,int bytes) {}
    default void minimalEvent(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event event,int count) {}
    default void terminal(NeutralEnrichmentResult.Status status,NeutralEnrichmentResult.Reason reason) {}
    static NeutralEnrichmentObserver noop(){return new NeutralEnrichmentObserver(){};}
    static NeutralEnrichmentObserver safe(NeutralEnrichmentObserver target){return new NeutralEnrichmentObserver(){
        public NeutralEnrichmentObserver forParser(String pin){try{return safe(target.forParser(pin));}catch(RuntimeException ignored){return noop();}}
        public void call(Operation op,NeutralEnrichmentCallAccess.Observation value,BigDecimal reserved){try{target.call(op,value,reserved);}catch(RuntimeException ignored){}}
        public void acquisition(NaverPlaceObservation.Layout layout,NaverPlaceObservation.ParseStatus status,NaverPlaceObservation.Failure reason,Set<Field> missing){try{target.acquisition(layout,status,reason,missing);}catch(RuntimeException ignored){}}
        public void selection(int returned,int accepted,int naver,int tavily,int excluded){try{target.selection(returned,accepted,naver,tavily,excluded);}catch(RuntimeException ignored){}}
        public void imageExclusions(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.ImageExclusionReason,Integer> counts){try{target.imageExclusions(counts);}catch(RuntimeException ignored){}}
        public void sourceRelations(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.Relation,Integer> counts){try{target.sourceRelations(counts);}catch(RuntimeException ignored){}}
        public void jointRejections(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.NaverJointPracticalCompletion.Rejection,Integer> counts){try{target.jointRejections(counts);}catch(RuntimeException ignored){}}
        public void minimalInput(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Stage stage,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.InputVariant variant,int bytes){try{target.minimalInput(stage,variant,bytes);}catch(RuntimeException ignored){}}
        public void minimalEvent(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event event,int count){try{target.minimalEvent(event,count);}catch(RuntimeException ignored){}}
        public void terminal(NeutralEnrichmentResult.Status status,NeutralEnrichmentResult.Reason reason){try{target.terminal(status,reason);}catch(RuntimeException ignored){}}
    };}
}
