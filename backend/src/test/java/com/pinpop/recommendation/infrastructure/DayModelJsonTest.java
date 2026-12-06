package com.pinpop.recommendation.infrastructure;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DayModelJsonTest {
    final DayModelJson codec=new DayModelJson();
    @Test void onlyStructuredIntentAndTemporarySelectionAreAccepted(){
        var interpretation=codec.interpretation("{\"kind\":\"PLACE\",\"region\":\"성수\",\"startTime\":null,\"endTime\":null,\"requiredPlaces\":[],\"roles\":[{\"name\":\"서점\",\"searchQuery\":\"책방\",\"category\":\"OTHER\"}]}");assertThat(interpretation.roles()).hasSize(1);
        String selection="{\"selections\":[{\"candidateId\":\"p1\",\"reason\":\"책방에서 쉬기 좋아요\",\"arrivalTime\":\"10:00\",\"stayMinutes\":60}]}";
        assertThat(codec.selections(selection)).hasSize(1);
        for(String invalid:new String[]{selection.replace("60","1.5"),selection.replace("10:00","24:00"),selection.replace("\"reason\":","\"name\":\"모델이 만든 장소\",\"reason\":"),selection+"{}"})assertThatThrownBy(()->codec.selections(invalid)).isInstanceOf(RuntimeException.class);
    }
}
