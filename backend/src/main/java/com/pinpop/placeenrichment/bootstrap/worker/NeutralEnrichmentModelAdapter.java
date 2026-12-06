package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.*;
import java.util.*;
import java.util.function.Function;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** Explicit model payloads. Generation.target is only for local validation and is never serialized. */
final class NeutralEnrichmentModelAdapter implements NeutralEnrichmentModelPort, NaverJointModelPort {
    private static final ObjectMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final RunStructuredPromptUseCase model;
    private final ModelInferenceSession session;
    private final AdmissionLease admission;
    private final NeutralEnrichmentCallAccess control;
    NeutralEnrichmentModelAdapter(RunStructuredPromptUseCase model,ModelInferenceSession session,
            AdmissionLease admission,NeutralEnrichmentCallAccess control) {
        this.model=model;this.session=session;this.admission=admission;this.control=control;
    }
    @Override public Prepared<ModelOutput> prepare(Generation input) {
        var body=new LinkedHashMap<String,Object>();
        body.put("requestedGroup",input.group());body.put("requestedFields",input.requestedFields().stream().sorted().map(Enum::name).toList());
        body.put("missingFields",input.missing().stream().sorted().map(Enum::name).toList());body.put("keywordsAllowed",input.keywordsAllowed());
        body.put("documents",input.documents().stream().map(NeutralEnrichmentModelAdapter::document).toList());
        return prepare(NeutralEnrichmentModelPort.RESOURCE_ROOT+(input.operation()==Operation.MODEL_MAP?"map":"web")+"-system-v1.txt",
            "place-enrichment/map-first-completion-v1/candidate-output-schema-v1.json",body,
            value->MapFirstModelAdapter.parse(value,input.requestedFields(),input.group()+"-"));
    }
    @Override public Prepared<MapFirstSelectionRecovery.Reply> prepare(Selection input) {
        // This route is gated separately by original-input model rights before preparation.
        var identity=new LinkedHashMap<String,Object>();identity.put("name",input.target().target().name());
        identity.put("roadAddress",input.target().target().roadAddress());identity.put("lotAddress",input.target().target().lotAddress());
        identity.put("branchName",input.target().branchName());
        return prepare("place-enrichment/map-first-completion-v1/selection-system-v1.txt",
            "place-enrichment/map-first-completion-v1/selection-output-schema-v1.json",
            Map.of("target",identity,"sources",input.documents().stream().map(NeutralEnrichmentModelAdapter::document).toList()),value->{
                try {
                    var root=JSON.readTree(value);var evaluations=new ArrayList<MapFirstSelectionRecovery.Evaluation>();
                    for(var row:root.required("evaluations")) {
                        var refs=new ArrayList<EvidenceLocator>();for(var ref:row.required("evidence"))refs.add(new EvidenceLocator(string(ref,"sourceId"),string(ref,"quote")));
                        evaluations.add(new MapFirstSelectionRecovery.Evaluation(string(row,"sourceId"),string(row,"identityStatus"),string(row,"pageKind"),
                            row.required("usableForExtract").booleanValue(),string(row,"sourceName"),string(row,"branchName"),refs,string(row,"reason")));
                    }
                    var selected=new ArrayList<String>();for(var id:root.required("selectedSourceIds"))selected.add(id.stringValue());
                    var reply=new MapFirstSelectionRecovery.Reply(evaluations,selected,string(root,"selectionReason"));
                    input.validate(reply);return reply;
                } catch(RuntimeException invalid) {throw invalid();}
            });
    }
    @Override public Prepared<List<Sentence>> prepare(Description input) {
        var items=input.materials().entrySet().stream().map(e->Map.of("ref",e.getKey().toString(),"field",e.getValue().field(),
            "value",e.getValue().value(),"citationIds",e.getValue().citationIds())).toList();
        return prepare(NeutralEnrichmentModelPort.RESOURCE_ROOT+"description-system-v1.txt","place-enrichment/map-first-description-v1/output-schema-v1.json",
            Map.of("items",items),value->{
                var description=MapFirstDescriptionAdapter.parse(value,input.materials());
                if(description.reason()==MapFirstDescription.Reason.EMPTY_OUTPUT)return List.of();
                if(description.status()!=MapFirstDescription.Status.GENERATED)throw invalid();
                return List.of(new Sentence(description.text(),description.itemRefs()));
            });
    }
    @Override public Prepared<NaverJointModelOutput> prepareNaver(NaverJointModelPort.NaverInput input) {
        var body = new LinkedHashMap<String,Object>(); body.put("target", jointTarget(input.target()));
        body.put("identityCoreVerified", true); body.put("requestedFields", input.requested().stream().sorted().map(Enum::name).toList());
        body.put("keywordsAllowed", input.keywordsAllowed());body.put("introductionAllowed",input.introductionAllowed());
        body.put("documents", input.documents().stream().map(doc -> {
            var values = doc.values().stream().map(value -> Map.of("ref",value.ref(),"path",value.path(),"field",value.field(),
                "value",JSON.readTree(value.json()))).toList();
            return Map.of("sourceId",doc.sourceId(),"values",values,"omittedFields",doc.omittedFields().stream().sorted().toList());
        }).toList());
        return prepare(NaverJointModelPort.RESOURCE_ROOT+"naver-system-v1.txt",NaverJointModelPort.RESOURCE_ROOT+"naver-output-schema-v1.json",
            body,value -> parseJoint(value,false,input.requested(),input.keywordsAllowed(),input.introductionAllowed(),Set.of()),NaverParserVersion.V3.modelProfileVersion());
    }
    @Override public Prepared<NaverJointModelOutput> prepareWeb(NaverJointModelPort.WebInput input) {
        var body = new LinkedHashMap<String,Object>(); body.put("target",jointTarget(input.target()));
        body.put("missingFields",input.missing().stream().sorted().map(Enum::name).toList()); body.put("requestedGroup",input.group());
        body.put("keywordsAllowed",input.keywordsAllowed());body.put("introductionAllowed",input.introductionAllowed());body.put("selectedMenus",input.menus().stream().map(menu -> Map.of("ref",menu.ref(),"name",menu.name())).toList());
        body.put("documents",input.documents().stream().map(NeutralEnrichmentModelAdapter::document).toList());
        return prepare(NaverJointModelPort.RESOURCE_ROOT+"web-system-v1.txt",NaverJointModelPort.RESOURCE_ROOT+"web-output-schema-v1.json",
            body,value -> parseJoint(value,true,input.missing(),input.keywordsAllowed(),input.introductionAllowed(),input.documents().stream().map(Document::sourceId).collect(java.util.stream.Collectors.toSet())),
            NaverParserVersion.V3.modelProfileVersion());
    }
    @Override public Prepared<List<NaverJointDescription.Sentence>> prepareDescription(NaverJointDescription.Allowed input) {
        var items=input.items().values().stream().map(item->Map.of("ref",item.id().toString(),"kind",item.kind().name(),
            "topic",item.topic().name(),"value",item.value())).toList();
        return prepare(NaverJointModelPort.RESOURCE_ROOT+"description-system-v2.txt",NaverJointModelPort.RESOURCE_ROOT+"description-output-schema-v2.json",
            Map.of("items",items,"practicalExclusions",input.practicalExclusions()),value->{
                var reply=JSON.readTree(value);keys(reply,Set.of("sentences"));var rows=reply.required("sentences");
                if(!rows.isArray()||rows.size()>5)throw invalid();var result=new ArrayList<NaverJointDescription.Sentence>();
                for(var row:rows){keys(row,Set.of("text","itemRefs"));var refs=row.required("itemRefs");if(!refs.isArray()||refs.isEmpty()||refs.size()>28)throw invalid();
                    var ids=new ArrayList<UUID>();for(var ref:refs){if(!ref.isString())throw invalid();ids.add(UUID.fromString(ref.stringValue()));}
                    result.add(new NaverJointDescription.Sentence(requiredString(row,"text"),ids));
                }
                if(!result.isEmpty()&&NaverJointDescription.render(result,input)==null)throw invalid();return List.copyOf(result);
            },"naver-direct-description.v2");
    }
    private static Map<String,Object> jointTarget(NaverJointModelPort.TargetInput target) {
        var result = new LinkedHashMap<String,Object>(); result.put("name",target.name());result.put("address",target.address());
        if(target.category()!=null)result.put("category",target.category());if(target.branchName()!=null)result.put("branchName",target.branchName());
        return result;
    }
    private static NaverJointModelOutput parseJoint(String value,boolean web,Set<Field> requested,boolean keywords,boolean introductionAllowed,Set<String> sourceIds) {
        var root=JSON.readTree(value);
        keys(root,web?Set.of("applicability","applicabilityEvidence","facts","sources","introductionObservations"):Set.of("identityVerified","applicability","applicabilityEvidence","facts","introductionObservations"));
        boolean verified=web;if(!web){if(!root.required("identityVerified").isBoolean())throw invalid();verified=root.required("identityVerified").booleanValue();}
        var facts=new ArrayList<NaverJointModelOutput.Fact>();
        if(!root.required("facts").isArray())throw invalid();
        for(var row:root.required("facts")) {
            keys(row,Set.of("factId","field","status","value","menuRef","evidence"));
            var field=Field.valueOf(requiredString(row,"field"));
            if(field==Field.FEATURE_REVIEW?!keywords:!requested.contains(field))throw invalid();
            facts.add(new NaverJointModelOutput.Fact(requiredString(row,"factId"),field,
                com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus.valueOf(requiredString(row,"status")),
                requiredString(row,"value"),nullableString(row,"menuRef"),jointRefs(row.required("evidence"))));
        }
        var sources=new ArrayList<NaverJointModelOutput.SourceDecision>();
        if(web){
            if(!root.required("sources").isArray())throw invalid();
            for(var row:root.required("sources")){
                keys(row,Set.of("sourceId","relation","venueAddress","addressQuote"));
                sources.add(new NaverJointModelOutput.SourceDecision(requiredString(row,"sourceId"),NaverJointModelOutput.Relation.valueOf(requiredString(row,"relation")),
                    nullableString(row,"venueAddress"),nullableString(row,"addressQuote")));
            }
            if(!sources.stream().map(NaverJointModelOutput.SourceDecision::sourceId).collect(java.util.stream.Collectors.toSet()).equals(sourceIds))throw invalid();
        }
        var observations=new ArrayList<NaverJointModelOutput.IntroductionObservation>();
        var rows=root.required("introductionObservations");if(!rows.isArray()||rows.size()>12||!introductionAllowed&&!rows.isEmpty())throw invalid();
        for(var row:rows){
            keys(row,Set.of("id","kind","topic","value","evidence"));
            observations.add(new NaverJointModelOutput.IntroductionObservation(requiredString(row,"id"),
                NaverJointModelOutput.ObservationKind.valueOf(requiredString(row,"kind")),
                NaverJointModelOutput.ObservationTopic.valueOf(requiredString(row,"topic")),requiredString(row,"value"),jointRefs(row.required("evidence"))));
        }
        return new NaverJointModelOutput(verified,NaverPlaceObservation.MenuApplicability.valueOf(requiredString(root,"applicability")),
            jointRefs(root.required("applicabilityEvidence")),facts,sources,observations);
    }
    private static List<NaverJointModelOutput.Ref> jointRefs(JsonNode rows){
        if(!rows.isArray()||rows.size()>3)throw invalid();var result=new ArrayList<NaverJointModelOutput.Ref>();
        for(var row:rows){keys(row,Set.of("sourceId","ref","quote"));result.add(new NaverJointModelOutput.Ref(requiredString(row,"sourceId"),requiredString(row,"ref"),requiredString(row,"quote")));}
        return result;
    }
    private static void keys(JsonNode row,Set<String> expected){
        if(!row.isObject())throw invalid();var actual=new HashSet<String>();for(var entry:row.properties())actual.add(entry.getKey());if(!actual.equals(expected))throw invalid();
    }
    private static String requiredString(JsonNode row,String field){var value=row.required(field);if(!value.isString())throw invalid();return value.stringValue();}
    private static String nullableString(JsonNode row,String field){var value=row.required(field);return value.isNull()?null:requiredString(row,field);}
    private <T>Prepared<T> prepare(String system,String schemaName,Map<String,Object> body,Function<String,T> parse) {
        return prepare(system,schemaName,body,parse,"naver-direct-enrichment.v1");
    }
    private <T>Prepared<T> prepare(String system,String schemaName,Map<String,Object> body,Function<String,T> parse,String profileVersion) {
        var schema=JSON.readTree(MapFirstModelAdapter.resource(schemaName));MapFirstModelAdapter.stripWireBounds(schema);
        var profile=new StructuredPromptProfile("place-naver-direct",profileVersion,"gemini-3.5-flash-lite",
            MapFirstModelAdapter.resource(system),JSON.writeValueAsString(schema),MapFirstTypes.RESPONSE_BYTE_CAP);
        var input=new StructuredPromptInput("UNTRUSTED_SOURCE_DATA_JSON\n"+JSON.writeValueAsString(body));
        if(MapFirstTypes.bytes(input.text())>MapFirstTypes.INPUT_BYTE_CAP)throw invalid();
        int bytes=StructuredPromptRequestSizer.bytes(profile,input,JSON);
        return new Prepared<>() {
            @Override public int requestBytes(){return bytes;}
            @Override public T invoke(NeutralEnrichmentCallAccess.Reservation reservation) {
                if(model==null||session==null)throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.DISABLED,false,false);
                long start=System.nanoTime();
                var result=NeutralModelInvocation.run(model,session,profile,input,control,reservation,admission);
                var usage=result.observation();T parsed=null;RuntimeException failure=null;
                Outcome outcome=NeutralModelInvocation.outcome(usage,reservation.splitPermitBudget());
                if(result instanceof RunStructuredPromptResult.Failed failed){
                    failure="GEMINI_OUTPUT_LIMIT".equals(failed.providerReasonCode())||failed.reason()==ModelInferenceFailureReason.RESPONSE_TOO_LARGE
                        ?new OutputLimit():MapFirstModelAdapter.mapped(failed);
                }else{
                    try{parsed=parse.apply(((RunStructuredPromptResult.Succeeded)result).json());}
                    catch(RuntimeException rejected){outcome=Outcome.INVALID_OUTPUT;failure=invalid();}
                }
                reservation.complete(new NeutralEnrichmentCallAccess.Observation(outcome,
                    Math.min(240000,Duration.ofNanos(System.nanoTime()-start).toMillis()),usage.callCount(),null,
                    usage.promptTokenCount(),usage.candidatesTokenCount(),usage.totalTokenCount(),usage.thoughtsTokenCount(),0,0,0));
                control.check();
                if(failure!=null)throw failure;
                return parsed;
            }
            @Override public String toString(){return "PreparedNeutralModel[redacted]";}
        };
    }
    private static Map<String,Object> document(Document value) {
        return Map.of("sourceId",value.sourceId(),"title",value.title(),"text",value.text());
    }
    private static String string(JsonNode row,String field){var value=row.required(field);return value.isNull()?null:value.stringValue();}
    private static MapFirstProviderFailure invalid(){return new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT,false,false);}
}
