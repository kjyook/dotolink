package com.pinpop.extractionjob.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class TraceparentTest {
    @Test void acceptsOnlyBoundedCanonicalInternalVersion00() {
        java.util.List<java.util.function.Function<String,String>> boundaries = java.util.List.of(
                ExtractionJobTraceContext::normalize,
                com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext::normalize,
                com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext::normalize,
                com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext::normalize);
        for (var normalize : boundaries) {
        String value = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        assertThat(normalize.apply(value)).isEqualTo(value);
        for (String invalid : java.util.List.of("", " "+value, value+"-extra", value.toUpperCase(),
                value.replaceFirst("00-", "01-"), value.replace("0123456789abcdef0123456789abcdef", "00000000000000000000000000000000"),
                value.substring(0,36)+"0000000000000000-01", "private sentinel"))
            assertThat(normalize.apply(invalid)).isNull();
        assertThat(normalize.apply(null)).isNull();
        }
    }
}
