package com.pinpop.placeenrichment.application.port.in.query;

import java.time.Instant;
import java.util.*;

/** Composed only after base owner/contract/epoch/rights checks; no provider or scheduling side effects. */
public interface ReadNeutralEnrichmentUseCase {
    View read(UUID owner,UUID epoch,UUID binding);
    Map<UUID,List<String>> keywords(UUID owner,UUID epoch,Collection<UUID> bindings);
    Map<UUID,ImageSet> images(UUID owner,UUID epoch,Collection<UUID> bindings);
    record View(Enrichment enrichment,Freshness freshness,Map<String,FieldSummary> fieldSummaries,Map<String,List<PracticalDetail>> practicalDetails){
        public View(Enrichment enrichment,Freshness freshness,Map<String,FieldSummary> fieldSummaries){this(enrichment,freshness,fieldSummaries,Map.of());}
        public View(Enrichment enrichment,Freshness freshness){this(enrichment,freshness,Map.of());}
        public View{fieldSummaries=Map.copyOf(fieldSummaries);
            var copy=new LinkedHashMap<String,List<PracticalDetail>>();practicalDetails.forEach((key,value)->copy.put(key,List.copyOf(value)));practicalDetails=Map.copyOf(copy);}
        public static View absent(){return new View(null,null);}
    }
    sealed interface PracticalDetail permits MenuDetail,PriceDetail,LineDetail {UUID factId();}
    record MenuDetail(UUID factId,String menuName) implements PracticalDetail {
        @Override public String toString(){return "MenuDetailView[redacted]";}
    }
    record PriceDetail(UUID factId,String menuName,String priceText) implements PracticalDetail {
        @Override public String toString(){return "PriceDetailView[redacted]";}
    }
    record LineDetail(UUID factId,String label,String value) implements PracticalDetail {
        @Override public String toString(){return "LineDetailView[redacted]";}
    }
    record FieldSummary(String text,List<UUID> factIds){
        public FieldSummary{factIds=List.copyOf(factIds);}
        @Override public String toString(){return "FieldSummaryView[redacted]";}
    }
    record Enrichment(String status,String policyVersion,Instant researchedAt,String reason,Map<String,FieldState> fields,
            List<Fact> facts,List<Citation> citations,List<Keyword> keywords,List<Conflict> conflicts,List<Warning> warnings,Description description){
        public Enrichment {fields=Map.copyOf(fields);facts=List.copyOf(facts);citations=List.copyOf(citations);keywords=List.copyOf(keywords);conflicts=List.copyOf(conflicts);warnings=List.copyOf(warnings);}
        @Override public String toString(){return "NeutralEnrichmentView[redacted]";}
    }
    record FieldState(String applicability,String status,List<UUID> factIds){public FieldState{factIds=List.copyOf(factIds);}}
    record Fact(UUID id,String field,String value,List<UUID> citationIds){public Fact{citationIds=List.copyOf(citationIds);}}
    record Citation(UUID id,String sourceKind,String retrievalMethod,String sourceOrigin,String pageDigest,Instant observedAt,Instant publishedAt){}
    record Keyword(UUID id,String text,List<UUID> citationIds){public Keyword{citationIds=List.copyOf(citationIds);}}
    record Alternative(String value,List<UUID> citationIds){public Alternative{citationIds=List.copyOf(citationIds);}}
    record Conflict(String field,List<Alternative> alternatives,String selectedValue,String selectionReason){public Conflict{alternatives=List.copyOf(alternatives);}}
    record Warning(String code,String field){}
    record Description(String text,List<UUID> citationIds){public Description{citationIds=List.copyOf(citationIds);}}
    record Freshness(Instant evaluatedAt,List<UUID> staleCitationIds){public Freshness{staleCitationIds=List.copyOf(staleCitationIds);}}
    record Image(UUID id,String objectKey,int width,int height,int order){}
    record ImageSet(String status,List<Image> images){
        public ImageSet{images=List.copyOf(images);}
        public static ImageSet skipped(){return new ImageSet("SKIPPED",List.of());}
    }
}
