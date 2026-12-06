package com.pinpop.recommendation.infrastructure;
import com.pinpop.recommendation.application.port.out.RecommendationSelection;
import com.pinpop.recommendation.domain.RecommendationDocument;
import java.util.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
public final class RecommendationJsonSelection implements RecommendationSelection {
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    @Override public List<Chosen> parse(String json,List<UUID> candidates,int limit){
        var root=JSON.readTree(json);if(!root.isObject()||root.size()!=1||!root.has("items"))throw invalid();
        var rows=root.get("items");if(!rows.isArray()||rows.size()>limit)throw invalid();
        var seen=new HashSet<UUID>();var result=new ArrayList<Chosen>();
        for(var row:rows){
            if(!row.isObject()||row.size()!=2||!row.path("placeId").isString()||!row.path("reason").isString())throw invalid();
            UUID id=UUID.fromString(row.get("placeId").stringValue());String reason=RecommendationDocument.required(row.get("reason").stringValue());
            if(!candidates.contains(id)||!seen.add(id)||reason.codePointCount(0,reason.length())>200)throw invalid();
            result.add(new Chosen(id,reason));
        }return List.copyOf(result);
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid recommendation selection");}
}
