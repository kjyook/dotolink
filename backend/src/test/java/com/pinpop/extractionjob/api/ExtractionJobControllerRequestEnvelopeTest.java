package com.pinpop.extractionjob.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class ExtractionJobControllerRequestEnvelopeTest {

	private static final UUID OWNER = UUID.fromString("10000000-0000-4000-8000-000000000001");
	private static final UUID JOB = UUID.fromString("20000000-0000-4000-8000-000000000002");
	private static final Clock CLOCK = Clock.fixed(
			Instant.parse("2026-09-19T00:00:00Z"), ZoneOffset.UTC);

    @Test void historicalFailureReadIsGoodButFailedResultAndProjectionFailureHaveSeparateMeaning() {
        var jobs = mock(ExtractionJobUseCase.class);
        var controller = controller(jobs, mock(ExtractionJobResultUseCase.class));
        var view = new com.pinpop.extractionjob.domain.ExtractionJobView(JOB,
            com.pinpop.extractionjob.domain.ExtractionJobStatus.FAILED, 1, 1,
            CLOCK.instant(), CLOCK.instant().plusSeconds(900), CLOCK.instant().plusSeconds(86400),
            CLOCK.instant(), null, false, null, false);
        when(jobs.get(OWNER, JOB)).thenReturn(new ExtractionJobUseCase.Found(view, false));
        var read = controller.get(JOB.toString(), request("/api/v1/extraction-jobs/" + JOB), authentication());
        assertThat(read.getStatusCode().value()).isEqualTo(200);
        assertThat(new String(read.getBody(), StandardCharsets.UTF_8)).contains("FAILED");
        assertThat(((com.pinpop.extractionjob.application.port.in.HttpOutcome) read).httpOutcome())
            .isEqualTo(com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.GOOD);
        for (var code : new ExtractionJobProblemCode[]{ExtractionJobProblemCode.RESULT_FAILED, ExtractionJobProblemCode.RESULT_PROJECTION_INVALID}) {
            var result = ExtractionJobHttpResponses.problem(code, CLOCK);
            assertThat(result.getStatusCode().value()).isEqualTo(409);
            assertThat(((com.pinpop.extractionjob.application.port.in.HttpOutcome) result).httpOutcome())
                .isEqualTo(code == ExtractionJobProblemCode.RESULT_FAILED ? com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.EXCLUDED
                    : com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.BAD);
        }
        var user = ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.RATE_LIMITED, CLOCK, true);
        var capacity = ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.RATE_LIMITED, CLOCK, false);
        assertThat(user.getBody()).isEqualTo(capacity.getBody());
        assertThat(((com.pinpop.extractionjob.application.port.in.HttpOutcome) user).httpOutcome()).isEqualTo(com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.EXCLUDED);
        assertThat(((com.pinpop.extractionjob.application.port.in.HttpOutcome) capacity).httpOutcome()).isEqualTo(com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.BAD);
    }

	@Test
	void progressOptInPreservesLegacyAndOwnerBoundaryAndBoundsTheWholeEnvelope() {
		var jobs = mock(ExtractionJobUseCase.class);
		var controller = controller(jobs, mock(ExtractionJobResultUseCase.class));
		var view = new com.pinpop.extractionjob.domain.ExtractionJobView(JOB,
				com.pinpop.extractionjob.domain.ExtractionJobStatus.PROCESSING, 1, 1,
				CLOCK.instant(), CLOCK.instant().plusSeconds(900), CLOCK.instant().plusSeconds(86400),
				null, null, false, null, false);
		var found = new ExtractionJobUseCase.Found(view, false);
		when(jobs.get(OWNER, JOB)).thenReturn(found);
		when(jobs.getProgress(OWNER, JOB)).thenReturn(found);
		var headerless = controller.get(JOB.toString(), request("/"), authentication());
		var opted = request("/"); opted.addHeader("X-PinPop-Extraction-Progress", "stages-v1");
		assertThat(controller.get(JOB.toString(), opted, authentication()).getBody()).isEqualTo(headerless.getBody());
		when(jobs.getProgress(OWNER, JOB)).thenReturn(new ExtractionJobUseCase.ProgressFound(found, "ORGANIZING_PLACES"));
		var response = controller.get(JOB.toString(), opted, authentication());
		var json = ExtractionJobJson.mapper().readTree(response.getBody());
		assertThat(json.size()).isEqualTo(3);
		assertThat(json.get("schemaVersion").asString()).isEqualTo("extraction-job-progress.v1");
		assertThat(json.get("stage").asString()).isEqualTo("ORGANIZING_PLACES");
		assertThat(json.get("job")).isEqualTo(ExtractionJobJson.mapper().readTree(headerless.getBody()));
		assertThat(response.getHeaders().getCacheControl()).contains("no-store");
		assertThat(response.getHeaders().getFirst("PinPop-Server-Time")).isNotBlank();
		assertThat(response.getBody().length).isLessThanOrEqualTo(8192);
		when(jobs.getProgress(OWNER, JOB)).thenReturn(new ExtractionJobUseCase.ProgressFound(found, "x".repeat(8192)));
		assertThat(controller.get(JOB.toString(), opted, authentication()).getStatusCode().value()).isEqualTo(503);
		when(jobs.getProgress(OWNER, JOB)).thenReturn(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.NOT_FOUND));
		assertThat(controller.get(JOB.toString(), opted, authentication()).getStatusCode().value()).isEqualTo(404);
		when(jobs.getProgress(OWNER, JOB)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic"));
		assertThat(controller.get(JOB.toString(), opted, authentication()).getStatusCode().value()).isEqualTo(503);
		assertThat(controller.get(JOB.toString(), opted, null).getStatusCode().value()).isEqualTo(503);
	}

	@Test
	void unsupportedAndDuplicateProgressHeadersFailBeforeCapabilityLookup() {
		var jobs = mock(ExtractionJobUseCase.class);
		var controller = controller(jobs, mock(ExtractionJobResultUseCase.class));
		for (var values : List.of(List.of("stages-v2"), List.of(" stages-v1"), List.of("STAGES-V1"),
				List.of("stages-v1, stages-v1"), List.of("stages-v1", "stages-v1"))) {
			var request = request("/"); values.forEach(value -> request.addHeader("X-PinPop-Extraction-Progress", value));
			assertInvalid(controller.get(JOB.toString(), request, authentication()));
		}
		verifyNoInteractions(jobs);
	}

	@Test
	void statusRejectsQueryAndBodyBeforeCallingTheUseCase() {
		ExtractionJobUseCase jobs = mock(ExtractionJobUseCase.class);
		ExtractionJobController controller = controller(jobs, mock(ExtractionJobResultUseCase.class));

		MockHttpServletRequest query = request("/api/v1/extraction-jobs/" + JOB);
		query.setQueryString("unapproved=x");
		assertInvalid(controller.get(JOB.toString(), query, authentication()));

		MockHttpServletRequest body = request("/api/v1/extraction-jobs/" + JOB);
		body.setContent("{}".getBytes(StandardCharsets.UTF_8));
		assertInvalid(controller.get(JOB.toString(), body, authentication()));

		verifyNoInteractions(jobs);
	}

	@Test
	void resultRejectsQueryAndChunkedBodyBeforeCallingTheUseCase() {
		ExtractionJobResultUseCase results = mock(ExtractionJobResultUseCase.class);
		ExtractionJobController controller = controller(mock(ExtractionJobUseCase.class), results);

		MockHttpServletRequest query = request("/api/v1/extraction-jobs/" + JOB + "/result");
		query.setQueryString("unapproved=x");
		assertInvalid(controller.result(JOB.toString(), query, authentication()));

		MockHttpServletRequest chunked = chunkedRequest(
				"/api/v1/extraction-jobs/" + JOB + "/result", "{}");
		assertInvalid(controller.result(JOB.toString(), chunked, authentication()));

		verifyNoInteractions(results);
	}

	@Test
	void listRejectsChunkedBodyAndContentMetadataBeforeCallingTheUseCase() {
		ExtractionJobUseCase jobs = mock(ExtractionJobUseCase.class);
		ExtractionJobController controller = controller(jobs, mock(ExtractionJobResultUseCase.class));

		MockHttpServletRequest chunked = chunkedRequest("/api/v1/extraction-jobs", "{}");
		assertInvalid(controller.list(chunked, authentication()));

		MockHttpServletRequest contentType = request("/api/v1/extraction-jobs");
		contentType.addHeader("Content-Type", "application/json");
		assertInvalid(controller.list(contentType, authentication()));

		verifyNoInteractions(jobs);
	}

	@Test
	void notificationSummaryRejectsQueryBodyAndContentMetadataBeforeCallingTheUseCase() {
		ExtractionNotificationUseCase notifications = mock(ExtractionNotificationUseCase.class);
		ExtractionNotificationController controller = notificationController(notifications);

		MockHttpServletRequest query = request("/api/v1/native-notifications/extractions/summary");
		query.setQueryString("unapproved=x");
		assertInvalid(controller.summary(query, authentication()));

		MockHttpServletRequest chunked = chunkedRequest(
				"/api/v1/native-notifications/extractions/summary", "{}");
		assertInvalid(controller.summary(chunked, authentication()));

		MockHttpServletRequest contentEncoding = request(
				"/api/v1/native-notifications/extractions/summary");
		contentEncoding.addHeader("Content-Encoding", "gzip");
		assertInvalid(controller.summary(contentEncoding, authentication()));

		verifyNoInteractions(notifications);
	}

    @Test
    void observationMapsTypedHttpRejectionsAtTheApiBoundary() {
        var mapped = java.util.Arrays.stream(new int[] {202, 400, 401, 409, 429, 503, 0, 599})
                .mapToObj(ExtractionJobAdmissionOutcomes::fromHttpStatus).map(Enum::name).toList();
        assertThat(mapped).containsExactly("ACCEPTED", "REQUEST_INVALID", "UNAUTHORIZED", "CONFLICT",
                "RATE_LIMITED", "UNAVAILABLE", "UNKNOWN", "REJECTED");
    }

    @Test
    void rejectedAdmissionRecordsOnlyClosedProfileAndOutcome() {
        ExtractionJobUseCase jobs = mock(ExtractionJobUseCase.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<ExtractionJobUseCase> jobProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<ExtractionJobResultUseCase> resultProvider = mock(ObjectProvider.class);
        when(jobProvider.getIfAvailable()).thenReturn(jobs);
        var events = new java.util.ArrayList<String>();
        var controller = new ExtractionJobController(jobProvider, resultProvider, CLOCK,
                (profile, status, nanos) -> events.add(profile + "/" + status));
        var request = new MockHttpServletRequest("POST", "/api/v1/extraction-jobs");
        request.setContent("{invalid}".getBytes(StandardCharsets.UTF_8));
        request.addHeader("Content-Type", "application/json");
        assertInvalid(controller.create(request, authentication()));
        assertThat(events).containsExactly("LEGACY_V1/REQUEST_INVALID");
        verifyNoInteractions(jobs);
    }

	private static ExtractionJobController controller(ExtractionJobUseCase jobs,
			ExtractionJobResultUseCase results) {
		@SuppressWarnings("unchecked")
		ObjectProvider<ExtractionJobUseCase> jobProvider = mock(ObjectProvider.class);
		@SuppressWarnings("unchecked")
		ObjectProvider<ExtractionJobResultUseCase> resultProvider = mock(ObjectProvider.class);
		when(jobProvider.getIfAvailable()).thenReturn(jobs);
		when(resultProvider.getIfAvailable()).thenReturn(results);
		return new ExtractionJobController(jobProvider, resultProvider, CLOCK);
	}

	private static ExtractionNotificationController notificationController(
			ExtractionNotificationUseCase notifications) {
		@SuppressWarnings("unchecked")
		ObjectProvider<ExtractionNotificationUseCase> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(notifications);
		return new ExtractionNotificationController(provider, CLOCK);
	}

	private static UsernamePasswordAuthenticationToken authentication() {
		return UsernamePasswordAuthenticationToken.authenticated(
				RequestPrincipal.user(OWNER, UUID.randomUUID()), null, List.of());
	}

	private static MockHttpServletRequest request(String path) {
		return new MockHttpServletRequest("GET", path);
	}

	private static MockHttpServletRequest chunkedRequest(String path, String body) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", path) {
			@Override
			public long getContentLengthLong() {
				return -1;
			}
		};
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		request.addHeader("Transfer-Encoding", "chunked");
		return request;
	}

	private static void assertInvalid(org.springframework.http.ResponseEntity<byte[]> response) {
		assertThat(response.getStatusCode().value()).isEqualTo(400);
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
				.contains("\"code\":\"REQUEST_INVALID\"");
	}
}
