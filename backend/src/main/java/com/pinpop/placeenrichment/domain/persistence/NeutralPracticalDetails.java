package com.pinpop.placeenrichment.domain.persistence;

import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;

/** Optional display rows. Meaning is interpreted by the existing model request. */
public record NeutralPracticalDetails(Map<Field,List<Detail>> fields) {
    public sealed interface Detail permits Menu, Price, Line { UUID factId(); }
    public record Menu(UUID factId,String menuName) implements Detail {
        public Menu {Objects.requireNonNull(factId);NeutralEnrichmentResult.safeText(menuName,4096);}
        @Override public String toString(){return "PracticalMenu[redacted]";}
    }
    public record Price(UUID factId,String menuName,String priceText) implements Detail {
        public Price {Objects.requireNonNull(factId);NeutralEnrichmentResult.safeText(menuName,4096);NeutralEnrichmentResult.safeText(priceText,4096);}
        @Override public String toString(){return "PracticalPrice[redacted]";}
    }
    public record Line(UUID factId,String label,String value) implements Detail {
        public Line {Objects.requireNonNull(factId);NeutralEnrichmentResult.safeText(label,4096);NeutralEnrichmentResult.safeText(value,4096);}
        @Override public String toString(){return "PracticalLine[redacted]";}
    }
    public NeutralPracticalDetails {
        var copy=new EnumMap<Field,List<Detail>>(Field.class);
        if(fields!=null)for(var entry:fields.entrySet())if(NeutralEnrichmentResult.PRACTICAL.contains(entry.getKey())&&entry.getValue()!=null){
            var rows=entry.getValue().stream().filter(Objects::nonNull).limit(2048).toList();
            if(!rows.isEmpty())copy.put(entry.getKey(),rows);
        }
        fields=Map.copyOf(copy);
    }
    public static NeutralPracticalDetails empty(){return new NeutralPracticalDetails(Map.of());}
    /** Field ownership and the existing graph are the only binding authority, not text equality. */
    public NeutralPracticalDetails boundTo(Map<Field,NeutralEnrichmentResult.FieldState> states){
        var copy=new EnumMap<Field,List<Detail>>(Field.class);
        fields.forEach((field,rows)->{
            var state=states.get(field);if(state==null)return;
            var seen=new HashSet<UUID>();var accepted=new ArrayList<Detail>();
            for(var row:rows){
                boolean shape=field==Field.MENU?row instanceof Menu:field==Field.PRICE?row instanceof Price:row instanceof Line;
                if(shape&&state.factIds().contains(row.factId())&&seen.add(row.factId())){
                    accepted.add(row);if(accepted.size()>=(field==Field.MENU?3:48))break;
                }
            }
            if(!accepted.isEmpty())copy.put(field,List.copyOf(accepted));
        });
        return new NeutralPracticalDetails(copy);
    }
    @Override public String toString(){return "PracticalDetails[redacted]";}
}
