package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PaidPilotGeminiBillingTest {
    private static String response(String counts) {
        return "{\"modelVersion\":\"gemini-3.5-flash-lite\",\"usageMetadata\":{" + counts + "}}";
    }
    private static Long charge(String body) { return PaidPilotGeminiBilling.charge(200, body.getBytes(StandardCharsets.UTF_8)); }
    private static final String COUNTS = "\"promptTokenCount\":100,\"candidatesTokenCount\":100,\"thoughtsTokenCount\":3,\"totalTokenCount\":203";

    @Test void includesThinkingAndCachedInputWithConservativeIntegerRounding() {
        assertThat(charge(response(COUNTS))).isEqualTo(288L);
        assertThat(charge(response(COUNTS + ",\"cachedContentTokenCount\":80,\"serviceTier\":\"standard\""))).isEqualTo(266L);
        assertThat(charge(response("\"promptTokenCount\":100,\"candidatesTokenCount\":100,\"totalTokenCount\":200"))).isEqualTo(280L);
    }

    @Test void missingInconsistentOrUnpricedUsageNeverBecomesFree() {
        for (String counts : new String[] { "", COUNTS.replace("203", "202"), COUNTS.replace("100", "-1"),
                COUNTS + ",\"cachedContentTokenCount\":101", COUNTS + ",\"cachedContentTokenCount\":null",
                COUNTS + ",\"thoughtsTokenCount\":3", COUNTS + ",\"toolUsePromptTokenCount\":1",
                COUNTS + ",\"serviceTier\":\"priority\"", COUNTS + ",\"serviceTier\":\"flex\"",
                COUNTS + ",\"newBillableTokenCount\":2", COUNTS.replace("100", "1.2"),
                COUNTS.replace("100", "\"100\""), COUNTS.replace("100", "9223372036854775808") })
            assertThat(charge(response(counts))).as(counts).isNull();
        assertThat(charge(response(COUNTS).replace("gemini-3.5-flash-lite", "another-model"))).isNull();
        assertThat(charge(response(COUNTS) + " {}")).isNull();
        assertThat(charge("{}")).isNull();
    }

    @Test void validatesOptionalTextModalityAndDocumentedZeroCostErrorsOnly() {
        assertThat(charge(response(COUNTS + ",\"promptTokensDetails\":[{\"modality\":\"TEXT\",\"tokenCount\":100}]"))).isEqualTo(288L);
        assertThat(charge(response(COUNTS + ",\"promptTokensDetails\":[{\"modality\":\"AUDIO\",\"tokenCount\":100}]"))).isNull();
        assertThat(charge(response(COUNTS + ",\"promptTokensDetails\":[]"))).isNull();
        for (int status : new int[] {400, 500}) assertThat(PaidPilotGeminiBilling.charge(status, new byte[0])).isZero();
        for (int status : new int[] {201, 302, 401, 429, 503}) assertThat(PaidPilotGeminiBilling.charge(status, new byte[0])).isNull();
    }

    @Test void finiteWorstCaseIsReservationOnlyAndMalformedSuccessfulResponseIsUnknown() {
        assertThat(charge(response("\"promptTokenCount\":1048576,\"candidatesTokenCount\":8192,\"totalTokenCount\":1056768"))).isEqualTo(335053L);
        assertThat(charge(response("\"promptTokenCount\":1048577,\"candidatesTokenCount\":8192,\"totalTokenCount\":1056769"))).isNull();
        assertThat(charge(response("\"promptTokenCount\":1,\"candidatesTokenCount\":8192,\"thoughtsTokenCount\":1,\"totalTokenCount\":8194"))).isNull();
        assertThat(charge(response(COUNTS).replace("{\"modelVersion", "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"},\"modelVersion"))).isNull();
    }
}
