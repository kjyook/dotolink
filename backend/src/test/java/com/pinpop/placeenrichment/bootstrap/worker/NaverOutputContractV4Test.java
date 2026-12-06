package com.pinpop.placeenrichment.bootstrap.worker;

import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.*;
import static com.pinpop.placeenrichment.bootstrap.worker.NaverMinimalModelAdapterTest.JSON;
import static org.assertj.core.api.Assertions.*;

class NaverOutputContractV4Test {
    @Test void canonicalGenerationHasTypedRowsAndRequiredFactsWithoutDemandingUnknownInformation() {
        String schema=MapFirstModelAdapter.resource("place-enrichment/naver-written-review-keywords-v4/output-schema-v4.json");
        var validator=new NetworkntModelOutputSchemaValidator();assertThat(validator.isEnforceable(schema)).isTrue();
        var root=JSON.createObjectNode();root.put("applicability","UNKNOWN");root.putArray("sources");root.putArray("facts");
        root.putObject("fieldSummaries");root.putObject("practicalDetails");root.putArray("introductionObservations");root.putArray("photos");
        assertThat(validator.validate(schema,root.toString()).name()).isEqualTo("CONFORMS");
        root.withObject("practicalDetails").putArray("PRICE").add("메뉴 6.0");
        assertThat(validator.validate(schema,root.toString()).name()).isEqualTo("SCHEMA_MISMATCH");
        root.withObject("practicalDetails").putArray("PRICE").addObject().put("menuName","메뉴").put("priceText","6.0").putArray("sourceIds").add("naver-search");
        root.withArray("facts").addObject().put("field","FEATURE_REVIEW").put("value","조용한 평일").putArray("sourceIds").add("naver-search");
        root.withObject("fieldSummaries").putObject("PRICE").put("text","메뉴 6.0").putArray("sourceIds").add("naver-search");
        assertThat(validator.validate(schema,root.toString()).name()).isEqualTo("CONFORMS");
        root.remove("facts");assertThat(validator.validate(schema,root.toString()).name()).isEqualTo("SCHEMA_MISMATCH");
    }
    @Test void missingFactsAndBadDetailRowsKeepIndependentSummaryButNeverInferSources() {
        var root=JSON.createObjectNode();root.putObject("practicalDetails").putArray("PRICE").add("메뉴 6.0");
        var summaries=root.putObject("fieldSummaries");summaries.putObject("PRICE").put("text","메뉴 6.0").putArray("sourceIds").add("naver-search");
        summaries.put("PARKING","주차 안내");
        summaries.putObject("MENU").put("text","메뉴").putArray("sourceIds").add("naver-search").add("review-id");
        var result=new NaverMinimalOutputNormalizer(Set.of("naver-search"),NaverPlaceObservation.FIELDS,true,false,true).readWithSummaries(root);
        assertThat(result.facts()).isEmpty();assertThat(result.fieldSummaries()).containsOnlyKeys(Field.PRICE);
        assertThat(result.summarySourceIds().get(Field.PRICE)).containsExactly("naver-search");
        assertThat(result.diagnostics()).containsEntry(new Event(Stage.ROW,Reason.FACTS_MISSING,null),1)
            .containsEntry(new Event(Stage.ROW,Reason.DETAIL_NORMALIZED_COUNT,Field.PRICE),0)
            .containsEntry(new Event(Stage.ROW,Reason.SUMMARY_SOURCE_REJECTED,Field.MENU),1);
    }
    @Test void contradictorySourceDecisionsArePreservedForPhotoAuthorization() {
        var root = JSON.createObjectNode();
        var sources = root.putArray("sources");
        sources.addObject().put("sourceId", "naver-search").put("relation", "TARGET").put("observedId", "101");
        sources.addObject().put("sourceId", "naver-search").put("relation", "UNKNOWN").put("observedId", "109");
        sources.addObject().put("sourceId", "naver-mobile").put("relation", "TARGET").put("observedId", "101");
        var result = new NaverMinimalOutputNormalizer(Set.of("naver-search", "naver-mobile"),
            NaverPlaceObservation.FIELDS, true, false, true).readWithSummaries(root);
        assertThat(result.sources()).hasSize(2);
        assertThat(result.disputedPhotoSources()).containsExactly("naver-search");
    }

}
