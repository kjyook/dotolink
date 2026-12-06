package com.pinpop.savedplacecard.domain.neutral;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.Normalizer;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArchiveVenueFilterTest {
    @Test void usesExactHotelLeafAndKeepsBlankSegmentsOutOfTheHierarchy() {
        String decomposed = Normalizer.normalize("비즈니스호텔", Normalizer.Form.NFD);
        for (String category : List.of("호텔", "숙박 > 관광호텔", "숙박 >\u00a0" + decomposed + "\u3000 >")) {
            assertThat(ArchiveVenueFilter.HOTEL.matches(category)).isTrue();
            assertThat(ArchiveVenueFilter.LEISURE.matches(category)).isFalse();
        }
        for (String category : List.of("호텔용품", "숙박>모텔", "숙박>펜션", "숙박", "숙박>호텔>부대시설", "호텔,리조트")) {
            assertThat(ArchiveVenueFilter.HOTEL.matches(category)).isFalse();
        }
    }

    @Test void usesWholeLeisureHierarchyTokensAndExcludesMixedMembership() {
        assertThat(ArchiveVenueFilter.LEISURE.matches("여행,명소>전망대")).isTrue();
        assertThat(ArchiveVenueFilter.LEISURE.matches("기타 > 스포츠,오락 > 당구장")).isTrue();
        for (String category : List.of("스포츠>오락", "스포츠,오락용품>장비", "국내여행,명소", "여행,명소>호텔", "  > ")) {
            assertThat(ArchiveVenueFilter.LEISURE.matches(category)).isFalse();
            assertThat(ArchiveVenueFilter.HOTEL.matches(category)).isFalse();
        }
        assertThat(ArchiveVenueFilter.LEISURE.matches(null)).isFalse();
        assertThat(ArchiveVenueFilter.HOTEL.matches(null)).isFalse();
    }
}
