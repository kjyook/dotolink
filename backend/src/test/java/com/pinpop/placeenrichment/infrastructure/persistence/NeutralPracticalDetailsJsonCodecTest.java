package com.pinpop.placeenrichment.infrastructure.persistence;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.NeutralPracticalDetails;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class NeutralPracticalDetailsJsonCodecTest {
    @Test void optionalRoundTripPreservesFourthPriceAndFlexibleHoursParkingWithoutSemanticParsing(){
        var original=NeutralReviewMenuV40IntegrationTest.graph(Instant.parse("2026-10-24T00:00:00Z"));
        var result=NeutralPracticalDetailsJsonCodec.read(original.withPracticalDetails(NeutralPracticalDetails.empty()),NeutralPracticalDetailsJsonCodec.write(original));
        assertThat(result).isEqualTo(original);assertThat(result.practicalDetails().fields().get(Field.PRICE)).hasSize(4);
        assertThat(result.facts()).anySatisfy(f->assertThat(f.value()).isEqualTo("추가 옵션 별도"));
    }
    @Test void invalidAndDuplicateMenuRowsDoNotConsumeTheThreeValidProjectionSlots(){
        var original=NeutralReviewMenuV40IntegrationTest.graph(Instant.parse("2026-10-24T00:00:00Z"));var json=JsonMapper.builder().build();
        var root=(ObjectNode)json.readTree(NeutralPracticalDetailsJsonCodec.write(original));
        var menu=(tools.jackson.databind.node.ArrayNode)root.required("MENU");menu.insert(0,menu.get(0).deepCopy());
        menu.insert(0,json.createObjectNode().put("factId",original.fields().get(Field.PRICE).factIds().getFirst().toString()).put("menuName","다른 필드"));
        menu.insert(0,json.createObjectNode().put("factId",UUID.randomUUID().toString()).put("menuName","없는 참조"));
        var result=NeutralPracticalDetailsJsonCodec.read(original.withPracticalDetails(NeutralPracticalDetails.empty()),root.toString());
        assertThat(result.practicalDetails()).isEqualTo(original.practicalDetails());
        assertThat(result.practicalDetails().fields().get(Field.MENU)).hasSize(3);
        assertThat(result.facts()).isEqualTo(original.facts());assertThat(result.fieldSummaries()).isEqualTo(original.fieldSummaries());
    }
    @Test void malformedRowAndWrongFieldReferenceOnlyLoseTheirOwnProjection(){
        var original=NeutralReviewMenuV40IntegrationTest.graph(Instant.parse("2026-10-24T00:00:00Z"));var json=JsonMapper.builder().build();
        var root=(ObjectNode)json.readTree(NeutralPracticalDetailsJsonCodec.write(original));var price=(tools.jackson.databind.node.ArrayNode)root.required("PRICE");
        price.insert(0,7);price.addObject().put("factId",original.fields().get(Field.MENU).factIds().get(0).toString()).put("menuName","다른 필드 참조").put("priceText","시가");
        price.addObject().put("factId",UUID.randomUUID().toString()).put("menuName","없는 참조").put("priceText","변동");
        var result=NeutralPracticalDetailsJsonCodec.read(original.withPracticalDetails(NeutralPracticalDetails.empty()),root.toString());
        assertThat(result.practicalDetails()).isEqualTo(original.practicalDetails());assertThat(result.facts()).isEqualTo(original.facts());assertThat(result.fieldSummaries()).isEqualTo(original.fieldSummaries());
        for(String bad:List.of("[]","{","null"))assertThat(NeutralPracticalDetailsJsonCodec.read(original,bad)).isEqualTo(original);
    }
}
