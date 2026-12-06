package com.pinpop.extraction.infrastructure.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ApifyDiagnosticProjectionTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static ApifyDiagnosticProjection.Projection project(String json) {
        return ApifyDiagnosticProjection.project(JSON.readTree(json), List.of());
    }

    @Test void preservesUnknownCodesAndIndependentFieldsWithoutRetainingRawNodes() {
        var projected = project("""
                {"error":"future_error_42","errorDescription":"temporary upstream failure",
                "requestErrorMessages":["fetch failed","",null,17,{"secret":"discard"},"valid last"]}
                """);
        assertThat(projected.error.value()).isEqualTo("future_error_42");
        assertThat(projected.error.state()).isEqualTo(ApifyDiagnosticProjection.State.PRESERVED);
        assertThat(projected.description.value()).isEqualTo("temporary upstream failure");
        assertThat(projected.messages.state()).isEqualTo(ApifyDiagnosticProjection.State.PARTIAL);
        assertThat(projected.messages.originalCount()).isEqualTo(6);
        assertThat(projected.messages.omittedCount()).isEqualTo(3);
        assertThat(projected.messages.items()).extracting(ApifyDiagnosticProjection.Item::ordinal).containsExactly(0,1,2,3,4,5);
        assertThat(projected.messages.items().get(1).field().state()).isEqualTo(ApifyDiagnosticProjection.State.EMPTY);
        assertThat(projected.messages.items().get(2).field().state()).isEqualTo(ApifyDiagnosticProjection.State.INVALID_TYPE);
        assertThat(projected.messages.items().get(5).field().value()).isEqualTo("valid last");
        assertThat(projected.toString() + projected.error + projected.description + projected.messages)
                .doesNotContain("future_error_42", "temporary", "fetch", "valid last");
    }

    @Test void distinguishesAbsentNullEmptyAndInvalidShapeAndProducesNoAllNullEvent() {
        assertThat(project("{}")).isNull();
        assertThat(project("{\"error\":null,\"errorDescription\":null,\"requestErrorMessages\":null}")).isNull();
        var absent = project("{\"error\":\"\"}");
        assertThat(absent.error.state()).isEqualTo(ApifyDiagnosticProjection.State.EMPTY);
        assertThat(absent.description.state()).isEqualTo(ApifyDiagnosticProjection.State.ABSENT);
        assertThat(absent.messages.state()).isEqualTo(ApifyDiagnosticProjection.State.ABSENT);
        var empty = project("{\"error\":null,\"errorDescription\":\"\",\"requestErrorMessages\":[]}");
        assertThat(empty.error.state()).isEqualTo(ApifyDiagnosticProjection.State.NULL);
        assertThat(empty.description.value()).isEmpty();
        assertThat(empty.messages.state()).isEqualTo(ApifyDiagnosticProjection.State.EMPTY);
        assertThat(empty.messages.originalCount()).isZero();
        var malformed = project("{\"error\":{},\"errorDescription\":false,\"requestErrorMessages\":{\"body\":\"discard\"}}");
        assertThat(malformed.error.state()).isEqualTo(ApifyDiagnosticProjection.State.INVALID_TYPE);
        assertThat(malformed.description.state()).isEqualTo(ApifyDiagnosticProjection.State.INVALID_TYPE);
        assertThat(malformed.messages.state()).isEqualTo(ApifyDiagnosticProjection.State.INVALID_TYPE);
        assertThat(malformed.messages.originalCount()).isNull();
    }

    @Test void enforcesUtf8ScalarAndFieldLimitsWithoutPrefixTruncation() {
        var root = JSON.createObjectNode();
        root.put("error", "x".repeat(64)); root.put("errorDescription", "문".repeat(1365) + " ");
        var valid = ApifyDiagnosticProjection.project(root, List.of());
        assertThat(valid.error.state()).isNotEqualTo(ApifyDiagnosticProjection.State.LIMIT_EXCEEDED);
        assertThat(valid.description.value()).isEqualTo("문".repeat(1365) + " ");
        root.put("error", "x".repeat(65)); root.put("errorDescription", "문".repeat(1365) + "  ");
        var oversized = ApifyDiagnosticProjection.project(root, List.of());
        assertThat(oversized.error.state()).isEqualTo(ApifyDiagnosticProjection.State.LIMIT_EXCEEDED);
        assertThat(oversized.description.state()).isEqualTo(ApifyDiagnosticProjection.State.LIMIT_EXCEEDED);
        assertThat(oversized.description.value()).isNull();
        for (String invalid : List.of("\uD800", "\uDC00", "x".repeat(4097) + "\uD800")) {
            root.put("errorDescription", invalid);
            assertThat(ApifyDiagnosticProjection.project(root, List.of()).description.state())
                    .isEqualTo(ApifyDiagnosticProjection.State.INVALID_UNICODE);
        }
        root.put("errorDescription", "😀".repeat(1024));
        assertThat(ApifyDiagnosticProjection.project(root, List.of()).description.value()).hasSize(2048);
        root.put("errorDescription", "😀".repeat(1024) + "x");
        assertThat(ApifyDiagnosticProjection.project(root, List.of()).description.state()).isEqualTo(ApifyDiagnosticProjection.State.LIMIT_EXCEEDED);
    }

    @Test void redactionFailureDropsOnlyTheAffectedFieldWithoutRawFallback() {
        var projected = ApifyDiagnosticProjection.project(JSON.readTree("{\"error\":\"not_found\",\"errorDescription\":\"throw forbidden secret\",\"requestErrorMessages\":[\"good\"]}"), List.of(),
                (value, known) -> { if (value.startsWith("throw")) throw new IllegalStateException("forbidden secret"); return value; });
        assertThat(projected.description.state()).isEqualTo(ApifyDiagnosticProjection.State.REDACTION_FAILED);
        assertThat(projected.description.value()).isNull();
        assertThat(projected.error.value()).isEqualTo("not_found");
        assertThat(projected.messages.items().getFirst().field().value()).isEqualTo("good");
    }

    @Test void countsEightSlotsTailAndOversizeIndependentlyAndRechecksMaskedLength() {
        var root = JSON.createObjectNode().put("error", "not_found");
        var messages = root.putArray("requestErrorMessages");
        messages.add("문".repeat(682) + "  ").add("문".repeat(683)).add("\uD800").addNull()
                .add("good four").add("good five").add("good six").add("good seven").add("tail");
        var projected = ApifyDiagnosticProjection.project(root, List.of());
        assertThat(projected.messages.originalCount()).isEqualTo(9);
        assertThat(projected.messages.omittedCount()).isEqualTo(4);
        assertThat(projected.messages.items()).hasSize(8);
        assertThat(projected.messages.items().get(0).field().state()).isEqualTo(ApifyDiagnosticProjection.State.PRESERVED);
        assertThat(projected.messages.items().get(1).field().value()).isNull();
        assertThat(projected.messages.items().get(2).field().state()).isEqualTo(ApifyDiagnosticProjection.State.INVALID_UNICODE);
        root.put("errorDescription", "v ".repeat(2048));
        var expanded = ApifyDiagnosticProjection.project(root, List.of("v"));
        assertThat(expanded.description.state()).isEqualTo(ApifyDiagnosticProjection.State.LIMIT_EXCEEDED);
        assertThat(expanded.description.value()).isNull();
    }

    @Test void masksKnownRequestValuesAndHostilePatternsAndKeepsSafeExplanation() {
        List<String> known = List.of("Q_SENTINEL_URL", "Q_SHORTCODE", "Q_REQUEST_ID", "Q_RUN_ID", "Q_DATASET_ID",
                "Q_STORE_ID", "Q_QUEUE_ID", "Q_CREDENTIAL", "Q_CAPTION");
        String marker = "-".repeat(5);
        String pem = marker + "BEGIN " + String.join(" ", "PRIVATE", "KEY") + marker + "abc"
                + marker + "END " + String.join(" ", "PRIVATE", "KEY") + marker;
        String hostile = String.join(" ", known) + " https://user:pass@example.test/a?token=bad www.example.test/a "
                + "person@example.test @handle +82-10-1234-5678 192.168.1.1 2001:db8::1 /example/home/private "
                + "C:\\private\\synthetic Authorization: Bearer sensitive_value token=secret123 "
                + "password='secret content' proof=opaque123 \"token\":\"json_sensitive\" cookie=session123; tail_cookie=private_cookie\n sk-sensitiveKey eyJabc.def.ghi "
                + pem + " " + "A".repeat(60) + "\n\u202e remains useful";
        var node = JSON.createObjectNode().put("error", "future_error_42").put("errorDescription", hostile);
        node.putArray("requestErrorMessages").add(hostile);
        var projected = ApifyDiagnosticProjection.project(node, known);
        assertThat(projected.description.state()).isEqualTo(ApifyDiagnosticProjection.State.REDACTED);
        assertThat(projected.messages.state()).isEqualTo(ApifyDiagnosticProjection.State.REDACTED);
        assertThat(projected.description.value()).contains("remains useful", "[REDACTED]")
                .doesNotContain(known.toArray(String[]::new)).doesNotContain("example.test", "@handle", "1234", "192.168", "db8", "Users", "synthetic", "sensitive_value", "session123", "secret123", "secret content", "opaque123", "json_sensitive", "private_cookie", "sensitiveKey", "eyJ", "PRIVATE KEY", "A".repeat(60), "\n", "\u202e");
        for (String unsafe : List.of("Q_REQUEST_ID", "restricted_page ", "https_bad", "sk-sensitiveKey", "person@example.test")) {
            node.put("error", unsafe);
            var field = ApifyDiagnosticProjection.project(node, known).error;
            if (!unsafe.equals("https_bad")) {
                assertThat(field.state()).isEqualTo(ApifyDiagnosticProjection.State.UNSAFE_CODE);
                assertThat(field.value()).isNull();
            }
        }
    }
}
