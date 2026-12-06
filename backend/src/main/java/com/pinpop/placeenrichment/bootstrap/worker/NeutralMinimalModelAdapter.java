package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.*;
import java.util.*;
import java.util.function.Function;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** V4 feature-specific permissive wire; the common model inference gateway remains unchanged. */
final class NeutralMinimalModelAdapter implements NaverMinimalModelPort {
    private static final String KEYWORD_POLICY="naver-written-review-keywords.v4";
    private static final String KEYWORD_ROOT="place-enrichment/naver-written-review-keywords-v4/";
    private static final ObjectMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final RunStructuredPromptUseCase model;private final ModelInferenceSession session;
    private final AdmissionLease admission;private final NeutralEnrichmentCallAccess control;private final boolean reviews;
    NeutralMinimalModelAdapter(RunStructuredPromptUseCase model,ModelInferenceSession session,AdmissionLease admission,NeutralEnrichmentCallAccess control){
        this(model,session,admission,control,NaverParserVersion.V4);
    }
    NeutralMinimalModelAdapter(RunStructuredPromptUseCase model,ModelInferenceSession session,AdmissionLease admission,NeutralEnrichmentCallAccess control,NaverParserVersion version){
        if(!version.minimal())throw new IllegalArgumentException("minimal model version");
        this.model=model;this.session=session;this.admission=admission;this.control=control;this.reviews=version.reviewSummaries();
    }
    @Override public NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareNaver(NaverInput input){
        var body=new LinkedHashMap<String,Object>();body.put("target",target(input.target()));
        body.put("identityCoreVerified",input.evidence().selectedId()!=null);
        if(input.evidence().selectedId()!=null)body.put("observedPlaceId",input.evidence().selectedId());
        body.put("requestedFields",input.requested().stream().sorted().map(Enum::name).toList());
        body.put("keywordsAllowed",input.keywordsAllowed());body.put("introductionAllowed",input.introductionAllowed());
        if(reviews)body.put("keywordPolicyVersion",KEYWORD_POLICY);
        var projected=new LinkedHashMap<String,Map<String,Object>>();
        for(var doc:input.evidence().documents()){
            var values=doc.values().stream().filter(v->!reviews||!v.field().equals("keywords")).map(v->Map.of("field",v.field(),"ref",v.ref(),"value",JSON.readTree(v.json()))).toList();
            projected.put(doc.sourceId(),Map.of("sourceId",doc.sourceId(),"variant","PROJECTED","values",values,"omittedFields",doc.omittedFields()));
        }
        var selected=new LinkedHashMap<>(projected);body.put("documents",List.copyOf(selected.values()));
        for(var raw:input.evidence().rawDocuments().stream().sorted(Comparator.comparingInt(d->d.sourceId().equals("naver-mobile")?0:1)).toList()){
            var candidate=new LinkedHashMap<>(selected);var page=new LinkedHashMap<String,Object>();
            page.put("sourceId",raw.sourceId());page.put("variant","HTML_FALLBACK");page.put("html",raw.html());
            if(projected.containsKey(raw.sourceId()))page.put("projectedValues",projected.get(raw.sourceId()).get("values"));
            candidate.put(raw.sourceId(),page);body.put("documents",List.copyOf(candidate.values()));
            if(fits(naverSystem(),body))selected=candidate;
            else event(Stage.MODEL_INPUT,Reason.HTML_INPUT_LIMIT,null,1);
            body.put("documents",List.copyOf(selected.values()));
        }
        if(selected.isEmpty())throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INPUT_LIMIT,false,false);
        selected.forEach((id,doc)->control.observer().minimalInput(id.equals("naver-mobile")?Stage.NAVER_MOBILE:Stage.NAVER_SEARCH,
            InputVariant.valueOf((String)doc.get("variant")),JSON.writeValueAsBytes(doc).length));
        if(reviews)addReviews(input,body,selected);
        var ids=Set.copyOf(selected.keySet());
        return prepare(naverSystem(),schema(),body,value->decode(value,root->normalize(root,ids,input.requested(),input.keywordsAllowed(),input.introductionAllowed())),version());
    }
    @Override public NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareWeb(NaverJointModelPort.WebInput input){
        var body=new LinkedHashMap<String,Object>();body.put("target",target(input.target()));
        body.put("missingFields",input.missing().stream().sorted().map(Enum::name).toList());body.put("requestedGroup",input.group());
        body.put("keywordsAllowed",input.keywordsAllowed());body.put("introductionAllowed",input.introductionAllowed());
        if(reviews)body.put("keywordPolicyVersion",KEYWORD_POLICY);
        body.put("selectedMenus",input.menus().stream().map(m->Map.of("name",m.name())).toList());
        body.put("documents",input.documents().stream().map(d->Map.of("sourceId",d.sourceId(),"title",d.title(),"text",d.text())).toList());
        var ids=input.documents().stream().map(NeutralEnrichmentModelPort.Document::sourceId).collect(java.util.stream.Collectors.toUnmodifiableSet());
        if(reviews){body.put("existingNaverKeywords",input.existingNaverKeywords());body.put("remainingKeywordSlots",input.remainingKeywordSlots());}
        return prepare(reviews?KEYWORD_ROOT+"web-system-v4.txt":RESOURCE_ROOT+"web-system-v2.txt",schema(),body,value->decode(value,root->normalize(root,ids,input.missing(),input.keywordsAllowed(),input.introductionAllowed())),version());
    }
    @Override public NeutralEnrichmentModelPort.Prepared<List<NaverJointDescription.Sentence>> prepareDescription(NaverJointDescription.Allowed input){
        var body=Map.<String,Object>of("items",input.items().values().stream().map(i->Map.of("ref",i.id().toString(),"kind",i.kind().name(),"topic",i.topic().name(),"value",i.value())).toList(),"practicalExclusions",input.practicalExclusions());
        return prepare(RESOURCE_ROOT+"description-system-v3.txt",RESOURCE_ROOT+"description-output-schema-v3.json",body,value->decode(value,NaverMinimalOutputNormalizer::sentences),"naver-direct-description.v3");
    }
    private String version(){return reviews?KEYWORD_POLICY:"naver-direct-joint.v2";}
    private String naverSystem(){return reviews?KEYWORD_ROOT+"naver-system-v4.txt":RESOURCE_ROOT+"naver-system-v2.txt";}
    private String schema(){return reviews?KEYWORD_ROOT+"output-schema-v4.json":RESOURCE_ROOT+"output-schema-v2.json";}
    private NaverMinimalModelOutput normalize(JsonNode root,Set<String> ids,Set<MapFirstTypes.Field> fields,boolean keywords,boolean introduction){
        var normalizer=new NaverMinimalOutputNormalizer(ids,fields,keywords,introduction,reviews);
        return reviews?normalizer.readWithSummaries(root):normalizer.read(root);
    }
    private void addReviews(NaverInput input,Map<String,Object> body,Map<String,Map<String,Object>> selected){
        var seenIds=new HashSet<String>();var seenBodies=new HashSet<String>();int count=0,duplicates=0;
        var documents=input.evidence().documents().stream().sorted(Comparator.comparingInt(d->d.sourceId().equals("naver-mobile")?0:1)).toList();
        for(var document:documents){
            var original=selected.get(document.sourceId());if(original==null)continue;
            var material=document.reviewMaterial();
            duplicates=Math.min(2048,duplicates+material.duplicateReviews());
            if(material.droppedBranches()>0)event(Stage.ROW,Reason.REVIEW_BRANCH_DROPPED,null,Math.min(2048,material.droppedBranches()));
            if(material.visitorReviews().isEmpty()&&material.visibleReviewSection()==null)continue;
            var page=new LinkedHashMap<>(original);var optional=new LinkedHashMap<String,Object>();var rows=new ArrayList<Object>();
            optional.put("visitorReviews",rows);optional.put("reviewVariant","STRUCTURED");page.put("reviewMaterial",optional);selected.put(document.sourceId(),page);
            for(var review:material.visitorReviews()){
                if(count>=20)break;String key=review.bodyKey();
                if(review.id()!=null&&seenIds.contains(review.id())||key!=null&&seenBodies.contains(key)){duplicates++;continue;}
                rows.add(Map.of("kind",review.kind().name(),"content",JSON.readTree(review.json())));
                body.put("documents",List.copyOf(selected.values()));
                if(!fits(naverSystem(),body)){rows.removeLast();event(Stage.MODEL_INPUT,Reason.REVIEW_INPUT_LIMIT,null,1);continue;}
                if(review.id()!=null)seenIds.add(review.id());if(key!=null)seenBodies.add(key);count++;
            }
            if(material.visibleReviewSection()!=null){
                optional.put("visibleReviewSection",material.visibleReviewSection());optional.put("reviewVariant","VISIBLE_REVIEW_SECTION");
                body.put("documents",List.copyOf(selected.values()));
                if(!fits(naverSystem(),body)){
                    optional.remove("visibleReviewSection");optional.put("reviewVariant","STRUCTURED");event(Stage.MODEL_INPUT,Reason.REVIEW_INPUT_LIMIT,null,1);
                }
            }
            if(rows.isEmpty()&&!optional.containsKey("visibleReviewSection"))page.remove("reviewMaterial");
            body.put("documents",List.copyOf(selected.values()));
        }
        // Allocate venue guidance only after both sources' higher-priority review material.
        for(var document:documents){
            if(!document.sourceId().equals("naver-mobile")||document.reviewMaterial().mobilePlaceBody()==null)continue;
            var original=selected.get(document.sourceId());if(original==null)continue;
            var page=new LinkedHashMap<>(original);
            page.put("mobilePlaceBody",Map.of("kind","VENUE_GUIDE","text",document.reviewMaterial().mobilePlaceBody()));
            selected.put(document.sourceId(),page);body.put("documents",List.copyOf(selected.values()));
            if(!fits(naverSystem(),body)){
                selected.put(document.sourceId(),original);body.put("documents",List.copyOf(selected.values()));event(Stage.MODEL_INPUT,Reason.REVIEW_INPUT_LIMIT,null,1);
            }
        }
        body.put("documents",selected.values().stream().sorted(Comparator.comparingInt(d->"naver-mobile".equals(d.get("sourceId"))?0:1)).toList());
        event(Stage.MODEL_INPUT,Reason.REVIEW_SELECTED,null,count);event(Stage.MODEL_INPUT,Reason.REVIEW_DUPLICATE,null,Math.min(2048,duplicates));
    }
    private boolean fits(String system,Map<String,Object> body){
        var input=wireInput(body);if(MapFirstTypes.bytes(input.text())>MapFirstTypes.INPUT_BYTE_CAP)return false;
        var profile=profile(system,schema(),version());
        return StructuredPromptRequestSizer.bytes(profile,input,JSON)<=MapFirstTypes.REQUEST_BYTE_CAP;
    }
    private static Map<String,Object> target(NaverJointModelPort.TargetInput target){
        var result=new LinkedHashMap<String,Object>();result.put("name",target.name());result.put("address",target.address());
        if(target.category()!=null)result.put("category",target.category());if(target.branchName()!=null)result.put("branchName",target.branchName());return result;
    }
    private StructuredPromptProfile profile(String system,String schema,String version){
        String generation=MapFirstModelAdapter.resource(schema);
        // Only the new joint policy isolates optional rows after transport acceptance.
        String acceptance=KEYWORD_POLICY.equals(version)?"{\"type\":\"object\"}":generation;
        return new StructuredPromptProfile("place-naver-direct",version,"gemini-3.5-flash-lite",MapFirstModelAdapter.resource(system),
            generation,MapFirstTypes.RESPONSE_BYTE_CAP,acceptance);
    }
    private static StructuredPromptInput wireInput(Map<String,Object> body){return new StructuredPromptInput("UNTRUSTED_SOURCE_DATA_JSON\n"+JSON.writeValueAsString(body));}
    private <T>NeutralEnrichmentModelPort.Prepared<T> prepare(String system,String schema,Map<String,Object> body,Function<String,T> parser,String version){
        var profile=profile(system,schema,version);var input=wireInput(body);
        int bytes=StructuredPromptRequestSizer.bytes(profile,input,JSON);
        if(MapFirstTypes.bytes(input.text())>MapFirstTypes.INPUT_BYTE_CAP||bytes>MapFirstTypes.REQUEST_BYTE_CAP)
            throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INPUT_LIMIT,false,false);
        return new NeutralEnrichmentModelPort.Prepared<>(){
            public int requestBytes(){return bytes;}
            public T invoke(NeutralEnrichmentCallAccess.Reservation reservation){
                if(model==null||session==null)throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.DISABLED,false,false);
                long start=System.nanoTime();
                var result=NeutralModelInvocation.run(model,session,profile,input,control,reservation,admission);
                var usage=result.observation();Outcome outcome=NeutralModelInvocation.outcome(usage,reservation.splitPermitBudget());T parsed=null;RuntimeException failure=null;
                if(result instanceof RunStructuredPromptResult.Failed failed){
                    event(Stage.MODEL,"GEMINI_INVALID_JSON".equals(failed.providerReasonCode())?Reason.MODEL_INVALID_JSON:failed.reason()==ModelInferenceFailureReason.INVALID_OUTPUT?Reason.MODEL_SCHEMA_FAILURE:Reason.MODEL_PROVIDER_FAILURE,null,1);
                    failure="GEMINI_OUTPUT_LIMIT".equals(failed.providerReasonCode())||failed.reason()==ModelInferenceFailureReason.RESPONSE_TOO_LARGE
                        ?new NeutralEnrichmentModelPort.OutputLimit():MapFirstModelAdapter.mapped(failed);
                }else try{parsed=parser.apply(((RunStructuredPromptResult.Succeeded)result).json());}
                catch(DecodeFailure invalid){outcome=Outcome.INVALID_OUTPUT;event(invalid.stage,invalid.reason,null,1);failure=new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT,false,false);}
                catch(RuntimeException invalid){outcome=Outcome.INVALID_OUTPUT;event(Stage.ROW,Reason.MODEL_NORMALIZATION_FAILURE,null,1);failure=new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INVALID_OUTPUT,false,false);}
                reservation.complete(new NeutralEnrichmentCallAccess.Observation(outcome,Math.min(240000,Duration.ofNanos(System.nanoTime()-start).toMillis()),usage.callCount(),null,
                    usage.promptTokenCount(),usage.candidatesTokenCount(),usage.totalTokenCount(),usage.thoughtsTokenCount(),0,0,0));
                control.check();if(failure!=null)throw failure;return parsed;
            }
            @Override public String toString(){return "PreparedMinimalModel[<redacted>]";}
        };
    }
    private static <T>T decode(String value,Function<JsonNode,T> normalize){
        JsonNode root;
        try{root=JSON.readTree(value);}catch(RuntimeException invalid){throw new DecodeFailure(Stage.MODEL,Reason.MODEL_INVALID_JSON);}
        if(root==null||!root.isObject())throw new DecodeFailure(Stage.MODEL,Reason.MODEL_SCHEMA_FAILURE);
        try{return normalize.apply(root);}catch(RuntimeException invalid){throw new DecodeFailure(Stage.ROW,Reason.MODEL_NORMALIZATION_FAILURE);}
    }
    private static final class DecodeFailure extends RuntimeException{
        private final Stage stage;private final Reason reason;
        DecodeFailure(Stage stage,Reason reason){super(reason.name());this.stage=stage;this.reason=reason;}
    }
    private void event(Stage stage,Reason reason,MapFirstTypes.Field field,int count){control.observer().minimalEvent(new Event(stage,reason,field),count);}
}
