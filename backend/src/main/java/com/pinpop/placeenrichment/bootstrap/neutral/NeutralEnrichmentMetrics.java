package com.pinpop.placeenrichment.bootstrap.neutral;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Set;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult;
import io.micrometer.core.instrument.*;
final class NeutralEnrichmentMetrics implements NeutralEnrichmentObserver {
    private final MeterRegistry registry;
    private final Tags POLICY;
    private static Tags tags(String parser){return Tags.of("profile","naver-direct-enrichment.v1","parser",parser,"images",com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.fromPin(parser).joint()?"naver-direct-images.v2":"naver-direct-images.v1");}
    NeutralEnrichmentMetrics(MeterRegistry registry){this(registry,"naver-public-html.v1");}
    private NeutralEnrichmentMetrics(MeterRegistry registry,String parser){this.registry=registry;this.POLICY=tags(parser);}
    @Override public NeutralEnrichmentObserver forParser(String pin){
        com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.fromPin(pin); return new NeutralEnrichmentMetrics(registry,pin);
    }
    private void count(String name,Tags tags,double value){registry.counter("pinpop.neutral.enrichment."+name,tags).increment(value);}
    public void call(Operation operation,NeutralEnrichmentCallAccess.Observation value,BigDecimal reserved){
        var tags=POLICY.and("operation",operation.name(),"outcome",value.outcome().name());count("reservations",tags,1);
        if(value.actualCallCount()!=null)count("actual.calls",tags,value.actualCallCount());else count("unknown.calls",tags,1);
        registry.timer("pinpop.neutral.enrichment.call.duration",tags).record(Duration.ofMillis(value.durationMillis()));
        if(value.outcome()==com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome.UNKNOWN)count("transfer.unknown",tags,1);
        else {count("http.gets",tags,value.physicalGets());count("wire.bytes",tags,value.wireBytes());count("decoded.bytes",tags,value.decodedBytes());}
        if(reserved!=null)count("reserved.usd",tags,reserved.doubleValue());
        // The admission reservation is a ceiling, never an actual-cost measurement.
        count("cost.unknown",tags,1);
        if(value.tavilyCredits()!=null)count("usage.tavily.credits",tags,value.tavilyCredits().doubleValue());
        if(value.promptTokens()!=null)count("usage.prompt.tokens",tags,value.promptTokens());
        if(value.outputTokens()!=null)count("usage.output.tokens",tags,value.outputTokens());
        if(value.totalTokens()!=null)count("usage.total.tokens",tags,value.totalTokens());
        if(value.thinkingTokens()!=null)count("usage.thinking.tokens",tags,value.thinkingTokens());
    }
    public void acquisition(NaverPlaceObservation.Layout layout,NaverPlaceObservation.ParseStatus status,NaverPlaceObservation.Failure failure,Set<Field> missing){
        var tags=POLICY.and("layout",layout.name(),"status",status.name(),"reason",failure.name());count("acquisitions",tags,1);
        for(var field:NaverPlaceObservation.FIELDS)count("field.coverage",tags.and("field",field.name(),"missing",Boolean.toString(missing.contains(field))),1);
    }
    public void selection(int returned,int accepted,int naver,int tavily,int excluded){
        count("selected.sources",POLICY.and("decision","ACCEPTED"),accepted);count("selected.sources",POLICY.and("decision","REJECTED"),Math.max(0,returned-accepted));
        count("image.candidates",POLICY.and("source","NAVER"),naver);count("image.candidates",POLICY.and("source","TAVILY"),tavily);count("image.metadata.excluded",POLICY,excluded);
    }
    public void imageExclusions(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.ImageExclusionReason,Integer> counts){
        counts.forEach((reason,value)->count("image.excluded.by_reason",POLICY.and("reason",reason.name()),value));
    }
    public void terminal(NeutralEnrichmentResult.Status status,NeutralEnrichmentResult.Reason reason){count("terminals",POLICY.and("status",status.name(),"reason",reason==null?"NONE":reason.name()),1);}
    public void sourceRelations(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.Relation,Integer> counts){counts.forEach((relation,value)->count("source.relations",POLICY.and("relation",relation.name()),value));}
    public void minimalInput(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Stage stage,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.InputVariant variant,int bytes){
        count("minimal.prepared.input.bytes",POLICY.and("stage",stage.name(),"variant",variant.name()),Math.max(0,Math.min(2200000,bytes)));
    }
    public void minimalEvent(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event event,int amount){
        count("minimal.events",POLICY.and("stage",event.stage().name(),"reason",event.reason().name(),"field",event.field()==null?"NONE":event.field().name()),Math.max(0,Math.min(2048,amount)));
    }
    public void jointRejections(java.util.Map<com.pinpop.placeenrichment.domain.mapfirst.NaverJointPracticalCompletion.Rejection,Integer> counts){counts.forEach((reason,value)->count("joint.rejections",POLICY.and("reason",reason.name()),value));}
}
