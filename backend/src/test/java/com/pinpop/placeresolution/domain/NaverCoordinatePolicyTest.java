package com.pinpop.placeresolution.domain;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class NaverCoordinatePolicyTest {
    @Test void officialLocalRepresentationsAreTheSamePointWithoutRounding() {
        var degrees = NaverCoordinatePolicy.local("126.9873882", "37.5666103");
        var integers = NaverCoordinatePolicy.local("1269873882", "375666103");
        assertThat(integers.pair()).isEqualTo(degrees.pair());
        assertThat(integers.encoding()).isEqualTo(NaverCoordinatePolicy.Encoding.SCALED_1E7_COMPAT);
        assertThat(degrees.pair().longitudeText()).isEqualTo("126.9873882");
        assertThat(degrees.pair().latitudeText()).isEqualTo("37.5666103");
    }
    @Test void geocodeAndSerpNeverUseIntegerCompatibility() {
        assertThat(NaverCoordinatePolicy.decimalDegrees("127.1054328", "37.3595963").pair().latitudeText()).isEqualTo("37.3595963");
        assertThat(NaverCoordinatePolicy.decimalDegrees("1269873882", "375666103").pair()).isNull();
        assertThat(NaverCoordinatePolicy.local("1269873882", "37.5666103").pair()).isNull();
        assertThat(NaverCoordinatePolicy.local("37.5666103", "126.9873882").pair()).isNull();
    }
    @Test void precisionTrimsOnlyZeroesAndKeepsThePairUnavailableOnAnyInvalidAxis() {
        assertThat(NaverCoordinatePolicy.local("  +126.987388200000000000 ", "37.5666103000").pair().longitudeText()).isEqualTo("126.9873882");
        assertThat(NaverCoordinatePolicy.local("126.987388200000001", "37.566610300000001").pair()).isNotNull();
        for (Object invalid : new Object[]{"126.9873882000000001", "1.269873882e2", "NaN", "Infinity", true, 126.9873882,
                "126x", "0".repeat(65), ".126", "126."}) {
            var result = NaverCoordinatePolicy.local(invalid, "37.5666103");
            assertThat(result.pair()).isNull();
            assertThat(result.encoding()).isNull();
        }
        assertThat(NaverCoordinatePolicy.local(null, "37.5666103").outcome()).isEqualTo(NaverCoordinatePolicy.Outcome.COORDINATE_MISSING);
    }
}
