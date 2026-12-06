package com.pinpop.placeenrichment.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Optional same-snapshot sidecar, deliberately independent of the historical graph codec. */
public final class NeutralPracticalDetailsJsonCodec {
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private NeutralPracticalDetailsJsonCodec(){}
    public static String write(NeutralEnrichmentResult graph){
        var root=JSON.createObjectNode();
        graph.practicalDetails().fields().forEach((field,rows)->{
            var array=root.putArray(field.name());
            for(var row:rows){var value=array.addObject();value.put("factId",row.factId().toString());
                if(row instanceof NeutralPracticalDetails.Menu menu)value.put("menuName",menu.menuName());
                else if(row instanceof NeutralPracticalDetails.Price price){value.put("menuName",price.menuName());value.put("priceText",price.priceText());}
                else if(row instanceof NeutralPracticalDetails.Line line){value.put("label",line.label());value.put("value",line.value());}
            }
        });return root.toString();
    }
    public static NeutralEnrichmentResult read(NeutralEnrichmentResult graph,String raw){
        if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>1048576)return graph;
        var fields=new EnumMap<Field,List<NeutralPracticalDetails.Detail>>(Field.class);
        try{
            var root=JSON.readTree(raw);if(root==null||!root.isObject())return graph;
            for(Field field:NeutralEnrichmentResult.PRACTICAL){
                var array=root.get(field.name());if(array==null||!array.isArray())continue;
                var rows=new ArrayList<NeutralPracticalDetails.Detail>();int visited=0;
                for(var row:array){if(++visited>2048)break;
                    try{
                        if(!row.isObject()||row.get("factId")==null||!row.get("factId").isString())continue;
                        String ref=row.get("factId").stringValue();UUID id=UUID.fromString(ref);if(!id.toString().equals(ref))continue;
                        if(field==Field.MENU)rows.add(new NeutralPracticalDetails.Menu(id,string(row,"menuName")));
                        else if(field==Field.PRICE)rows.add(new NeutralPracticalDetails.Price(id,string(row,"menuName"),string(row,"priceText")));
                        else rows.add(new NeutralPracticalDetails.Line(id,string(row,"label"),string(row,"value")));
                    }catch(RuntimeException invalidRow){/* Preserve all normal siblings and the graph. */}
                }
                if(!rows.isEmpty())fields.put(field,rows);
            }
        }catch(RuntimeException invalidOptionalSidecar){return graph;}
        return graph.withPracticalDetails(new NeutralPracticalDetails(fields));
    }
    private static String string(tools.jackson.databind.JsonNode row,String key){var value=row.get(key);return value!=null&&value.isString()?value.stringValue():null;}
}
