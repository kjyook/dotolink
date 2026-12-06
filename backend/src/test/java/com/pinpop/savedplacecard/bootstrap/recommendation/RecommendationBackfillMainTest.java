package com.pinpop.savedplacecard.bootstrap.recommendation;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class RecommendationBackfillMainTest {
    @Test void approvedOptionsHaveDefaultTwentyAndForwardLimitAndAfter(){
        assertThat(RecommendationBackfillMain.Options.parse(new String[0])).isEqualTo(new RecommendationBackfillMain.Options(20,null));
        String cursor="p:11111111-1111-4111-8111-111111111111";
        assertThat(RecommendationBackfillMain.Options.parse(new String[]{"--limit","1","--after",cursor})).isEqualTo(new RecommendationBackfillMain.Options(1,cursor));
        assertThat(RecommendationBackfillMain.Options.parse(new String[]{"--after",cursor,"--limit","20"})).isEqualTo(new RecommendationBackfillMain.Options(20,cursor));
    }
    @Test void invalidOptionsFailBeforeApplicationStarts(){
        for(String[] args:new String[][]{{"--limit","0"},{"--limit","21"},{"--limit","x"},{"--limit"},{"--limit","1","--limit","2"},{"--after","bad"},{"--unknown","value"},{"--after","p:","--after","p:"}})
            assertThatThrownBy(()->RecommendationBackfillMain.Options.parse(args)).isInstanceOf(IllegalArgumentException.class);
    }
}
