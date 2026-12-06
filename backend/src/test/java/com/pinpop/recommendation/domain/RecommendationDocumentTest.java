package com.pinpop.recommendation.domain;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class RecommendationDocumentTest {
    final Instant now=Instant.parse("2026-10-23T00:00:00Z");
    RecommendationDocument doc(String description,List<String> keywords,String category,UUID observation) {
        var pin=new RecommendationDocument.SourcePermission("NAVER_PUBLIC_HTML","approved","a".repeat(64),now.plusSeconds(3600));
        return RecommendationDocument.compose(UUID.randomUUID(),RecommendationDocument.Origin.NAVER,UUID.randomUUID(),null,null,
                "한글 매장","서울 성동구",category,description,keywords,now,observation,
                new RecommendationDocument.Provenance("PARTIAL",UUID.randomUUID(),List.of(pin),now.plusSeconds(3600)));
    }
    @Test void normalizedKeywordsAndMetadataOnlyChangesReuseTheActualModelInputHash() {
        var a=doc("산책 후 쉬기 좋은 공간",List.of(" 조용함 ","커피","조용함"),null,UUID.randomUUID());
        var b=doc("산책 후 쉬기 좋은 공간",List.of("커피","조용함"),"OTHER",UUID.randomUUID());
        assertThat(a.text()).isEqualTo("title: 한글 매장 | text: OTHER 서울 성동구 / 산책 후 쉬기 좋은 공간 / 조용함, 커피");
        assertThat(a.inputHash()).isEqualTo(b.inputHash());
        assertThat(a.toString()).doesNotContain("한글","서울","공간");
        assertThat(RecommendationDocument.preferenceHash("전시와 산책")).hasSize(64);
        assertThat(RecommendationDocument.query("전시와 산책")).isEqualTo("task: search result | query: 전시와 산책");
    }
    @Test void basicOnlyIsRejectedAndTextIsCappedInCodePointsWithoutBreakingEmoji() {
        assertThatThrownBy(()->doc(" ",List.of(" "),"CAFE",UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class);
        var d=doc("풍경😀".repeat(1000),List.of(),"CAFE",UUID.randomUUID());
        assertThat(d.text().codePointCount(0,d.text().length())).isEqualTo(2000);
        assertThatCode(()->RecommendationDocument.required(d.text())).doesNotThrowAnyException();
    }
    @Test void vectorsRejectWrongShapeNonfiniteAndZeroAndKeepAnImmutableCopy() {
        assertThatThrownBy(()->new Vector768(new float[2])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new Vector768(new float[768])).isInstanceOf(IllegalArgumentException.class);
        float[] values=new float[768];values[0]=Float.NaN;
        assertThatThrownBy(()->new Vector768(values)).isInstanceOf(IllegalArgumentException.class);
        values[0]=1;var vector=new Vector768(values);values[0]=2;
        assertThat(vector.values().getFirst()).isEqualTo(1f);
        assertThat(Vector768.postgres(vector.postgres())).isEqualTo(vector);
    }
}
