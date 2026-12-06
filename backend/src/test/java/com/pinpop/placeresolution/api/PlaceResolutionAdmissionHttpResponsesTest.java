package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import org.junit.jupiter.api.Test;

class PlaceResolutionAdmissionHttpResponsesTest {
    @Test void same429SeparatesUserQuotaFromSharedProviderBudget() {
        for (var code : new SyncExtractionAdmissionException.Code[] {
                SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,
                SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CONCURRENCY_LIMITED,
                SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED}) {
            var response = PlaceResolutionHttpResponses.admissionProblem(new SyncExtractionAdmissionException(code, 1));
            assertThat(response.getStatusCode().value()).isEqualTo(429);
            assertThat(((com.pinpop.placeresolution.application.port.in.HttpOutcome) response).httpOutcome())
                .isEqualTo(code == SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED
                    ? com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD
                    : com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.EXCLUDED);
        }
    }

	@Test
	void typedDisabledProblemOmitsRetryAfterAndRequestData() {
		var response = PlaceResolutionHttpResponses.admissionProblem(
				new SyncExtractionAdmissionException(
						SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_DISABLED, 0));

		assertThat(response.getStatusCode().value()).isEqualTo(503);
		assertThat(response.getHeaders().containsHeader("Retry-After")).isFalse();
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo(
				"{\"type\":\"https://pinpop.example/problems/sync-extraction-admission\","
				+ "\"title\":\"Sync extraction admission failed\",\"status\":503,"
				+ "\"code\":\"SYNC_EXTRACTION_DISABLED\",\"retryable\":false}");
	}
}
