package com.pinpop.placeresolution.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;

class PlaceProviderDiagnosticTest {
    @Test void authenticationIsNotRetryableAndStageCatalogsCannotBeMixed() {
        var diagnostic = PlaceProviderDiagnostic.stored("NAVER_LOCAL", "AUTHENTICATION_FAILED", false);
        assertThat(diagnostic.schemaVersion()).isEqualTo("place-provider-diagnostic.v1");
        assertThat(diagnostic.retryable()).isFalse();
        assertThatThrownBy(() -> PlaceProviderDiagnostic.stored("NAVER_LOCAL", "AUTHENTICATION_FAILED", true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlaceProviderDiagnostic.stored("NAVER_SERP_DISCOVERY", "QUERY_REJECTED", false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlaceProviderDiagnostic.stored("NAVER_LOCAL", "PERMISSION_DENIED", false)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void absentIsNullButPartialAndUnknownStoredValuesAreFailures() {
        assertThat(PlaceProviderDiagnostic.stored(null, null, null)).isNull();
        assertThatThrownBy(() -> PlaceProviderDiagnostic.stored("NAVER_LOCAL", null, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlaceProviderDiagnostic.stored("NAVER_LOCAL", "secret-upstream-message", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid place provider diagnostic");
    }
    @Test void variableRetryabilityIsPreservedWithoutConsultingTheCoarseJobFailureCode() {
        assertThat(PlaceProviderDiagnostic.stored("NAVER_LOCAL", "UNKNOWN_UPSTREAM_ERROR", false).retryable()).isFalse();
        assertThat(PlaceProviderDiagnostic.stored("NAVER_LOCAL", "UNKNOWN_UPSTREAM_ERROR", true).retryable()).isTrue();
        assertThat(PlaceProviderDiagnostic.stored("NAVER_SERP_DISCOVERY", "SERP_EXTRACT_FAILED", true).retryable()).isTrue();
    }
}
