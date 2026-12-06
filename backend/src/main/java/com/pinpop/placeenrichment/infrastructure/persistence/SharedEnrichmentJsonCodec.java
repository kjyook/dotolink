package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.domain.persistence.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import tools.jackson.core.*;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Exact, separately versioned source authority. Parser errors never contain source content. */
public final class SharedEnrichmentJsonCodec {
    private static final JsonMapper JSON=JsonMapper.builder(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(24).maxStringLength(8192).maxNumberLength(64).build()).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final NeutralEnrichmentJsonCodec legacy=new NeutralEnrichmentJsonCodec();
    public SharedUsePolicy readPolicy(String raw) {
        try {
            var n=read(raw,65536);keys(n,"schemaVersion","localQueryInput","sources");
            if(!SharedUsePolicy.SCHEMA.equals(text(n.get("schemaVersion"))))throw invalid();
            var sources=n.get("sources");keys(sources,"NAVER_PUBLIC_HTML","TAVILY_WEB");
            var out=new ArrayList<SharedEnrichmentSourceProfile>();
            for(var source:EnrichmentSourceProfile.Source.values())out.add(source(source,sources.get(source.name())));
            return new SharedUsePolicy(grant(n.get("localQueryInput"),false),out);
        } catch(RuntimeException rejected){throw invalid();}
    }
    public List<SharedEnrichmentSourceProfile> readProfiles(String raw) {
        try {var a=read(raw,65536);if(!a.isArray()||a.isEmpty()||a.size()>2)throw invalid();
            var out=new ArrayList<SharedEnrichmentSourceProfile>();for(var n:a){keys(n,"source","information","images");out.add(new SharedEnrichmentSourceProfile(EnrichmentSourceProfile.Source.valueOf(text(n.get("source"))),grant(n.get("information"),true),grant(n.get("images"),true)));}
            if(out.stream().map(SharedEnrichmentSourceProfile::source).distinct().count()!=out.size())throw invalid();return List.copyOf(out);
        }catch(RuntimeException rejected){throw invalid();}
    }
    private SharedEnrichmentSourceProfile source(EnrichmentSourceProfile.Source source,JsonNode n){keys(n,"information","images");return new SharedEnrichmentSourceProfile(source,grant(n.get("information"),true),grant(n.get("images"),true));}
    private SharedEnrichmentSourceProfile.Grant grant(JsonNode n,boolean collection){
        if(collection)keys(n,"use","collect","useUntil","retentionLimit");else keys(n,"use","useUntil","retentionLimit");
        if(collection&&!n.get("collect").isBoolean())throw invalid();
        var r=n.get("retentionLimit");SharedEnrichmentSourceProfile.Retention limit=null;
        if(!r.isNull()){
            var mode=SharedEnrichmentSourceProfile.Mode.valueOf(text(r.get("mode")));
            switch(mode){
                case NONE -> {keys(r,"mode");limit=new SharedEnrichmentSourceProfile.Retention(mode,null,null);}
                case UNTIL -> {keys(r,"mode","at");limit=new SharedEnrichmentSourceProfile.Retention(mode,instant(r.get("at")),null);}
                case MAX_AGE -> {keys(r,"mode","seconds");if(!r.get("seconds").isIntegralNumber()||!r.get("seconds").canConvertToLong())throw invalid();limit=new SharedEnrichmentSourceProfile.Retention(mode,null,r.get("seconds").longValue());}
            }
        }
        return new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.valueOf(text(n.get("use"))),collection&&n.get("collect").booleanValue(),n.get("useUntil").isNull()?null:instant(n.get("useUntil")),limit);
    }
    private JsonNode grantValue(SharedEnrichmentSourceProfile.Grant g,boolean collection){
        var n=JSON.createObjectNode();n.put("use",g.use().name());if(collection)n.put("collect",g.collect());n.put("useUntil",g.useUntil()==null?null:g.useUntil().toString());
        if(g.retentionLimit()==null)n.putNull("retentionLimit");else {var r=n.putObject("retentionLimit");r.put("mode",g.retentionLimit().mode().name());if(g.retentionLimit().at()!=null)r.put("at",g.retentionLimit().at().toString());if(g.retentionLimit().seconds()!=null)r.put("seconds",g.retentionLimit().seconds());}return n;
    }
    public String writeProfiles(List<SharedEnrichmentSourceProfile> profiles){var a=JSON.createArrayNode();for(var p:profiles){var n=a.addObject();n.put("source",p.source().name());n.set("information",grantValue(p.information(),true));n.set("images",grantValue(p.images(),true));}return a.toString();}
    public String writePolicy(SharedUsePolicy policy){var n=JSON.createObjectNode();n.put("schemaVersion",SharedUsePolicy.SCHEMA);n.set("localQueryInput",grantValue(policy.localQueryInput(),false));var sources=n.putObject("sources");for(var p:policy.sources()){var v=sources.putObject(p.source().name());v.set("information",grantValue(p.information(),true));v.set("images",grantValue(p.images(),true));}return n.toString();}
    public String writeGraph(NeutralEnrichmentResult result) {
        if(result.status()!=NeutralEnrichmentResult.Status.READY && result.status()!=NeutralEnrichmentResult.Status.PARTIAL) throw invalid();
        ObjectNode node=(ObjectNode)read(legacy.writeResult(result),1048576);
        node.put("policyVersion",SharedEnrichmentPolicy.ALGORITHM);
        String raw=node.toString();
        // Include the maximum freshness projection in the publication bound.
        int freshness=128+result.citations().size()*39;
        if(raw.getBytes(StandardCharsets.UTF_8).length+freshness>524288) throw new ResultTooLarge();
        return raw;
    }
    public NeutralEnrichmentResult readGraph(String raw) {
        // PostgreSQL jsonb emits separator whitespace; reserialize and enforce the compact wire bound below.
        var node=read(raw,1048576);
        if(!node.isObject() || !SharedEnrichmentPolicy.ALGORITHM.equals(text(node.get("policyVersion")))) throw invalid();
        ((ObjectNode)node).put("policyVersion",NeutralEnrichmentResult.POLICY);
        var result=legacy.readResult(node.toString()); writeGraph(result); return result;
    }
    public static final class ResultTooLarge extends IllegalArgumentException { public ResultTooLarge(){super("shared result too large");} }
    private static JsonNode read(String raw,int max) { if(raw==null || raw.getBytes(StandardCharsets.UTF_8).length>max) throw invalid(); return JSON.readTree(raw); }
    private static void keys(JsonNode n,String... names) { if(n==null || !n.isObject() || n.size()!=names.length) throw invalid(); for(String name:names) if(!n.has(name)) throw invalid(); }
    private static String text(JsonNode n) { if(n==null || !n.isString()) throw invalid(); return n.asString(); }
    private static Instant instant(JsonNode n) { String raw=text(n); if(!raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")) throw invalid(); Instant parsed=Instant.parse(raw);if(!parsed.toString().equals(raw))throw invalid();return parsed; }
    private static List<String> strings(JsonNode n) { if(n==null || !n.isArray() || n.size()>16) throw invalid(); var out=new ArrayList<String>(); for(var v:n) out.add(text(v)); return List.copyOf(out); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid shared enrichment JSON"); }
}
