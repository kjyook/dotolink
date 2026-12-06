package com.pinpop.savedplacecard.application.service.neutral;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SharedPlaceLabelsTest {
    @Test void regionIsTheFirstTwoAdministrativeUnitsOnly() {
        assertThat(SharedPlaceLabels.region("서울특별시 마포구 양화로 1", null)).isEqualTo("서울 마포구");
        assertThat(SharedPlaceLabels.region(null, "경기도 성남시 분당구 정자동 1")).isEqualTo("경기 성남시");
        assertThat(SharedPlaceLabels.region("세종특별자치시 한누리대로 2130", null)).isEqualTo("세종");
        assertThat(SharedPlaceLabels.region("알 수 없는 주소", null)).isNull();
        assertThat(SharedPlaceLabels.region("서울특별시 마포구 양화로 1", "부산광역시 해운대구 우동 1")).isNull();
    }

    @Test void categoryUsesTheLastProviderSegmentElseTheLibraryLabel() {
        assertThat(SharedPlaceLabels.category("카페,디저트>카페", "CAFE")).isEqualTo("카페");
        assertThat(SharedPlaceLabels.category("음식점 > 한식 > 국밥", "FOOD")).isEqualTo("국밥");
        assertThat(SharedPlaceLabels.category(" > ", "FOOD")).isEqualTo("맛집");
        assertThat(SharedPlaceLabels.category(null, "EXHIBITION")).isEqualTo("전시");
        assertThat(SharedPlaceLabels.category(null, null)).isEqualTo("기타");
    }

    @Test void attachableCursorRoundTripsAndRejectsMalformedValues() {
        var card = UUID.randomUUID();
        var at = Instant.parse("2026-11-19T00:00:00.000001Z");
        assertThat(SharedPlaceCursor.decode(SharedPlaceCursor.encode(at, card))).isEqualTo(new SharedPlaceCursor.Position(at, card));
        assertThat(SharedPlaceCursor.decode(null)).isNull();
        assertThatThrownBy(() -> SharedPlaceCursor.decode("x")).isInstanceOf(SharedPlaceUseCase.Rejected.class);
    }
}
