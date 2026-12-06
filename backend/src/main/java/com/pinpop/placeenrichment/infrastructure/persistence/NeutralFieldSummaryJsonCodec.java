package com.pinpop.placeenrichment.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Separate optional sidecar; the historical graph codec and shape do not change. */
public final class NeutralFieldSummaryJsonCodec {
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private NeutralFieldSummaryJsonCodec(){}
    public static String write(NeutralEnrichmentResult graph){
        var root=JSON.createObjectNode();
        graph.fieldSummaries().forEach((field,summary)->{
            var value=root.putObject(field.name());value.put("text",summary.text());
            var ids=value.putArray("factIds");summary.factIds().forEach(id->ids.add(id.toString()));
        });return root.toString();
    }
    public static NeutralEnrichmentResult read(NeutralEnrichmentResult graph,String raw){
        if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>65536)return graph;
        var summaries=new EnumMap<Field,NeutralFieldSummary>(Field.class);
        try{
            var root=JSON.readTree(raw);if(root==null||!root.isObject())return graph;
            for(Field field:NeutralEnrichmentResult.PRACTICAL)try{
                var value=root.get(field.name());if(value==null||!value.isObject())continue;
                var text=value.get("text");var refs=value.get("factIds");
                if(text==null||!text.isString()||refs==null||!refs.isArray()||refs.isEmpty()||refs.size()>48)continue;
                var ids=new ArrayList<UUID>();
                for(var ref:refs){if(!ref.isString())throw new IllegalArgumentException("summary reference type");
                    UUID id=UUID.fromString(ref.stringValue());if(!id.toString().equals(ref.stringValue()))throw new IllegalArgumentException("summary reference form");ids.add(id);}
                summaries.put(field,new NeutralFieldSummary(text.stringValue(),ids));
            }catch(RuntimeException invalidMember){/* Only this optional field is absent. */}
        }catch(RuntimeException invalidSidecar){return graph;}
        return graph.withFieldSummaries(summaries);
    }
}
