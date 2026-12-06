package com.pinpop.modelinference.infrastructure.gemini;

import com.pinpop.modelinference.application.port.out.ProviderUsageObserver;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Request-local facts, independent of the repeated log stages and tolerant business parser. */
final class GeminiCostObservation {
    private final ProviderUsageObserver.Call call;
    private boolean dispatched;
    private String outcome="transport_error";
    private Map<String,BigDecimal> units=Map.of();
    private boolean complete;
    GeminiCostObservation(ProviderUsageObserver observer,String model) { call=observer.open("generate_content",model); }
    void dispatched() { dispatched=true;call.dispatched(); }
    void outcome(String value) { outcome=value; }
    void delivered(byte[] body) {
        try {
            var mapper=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();
            JsonNode root;
            try(var parser=mapper.createParser(body)) { root=mapper.readTree(parser);if(parser.nextToken()!=null) return; }
            if(root==null) return;
            JsonNode usage=root.path("usageMetadata");
            Long prompt=count(usage.get("promptTokenCount")),cached=count(usage.get("cachedContentTokenCount")),
                    output=count(usage.get("candidatesTokenCount")),thinking=count(usage.get("thoughtsTokenCount")),total=count(usage.get("totalTokenCount"));
            // UsageMetadata uses proto3 int32: a zero cached count may be omitted from JSON.
            // Request cache settings do not establish zero because implicit caching can apply.
            if(usage.isObject() && !usage.has("cachedContentTokenCount") && prompt!=null && output!=null) cached=0L;
            // MINIMAL alone does not establish zero thinking tokens.
            if(!usage.has("thoughtsTokenCount") && prompt!=null && output!=null && total!=null
                    && BigDecimal.valueOf(total).compareTo(BigDecimal.valueOf(prompt).add(BigDecimal.valueOf(output)))==0) thinking=0L;
            Map<String,BigDecimal> known=new HashMap<>();
            if(prompt!=null && cached!=null && cached<=prompt) {
                known.put("input_uncached_token",BigDecimal.valueOf(prompt-cached));known.put("input_cached_token",BigDecimal.valueOf(cached));
            }
            if(output!=null) known.put("output_token",BigDecimal.valueOf(output));
            if(thinking!=null) known.put("thinking_token",BigDecimal.valueOf(thinking));
            units=Map.copyOf(known);complete=known.size()==4;
            if(usage.has("totalTokenCount") && (total==null || prompt==null || output==null || thinking==null
                    || BigDecimal.valueOf(total).compareTo(BigDecimal.valueOf(prompt).add(BigDecimal.valueOf(output)).add(BigDecimal.valueOf(thinking)))!=0)) complete=false;
        } catch(RuntimeException ignored) { complete=false; }
    }
    void finish(ModelTransportResult result) {
        if(!dispatched) return;
        if(outcome.equals("success") && !(result instanceof ModelTransportResult.Succeeded)) outcome="invalid_response";
        call.result(outcome);call.usage(units,complete,null,null);
    }
    private static Long count(JsonNode node) {
        return node!=null && node.isIntegralNumber() && node.canConvertToLong() && node.longValue()>=0 ? node.longValue() : null;
    }
}
