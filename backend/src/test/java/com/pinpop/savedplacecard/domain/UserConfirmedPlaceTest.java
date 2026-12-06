package com.pinpop.savedplacecard.domain;

import static org.assertj.core.api.Assertions.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UserConfirmedPlaceTest {
    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000210");
    @Test void normalizesPersonalTextWithoutPromotingItToProviderData() {
        var place = place("\u00a0느린꿈\uFEFF", "대구 남구", "\u00a0첫 줄\n둘째 줄 \n");
        assertThat(place.name()).isEqualTo("느린꿈");
        assertThat(place.note()).isEqualTo("첫 줄\n둘째 줄");
        assertThat(place("장소", "주소", "\n \u00a0").note()).isNull();
        assertThat(place.toString()).doesNotContain("느린꿈", "대구", "첫 줄");
    }
    @Test void admitsExactUtf8BoundsAndRejectsControlsAndBrokenScalarsBeforeTrim() {
        assertThat(place("가".repeat(341) + "a", "나".repeat(341) + "b", "가".repeat(1365) + "a")).isNotNull();
        assertThatIllegalArgumentException().isThrownBy(() -> place("가".repeat(341) + "aa", "주소", null));
        assertThatIllegalArgumentException().isThrownBy(() -> place("장소", "주소", "가".repeat(1365) + "aa"));
        for (String bad : List.of("\ud800", "\udc00", "\u0000이름", "이름\t", "이름\n", "\u0085")) {
            assertThatIllegalArgumentException().isThrownBy(() -> place(bad, "주소", null));
            assertThatIllegalArgumentException().isThrownBy(() -> place("장소", bad, null));
        }
        for (String bad : List.of("메모\r\n", "\t", "\ud800", "\u0000"))
            assertThatIllegalArgumentException().isThrownBy(() -> place("장소", "주소", bad));
    }
    @Test void preservesFixedPrecisionAndRejectsOutOfRangeAndNegativeZero() {
        for (String good : List.of("180.000000000000000", "-180.000000000000000", "0.000000000000000"))
            assertThatCode(() -> UserConfirmedPlace.coordinate(good, 180)).doesNotThrowAnyException();
        for (String bad : List.of("180.000000000000001", "-180.000000000000001", "-0.000000000000000", "01.000000000000000", "1e1", "NaN", "+1.000000000000000"))
            assertThatIllegalArgumentException().isThrownBy(() -> UserConfirmedPlace.coordinate(bad, 180));
        assertThatIllegalArgumentException().isThrownBy(() -> UserConfirmedPlace.coordinate("90.000000000000001", 90));
    }
    private static UserConfirmedPlace place(String name, String address, String note) {
        return new UserConfirmedPlace(ID, name, address, "128.000000000000000", "35.000000000000000", note);
    }
}
