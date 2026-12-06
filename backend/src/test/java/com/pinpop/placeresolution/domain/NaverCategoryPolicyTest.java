package com.pinpop.placeresolution.domain;
import org.junit.jupiter.api.Test;
import java.text.Normalizer;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
class NaverCategoryPolicyTest {
    @Test void exactTokensPriorityAndSingleDecodeAreStable() {
        assertThat(NaverCategoryPolicy.project(" 음식점 &gt; 카페,디저트 ").libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.CAFE);
        assertThat(NaverCategoryPolicy.project("카페>팝업스토어").libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.POPUP);
        assertThat(NaverCategoryPolicy.project("관광>전시관,갤러리").libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.EXHIBITION);
        assertThat(NaverCategoryPolicy.project("음식점>이자카야").libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.FOOD);
        assertThat(NaverCategoryPolicy.project("카페용품").libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.OTHER);
        assertThat(NaverCategoryPolicy.project("음식점&amp;gt;한식").providerCategoryRaw()).isEqualTo("음식점&gt;한식");
    }
    @Test void MissingHostileAndOversizedCategoriesNeverBlockAPlace() {
        for(Object v:new Object[]{42,"", " ","카페\u0000","\ud800","가".repeat(342),"&#0;"}) {
            var p=NaverCategoryPolicy.project(v); assertThat(p.providerCategoryRaw()).isNull();
            assertThat(p.libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.OTHER);
        }
        assertThat(NaverCategoryPolicy.project(null).label()).isEqualTo("기타");
        assertThat(NaverCategoryPolicy.project("카페> ").label()).isEqualTo("카페");
    }

    @Test void numericEntityOverflowAndInvalidScalarsBecomeAbsentWithoutBlockingThePlace() {
        for(String raw:List.of("&#999999999999999999999999;","&#xFFFFFFFFFFFFFFFFFFFFFFFF;","&#1114112;","&#x110000;","&#55296;","&#xDFFF;")) {
            var p=NaverCategoryPolicy.project(raw);assertThat(p.providerCategoryRaw()).isNull();assertThat(p.libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.OTHER);assertThat(p.label()).isEqualTo("기타");
        }
        assertThat(NaverCategoryPolicy.project("카페>&#0000065;").providerCategoryRaw()).isEqualTo("카페>A");
        assertThat(NaverCategoryPolicy.project("카페>\u00a0디저트\uFEFF>\u2007").label()).isEqualTo("디저트");
    }

    @Test void sourceAddressRecognizesLodgingAndLeisureWithoutChangingLibraryCategories() {
        for (String label : List.of("호텔", "관광호텔", "비즈니스호텔")) {
            String raw = "관광시설>\u00a0" + label + "\u2007> ";
            assertThat(NaverCategoryPolicy.isSourceAddressCategory(Normalizer.normalize(raw, Normalizer.Form.NFD)))
                    .as(raw).isTrue();
            assertThat(NaverCategoryPolicy.project(raw).libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.OTHER);
            assertThat(NaverCategoryPolicy.project(raw).label()).isEqualTo(label);
        }
        for (String raw : List.of("숙박", "숙박>펜션", "숙박>게스트하우스", "스포츠,오락>볼링장", "여행,명소>전망대")) {
            assertThat(NaverCategoryPolicy.isSourceAddressAutoSaveCategory(raw)).as(raw).isTrue();
            assertThat(NaverCategoryPolicy.project(raw).libraryCategory()).isEqualTo(NaverCategoryPolicy.Category.OTHER);
        }
        assertThat(NaverCategoryPolicy.isSourceAddressAutoSaveCategory("문화,예술>갤러리")).isTrue();
        assertThat(NaverCategoryPolicy.isSourceAddressAutoSaveCategory("쇼핑,유통>팝업스토어")).isTrue();
        assertThat(NaverCategoryPolicy.isSourceAddressCategory("음식점>한식")).isTrue();
        assertThat(NaverCategoryPolicy.isSourceAddressAutoSaveCategory("음식점>한식")).isFalse();
        assertThat(NaverCategoryPolicy.isSourceAddressAutoSaveCategory("카페,디저트>카페")).isFalse();
        for (String raw : new String[]{null, "", " > ", "호텔>호텔용품", "숙박용품>호텔용품", "스포츠>오락", "여행,명소용품>여행지",
                "숙박&gt;호텔", "숙박>호텔\u0000", "가".repeat(342) + ">호텔",
                "A&".repeat(200) + ">관광호텔", "A&".repeat(200) + ">카페"}) {
            assertThat(NaverCategoryPolicy.isSourceAddressCategory(raw)).as("category=%s", raw).isFalse();
        }
    }

}
