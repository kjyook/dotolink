package com.pinpop.placeenrichment.infrastructure.persistence;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import tools.jackson.core.*;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** Exact stored shapes. Errors intentionally omit input text, URLs and parser diagnostics. */
public final class NeutralEnrichmentJsonCodec {
    public static final int RESULT_BYTES=1048576, METADATA_BYTES=65536;
    private static final JsonMapper JSON=JsonMapper.builder(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(24)
            .maxStringLength(8192).maxNumberLength(64).build()).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    public String writeResult(NeutralEnrichmentResult result) {
        var value=object("status",result.status(),"policyVersion",result.policyVersion(),"researchedAt",time(result.researchedAt()),
            "reason",result.reason(),"fields",result.fields(),"facts",result.facts(),"citations",result.citations().stream()
                .map(c->object("id",c.id(),"sourceKind",c.sourceKind(),"retrievalMethod",c.retrievalMethod(),
                    "sourceOrigin",c.sourceOrigin(),"pageDigest",c.pageDigest(),"observedAt",time(c.observedAt()),"publishedAt",time(c.publishedAt()))).toList(),
            "keywords",result.keywords(),"conflicts",result.conflicts(),"warnings",result.warnings(),"description",result.description());
        String json=write(value,RESULT_BYTES); readResult(json); return json;
    }
    public NeutralEnrichmentResult readResult(String json) {
        try {
            var n=read(json,RESULT_BYTES);
            keys(n,"status","policyVersion","researchedAt","reason","fields","facts","citations","keywords","conflicts","warnings","description");
            var fields=new EnumMap<Field,FieldState>(Field.class);var fs=n.get("fields");keys(fs,"MENU","PRICE","PARKING","BUSINESS_HOURS");
            for(var field:NeutralEnrichmentResult.PRACTICAL) {
                var v=fs.get(field.name());keys(v,"applicability","status","factIds");
                fields.put(field,new FieldState(en(v.get("applicability"),Applicability.class),en(v.get("status"),FieldStatus.class),ids(v.get("factIds"))));
            }
            var facts=list(n.get("facts"),48,v->{keys(v,"id","field","value","citationIds");return new MapFirstSnapshot.Fact(uuid(v.get("id")),en(v.get("field"),Field.class),text(v.get("value")),ids(v.get("citationIds")));});
            var citations=list(n.get("citations"),5,v->{keys(v,"id","sourceKind","retrievalMethod","sourceOrigin","pageDigest","observedAt","publishedAt");
                return new Citation(uuid(v.get("id")),en(v.get("sourceKind"),SourceKind.class),en(v.get("retrievalMethod"),RetrievalMethod.class),
                    text(v.get("sourceOrigin")),text(v.get("pageDigest")),instant(v.get("observedAt")),nullable(v.get("publishedAt"),NeutralEnrichmentJsonCodec::instant));});
            var keywords=list(n.get("keywords"),16,v->{keys(v,"id","text","citationIds");return new MapFirstSnapshot.Keyword(uuid(v.get("id")),text(v.get("text")),ids(v.get("citationIds")));});
            var conflicts=list(n.get("conflicts"),32,v->{keys(v,"field","alternatives","selectedValue","selectionReason");
                return new MapFirstSnapshot.Conflict(en(v.get("field"),Field.class),list(v.get("alternatives"),48,a->{keys(a,"value","citationIds");return new MapFirstSnapshot.Alternative(text(a.get("value")),ids(a.get("citationIds")));}),
                    nullable(v.get("selectedValue"),NeutralEnrichmentJsonCodec::text),text(v.get("selectionReason")));});
            var warnings=list(n.get("warnings"),512,v->{keys(v,"code","field");return new Warning(en(v.get("code"),WarningCode.class),nullable(v.get("field"),a->en(a,Field.class)));});
            var description=nullable(n.get("description"),v->{keys(v,"text","citationIds");return new Description(text(v.get("text")),ids(v.get("citationIds")));});
            return new NeutralEnrichmentResult(en(n.get("status"),Status.class),text(n.get("policyVersion")),nullable(n.get("researchedAt"),NeutralEnrichmentJsonCodec::instant),
                nullable(n.get("reason"),v->en(v,Reason.class)),fields,facts,citations,keywords,conflicts,warnings,description);
        } catch(RuntimeException bad) {throw invalid();}
    }
    public String writeProfiles(List<EnrichmentSourceProfile> profiles) {
        String json=write(profiles.stream().map(NeutralEnrichmentJsonCodec::profileValue).toList(),METADATA_BYTES);readProfiles(json);return json;
    }
    public List<EnrichmentSourceProfile> readProfiles(String json) {
        try {
            var profiles=list(read(json,METADATA_BYTES),2,NeutralEnrichmentJsonCodec::profile);
            if(profiles.isEmpty() || profiles.stream().map(EnrichmentSourceProfile::source).distinct().count()!=profiles.size()) throw invalid();
            return profiles;
        }catch(RuntimeException bad){throw invalid();}
    }
    private static Map<String,Object> profileValue(EnrichmentSourceProfile p) {
        return object("source",p.source(),"profileId",p.profileId(),"revisionDigest",p.revisionDigest(),"accountBinding",p.accountBinding(),"appBinding",p.appBinding(),
            "evidenceReference",p.evidenceReference(),"evidenceDigest",p.evidenceDigest(),"validFrom",time(p.validFrom()),"validUntil",time(p.validUntil()),
            "retentionDeadline",time(p.retentionDeadline()),"deletionObligation",p.deletionObligation(),"capabilities",p.capabilities(),
            "fieldAllowlist",p.fieldAllowlist(),"queryInputFieldAllowlist",p.queryInputFieldAllowlist(),"derivedOutputFieldAllowlist",p.derivedOutputFieldAllowlist(),
            "modelInput",p.modelInput(),"rawPersistence",false);
    }
    private static EnrichmentSourceProfile profile(JsonNode n) {
        keys(n,"source","profileId","revisionDigest","accountBinding","appBinding","evidenceReference","evidenceDigest","validFrom","validUntil","retentionDeadline",
            "deletionObligation","capabilities","fieldAllowlist","queryInputFieldAllowlist","derivedOutputFieldAllowlist","modelInput","rawPersistence");
        var p=new EnrichmentSourceProfile(en(n.get("source"),Source.class),text(n.get("profileId")),text(n.get("accountBinding")),text(n.get("appBinding")),
            text(n.get("evidenceReference")),text(n.get("evidenceDigest")),instant(n.get("validFrom")),instant(n.get("validUntil")),instant(n.get("retentionDeadline")),
            text(n.get("deletionObligation")),list(n.get("capabilities"),Capability.values().length,v->en(v,Capability.class)),strings(n.get("fieldAllowlist")),strings(n.get("queryInputFieldAllowlist")),strings(n.get("derivedOutputFieldAllowlist")));
        p.requireRevision(text(n.get("revisionDigest")));
        if(bool(n.get("modelInput"))!=p.modelInput() || bool(n.get("rawPersistence"))) throw invalid();return p;
    }
    public String writeBudget(NeutralEnrichmentBudget b) {
        return write(object("schemaVersion",b.schemaVersion(),"priceRevision",b.priceRevision(),"validUntil",time(b.validUntil()),"jobMaxUsd",b.jobMaxUsd(),
            "maxDispatchUsd",b.maxDispatchUsd(),"model",b.model(),"outputTokenCeiling",b.outputTokenCeiling(),"thinkingLevel",b.thinkingLevel()),METADATA_BYTES);
    }
    public NeutralEnrichmentBudget readBudget(String json) {
        try {
            var n=read(json,METADATA_BYTES);keys(n,"schemaVersion","priceRevision","validUntil","jobMaxUsd","maxDispatchUsd","model","outputTokenCeiling","thinkingLevel");
            var caps=n.get("maxDispatchUsd");keys(caps,Arrays.stream(Operation.values()).filter(Operation::paid).map(Enum::name).toArray(String[]::new));
            var amounts=new EnumMap<Operation,BigDecimal>(Operation.class);
            for(var operation:Operation.values()) if(operation.paid()) amounts.put(operation,decimal(caps.get(operation.name())));
            return new NeutralEnrichmentBudget(text(n.get("schemaVersion")),text(n.get("priceRevision")),instant(n.get("validUntil")),decimal(n.get("jobMaxUsd")),amounts,
                text(n.get("model")),Math.toIntExact(integer(n.get("outputTokenCeiling"))),text(n.get("thinkingLevel")));
        }catch(RuntimeException bad){throw invalid();}
    }
    public String writeCalls(List<NeutralEnrichmentCall> calls) {return write(calls,METADATA_BYTES);}
    public List<NeutralEnrichmentCall> readCalls(String json) {
        try {return list(read(json,METADATA_BYTES),16,n->{
            keys(n,"operation","ordinal","outcome","durationMillis","actualCallCount","tavilyCredits","promptTokens","outputTokens","totalTokens","thinkingTokens","reservedUsd","actualUsd","sourceUseIds");
            return new NeutralEnrichmentCall(en(n.get("operation"),Operation.class),Math.toIntExact(integer(n.get("ordinal"))),en(n.get("outcome"),Outcome.class),integer(n.get("durationMillis")),
                nullable(n.get("actualCallCount"),v->Math.toIntExact(integer(v))),nullable(n.get("tavilyCredits"),NeutralEnrichmentJsonCodec::decimal),
                nullable(n.get("promptTokens"),NeutralEnrichmentJsonCodec::integer),nullable(n.get("outputTokens"),NeutralEnrichmentJsonCodec::integer),
                nullable(n.get("totalTokens"),NeutralEnrichmentJsonCodec::integer),nullable(n.get("thinkingTokens"),NeutralEnrichmentJsonCodec::integer),
                decimal(n.get("reservedUsd")),nullable(n.get("actualUsd"),NeutralEnrichmentJsonCodec::decimal),ids(n.get("sourceUseIds")));
        });}catch(RuntimeException bad){throw invalid();}
    }
    public String writeIds(List<UUID> ids){return write(ids,METADATA_BYTES);}
    public List<UUID> readIds(String json){try{return ids(read(json,METADATA_BYTES));}catch(RuntimeException bad){throw invalid();}}
    private static JsonNode read(String json,int max) {
        if(json==null || json.getBytes(StandardCharsets.UTF_8).length>max) throw invalid();return JSON.readTree(json);
    }
    private static String write(Object value,int max) {
        try {String json=JSON.writeValueAsString(value);if(json.getBytes(StandardCharsets.UTF_8).length>max) throw invalid();return json;}
        catch(RuntimeException bad){throw invalid();}
    }
    private static void keys(JsonNode node,String... names) {
        if(node==null || !node.isObject() || node.size()!=names.length) throw invalid();
        for(String name:names) if(!node.has(name)) throw invalid();
    }
    private static String text(JsonNode n){if(n==null || !n.isString()) throw invalid();return n.asString();}
    private static boolean bool(JsonNode n){if(n==null || !n.isBoolean()) throw invalid();return n.booleanValue();}
    private static long integer(JsonNode n){if(n==null || !n.isIntegralNumber() || !n.canConvertToLong()) throw invalid();return n.longValue();}
    private static BigDecimal decimal(JsonNode n){if(n==null || !n.isNumber()) throw invalid();return n.decimalValue();}
    private static UUID uuid(JsonNode n){String s=text(n);UUID v=UUID.fromString(s);if(!v.toString().equals(s)) throw invalid();return v;}
    private static Instant instant(JsonNode n){String s=text(n);if(!s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")) throw invalid();Instant t=Instant.parse(s);if(!t.toString().equals(s)) throw invalid();return t;}
    private static <E extends Enum<E>> E en(JsonNode n,Class<E> type){return Enum.valueOf(type,text(n));}
    private static <T> T nullable(JsonNode n,Function<JsonNode,T> parse){if(n==null)throw invalid();return n.isNull()?null:parse.apply(n);}
    private static <T> List<T> list(JsonNode n,int max,Function<JsonNode,T> parse){if(n==null || !n.isArray() || n.size()>max)throw invalid();List<T> values=new ArrayList<>();for(var v:n)values.add(parse.apply(v));return List.copyOf(values);}
    private static List<UUID> ids(JsonNode n){return list(n,48,NeutralEnrichmentJsonCodec::uuid);}
    private static List<String> strings(JsonNode n){return list(n,16,NeutralEnrichmentJsonCodec::text);}
    private static String time(Instant value){return value==null?null:value.toString();}
    private static Map<String,Object> object(Object... kv){var m=new LinkedHashMap<String,Object>();for(int i=0;i<kv.length;i+=2)m.put((String)kv[i],kv[i+1]);return m;}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid neutral enrichment JSON");}
}
