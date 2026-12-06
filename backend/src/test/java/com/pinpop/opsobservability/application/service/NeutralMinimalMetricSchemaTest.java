package com.pinpop.opsobservability.application.service;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class NeutralMinimalMetricSchemaTest {
    private Map<String,String> policy(){return new HashMap<>(Map.of("profile","naver-direct-enrichment.v1","parser","naver-public-html.v4","images","naver-direct-images.v2"));}
    @Test void v4ExportsOnlyClosedStageReasonFieldAndInputVariant(){
        var tags=policy();tags.putAll(Map.of("stage","ROW","reason","INVALID_METADATA","field","PRICE"));
        assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).isTrue();
        tags.put("reason","private venue text");assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).isFalse();
        var bytes=policy();bytes.putAll(Map.of("stage","NAVER_MOBILE","variant","HTML_FALLBACK"));
        assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.prepared.input.bytes",bytes)).isTrue();
        bytes.put("sourceId","private-source");assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.prepared.input.bytes",bytes)).isFalse();
    }
    @Test void recoveryReasonsAreClosedAndCannotExposeRawValues(){
        for(var reason:List.of("FACTS_MISSING","FACTS_NULL","FACTS_INVALID_SHAPE","KEYWORD_RAW_COUNT","KEYWORD_NORMALIZED_COUNT","KEYWORD_ADOPTED_COUNT","KEYWORD_SOURCE_REJECTED","KEYWORD_RIGHTS_DENIED","KEYWORD_DUPLICATE","KEYWORD_CITATION_LIMIT","KEYWORD_DISPLACED","KEYWORD_NO_PRACTICAL")){
            var tags=policy();tags.put("parser","naver-public-html.v5");tags.putAll(Map.of("stage","ROW","reason",reason,"field","FEATURE_REVIEW"));
            assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).as(reason).isTrue();
            tags.put("keyword","private text");assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).isFalse();
        }
    }

    @Test void allDisplayReasonsAreRegisteredForClosedFieldsAndRejectExtraPayloadTags(){
        for(String reason:List.of("SUMMARY_ABSENT","SUMMARY_INVALID_SHAPE","SUMMARY_NO_ADOPTED_FACT","SUMMARY_SOURCE_REJECTED","DETAIL_INVALID_SHAPE","DETAIL_NORMALIZED_COUNT","DETAIL_ADOPTED_COUNT"))for(String field:List.of("MENU","PRICE","PARKING","BUSINESS_HOURS")){
            var tags=policy();tags.put("parser","naver-public-html.v5");tags.putAll(Map.of("stage","ROW","reason",reason,"field",field));
            assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).as(reason+"/"+field).isTrue();
            tags.put("value","PRIVATE_TEXT");assertThat(NeutralMetricSchema.accepts("pinpop.neutral.enrichment.minimal.events",tags)).isFalse();
        }
    }

}
