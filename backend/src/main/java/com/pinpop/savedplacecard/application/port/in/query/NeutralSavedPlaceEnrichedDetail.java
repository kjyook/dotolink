package com.pinpop.savedplacecard.application.port.in.query;

import java.util.*;

/** Explicit neutral.v3 wrapper; the existing neutral.v1 detail is byte-shape compatible. */
public record NeutralSavedPlaceEnrichedDetail(String schemaVersion,NeutralSavedPlaceDetail detail,
        Enrichment enrichment,Freshness freshness) {
    public NeutralSavedPlaceEnrichedDetail {
        Objects.requireNonNull(detail);
        if (!(isSocial(detail) ? "saved-place-detail-enriched.social.v2" : isTikTok(detail) ? "saved-place-detail-enriched.tiktok.v1" : "saved-place-detail.neutral.v3")
                .equals(schemaVersion)) throw new IllegalArgumentException("neutral detail schema");
    }
    public record WithSummaries(String schemaVersion,NeutralSavedPlaceDetail detail,Enrichment enrichment,
            Freshness freshness,Map<String,FieldSummary> fieldSummaries,Map<String,List<PracticalDetail>> practicalDetails){
        public WithSummaries(String schemaVersion,NeutralSavedPlaceDetail detail,Enrichment enrichment,Freshness freshness,Map<String,FieldSummary> fieldSummaries){this(schemaVersion,detail,enrichment,freshness,fieldSummaries,Map.of());}
        public WithSummaries{
            Objects.requireNonNull(detail);
            if (!(isSocial(detail) ? "saved-place-detail-enriched.social.v3" : isTikTok(detail) ? "saved-place-detail-enriched.tiktok.v2" : "saved-place-detail.neutral.v4")
                    .equals(schemaVersion)) throw new IllegalArgumentException("neutral summary schema");
            fieldSummaries=Map.copyOf(fieldSummaries);
            var copy=new LinkedHashMap<String,List<PracticalDetail>>();practicalDetails.forEach((key,value)->copy.put(key,List.copyOf(value)));practicalDetails=Map.copyOf(copy);
        }
    }
    public static boolean isSocial(NeutralSavedPlaceDetail detail) {
        return "saved-place-detail.social.v2".equals(detail.schemaVersion());
    }
    public static boolean isTikTok(NeutralSavedPlaceDetail detail) {
        return "saved-place-detail.tiktok.v1".equals(detail.schemaVersion());
    }
    public sealed interface PracticalDetail permits MenuDetail,PriceDetail,LineDetail {UUID factId();}
    public record MenuDetail(UUID factId,String menuName) implements PracticalDetail {
        @Override public String toString(){return "MenuDetailView[redacted]";}
    }
    public record PriceDetail(UUID factId,String menuName,String priceText) implements PracticalDetail {
        @Override public String toString(){return "PriceDetailView[redacted]";}
    }
    public record LineDetail(UUID factId,String label,String value) implements PracticalDetail {
        @Override public String toString(){return "LineDetailView[redacted]";}
    }
    public record FieldSummary(String text,List<UUID> factIds){public FieldSummary{factIds=List.copyOf(factIds);}}
    public record Enrichment(String status,String policyVersion,String researchedAt,String reason,Map<String,FieldState> fields,
            List<Fact> facts,List<Citation> citations,List<Keyword> keywords,List<Conflict> conflicts,List<Warning> warnings,Description description){
        public Enrichment{fields=Map.copyOf(fields);facts=List.copyOf(facts);citations=List.copyOf(citations);keywords=List.copyOf(keywords);conflicts=List.copyOf(conflicts);warnings=List.copyOf(warnings);}
        @Override public String toString(){return "NeutralSavedEnrichment[redacted]";}
    }
    public record FieldState(String applicability,String status,List<UUID> factIds){public FieldState{factIds=List.copyOf(factIds);}}
    public record Fact(UUID id,String field,String value,List<UUID> citationIds){public Fact{citationIds=List.copyOf(citationIds);}}
    public record Keyword(UUID id,String text,List<UUID> citationIds){public Keyword{citationIds=List.copyOf(citationIds);}}
    public record Citation(UUID id,String sourceKind,String retrievalMethod,String sourceOrigin,String pageDigest,String observedAt,String publishedAt){}
    public record Alternative(String value,List<UUID> citationIds){public Alternative{citationIds=List.copyOf(citationIds);}}
    public record Conflict(String field,List<Alternative> alternatives,String selectedValue,String selectionReason){public Conflict{alternatives=List.copyOf(alternatives);}}
    public record Warning(String code,String field){}
    public record Description(String text,List<UUID> citationIds){public Description{citationIds=List.copyOf(citationIds);}}
    public record Freshness(String evaluatedAt,List<UUID> staleCitationIds){public Freshness{staleCitationIds=List.copyOf(staleCitationIds);}}
}
