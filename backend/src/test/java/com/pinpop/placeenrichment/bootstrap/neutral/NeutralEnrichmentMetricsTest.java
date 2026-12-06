package com.pinpop.placeenrichment.bootstrap.neutral;

import java.util.Map;
import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.pinpop.placeenrichment.domain.mapfirst.ImageExclusionReason;
import static org.assertj.core.api.Assertions.*;

class NeutralEnrichmentMetricsTest {
    @Test void parserContextDoesNotRelabelOtherJobsAndReasonsContainOnlyClosedValues(){
        var registry=new SimpleMeterRegistry();
        try{
            var legacy=new NeutralEnrichmentMetrics(registry);
            var current=legacy.forParser("naver-public-html.v2");
            current.imageExclusions(Map.of(ImageExclusionReason.DESCRIPTION,2));
            legacy.imageExclusions(Map.of(ImageExclusionReason.DESCRIPTION,1));
            assertThat(registry.get("pinpop.neutral.enrichment.image.excluded.by_reason").tags("parser","naver-public-html.v2","reason","DESCRIPTION").counter().count()).isEqualTo(2);
            assertThat(registry.get("pinpop.neutral.enrichment.image.excluded.by_reason").tags("parser","naver-public-html.v1","reason","DESCRIPTION").counter().count()).isEqualTo(1);
            legacy.forParser("naver-public-html.v4").imageExclusions(Map.of(ImageExclusionReason.DESCRIPTION,3));
            assertThat(registry.get("pinpop.neutral.enrichment.image.excluded.by_reason").tags("parser","naver-public-html.v4","reason","DESCRIPTION").counter().count()).isEqualTo(3);
            legacy.forParser("naver-public-html.v5").imageExclusions(Map.of(ImageExclusionReason.DESCRIPTION,4));
            assertThat(registry.get("pinpop.neutral.enrichment.image.excluded.by_reason").tags("parser","naver-public-html.v5","reason","DESCRIPTION").counter().count()).isEqualTo(4);
            assertThatThrownBy(()->legacy.forParser("naver-public-html.v6")).isInstanceOf(IllegalArgumentException.class);
        }finally{registry.close();}
    }
    @Test void keywordStagesKeepZeroObservationsAndSafeObserverFailuresDoNotEscape(){
        var registry=new SimpleMeterRegistry();try{
            var observer=new NeutralEnrichmentMetrics(registry).forParser("naver-public-html.v5");
            var parsed=new com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Stage.ROW,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.KEYWORD_NORMALIZED_COUNT,com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.FEATURE_REVIEW);
            observer.minimalEvent(parsed,0);observer.minimalEvent(parsed,3);
            assertThat(registry.get("pinpop.neutral.enrichment.minimal.events").tags("parser","naver-public-html.v5","reason","KEYWORD_NORMALIZED_COUNT","field","FEATURE_REVIEW").counter().count()).isEqualTo(3);
            var broken=new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentObserver(){public void minimalEvent(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event event,int count){throw new IllegalStateException("synthetic observer failure");}};
            assertThatCode(()->com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentObserver.safe(broken).minimalEvent(parsed,3)).doesNotThrowAnyException();
        }finally{registry.close();}
    }

    @Test void displayDiagnosticsExportFieldCountsIncludingZeroWithoutTextOrSourceTags(){
        var registry=new SimpleMeterRegistry();try{
            var observer=new NeutralEnrichmentMetrics(registry).forParser("naver-public-html.v5");
            for(var reason:java.util.List.of(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.SUMMARY_ABSENT,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.SUMMARY_INVALID_SHAPE,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.SUMMARY_NO_ADOPTED_FACT,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.SUMMARY_SOURCE_REJECTED,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.DETAIL_INVALID_SHAPE,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.DETAIL_NORMALIZED_COUNT,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.DETAIL_ADOPTED_COUNT)){
                var event=new com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Stage.ROW,reason,com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PRICE);
                observer.minimalEvent(event,0);var counter=registry.get("pinpop.neutral.enrichment.minimal.events").tags("reason",reason.name(),"field","PRICE").counter();assertThat(counter.count()).isZero();
                observer.minimalEvent(event,3);assertThat(counter.count()).isEqualTo(3);
                assertThat(counter.getId().getTags()).extracting(io.micrometer.core.instrument.Tag::getKey).containsExactlyInAnyOrder("profile","parser","images","stage","reason","field");
                var broken=new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentObserver(){public void minimalEvent(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event e,int n){throw new IllegalStateException("synthetic failure");}};
                assertThatCode(()->com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentObserver.safe(broken).minimalEvent(event,3)).doesNotThrowAnyException();
            }
        }finally{registry.close();}
    }

}
