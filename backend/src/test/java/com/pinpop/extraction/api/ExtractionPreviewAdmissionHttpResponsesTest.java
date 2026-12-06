package com.pinpop.extraction.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import org.junit.jupiter.api.Test;

class ExtractionPreviewAdmissionHttpResponsesTest {
    @Test void same429SeparatesUserQuotaFromSharedProviderBudget() {
        for (var code : new SyncExtractionAdmissionException.Code[] {
                SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,
                SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CONCURRENCY_LIMITED,
                SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED}) {
            var response = ExtractionPreviewHttpResponses.admissionProblem(new SyncExtractionAdmissionException(code, 1));
            assertThat(response.getStatusCode().value()).isEqualTo(429);
            assertThat(((com.pinpop.extraction.application.port.in.HttpOutcome) response).httpOutcome())
                .isEqualTo(code == SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED
                    ? com.pinpop.extraction.application.port.in.HttpOutcome.Result.BAD
                    : com.pinpop.extraction.application.port.in.HttpOutcome.Result.EXCLUDED);
        }
    }

	@Test
	void typedAdmissionProblemHasTheExactFiveFieldsAndRetryAfter() {
		var response = ExtractionPreviewHttpResponses.admissionProblem(
				new SyncExtractionAdmissionException(
						SyncExtractionAdmissionException.Code
								.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, 37));

		assertThat(response.getStatusCode().value()).isEqualTo(429);
		assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("37");
		assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store, max-age=0");
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo(
				"{\"type\":\"https://pinpop.example/problems/sync-extraction-admission\","
				+ "\"title\":\"Sync extraction admission failed\",\"status\":429,"
				+ "\"code\":\"SYNC_EXTRACTION_USER_QUOTA_EXCEEDED\",\"retryable\":true}");
	}
}
