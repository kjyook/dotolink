package com.pinpop.extractionjob.api;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.pinpop.extractionjob.domain.ExtractionJobView;
import com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

final class ExtractionJobHttpResponses {

	private static final String TYPE = "https://pinpop.example/problems/extraction-job";
	private static final String TITLE = "Extraction job request failed";

	private ExtractionJobHttpResponses() {}

	static ResponseEntity<byte[]> job(int status, ExtractionJobView view, Clock clock) {
		return json(status, new JobResponse("extraction-job.v1", view.jobId().toString(),
				view.status().name(), view.revision(), view.notificationRevision(),
				view.createdAt(), view.processingDeadlineAt(), view.expiresAt(), view.completedAt(),
				view.failureCode() == null ? null : view.failureCode().name(), view.retryable(),
				view.candidateCount(), view.dismissed()), clock);
	}

	static ResponseEntity<byte[]> list(List<ExtractionJobView> items, String cursor, Clock clock) {
		return json(200, new ListResponse("extraction-job-list.v1", items.stream().map(view ->
				new JobResponse("extraction-job.v1", view.jobId().toString(), view.status().name(),
						view.revision(), view.notificationRevision(), view.createdAt(),
						view.processingDeadlineAt(), view.expiresAt(), view.completedAt(),
						view.failureCode() == null ? null : view.failureCode().name(),
						view.retryable(), view.candidateCount(), view.dismissed())).toList(), cursor), clock);
	}

	static ResponseEntity<byte[]> progress(com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.ProgressFound value, Clock clock) {
		var view = value.result().job();
		var job = new JobResponse("extraction-job.v1", view.jobId().toString(), view.status().name(),
				view.revision(), view.notificationRevision(), view.createdAt(), view.processingDeadlineAt(),
				view.expiresAt(), view.completedAt(), view.failureCode() == null ? null : view.failureCode().name(),
				view.retryable(), view.candidateCount(), view.dismissed());
		byte[] body = ExtractionJobJson.mapper().writeValueAsBytes(new ProgressResponse("extraction-job-progress.v1", job, value.stage()));
		if (body.length > 8192) return problem(ExtractionJobProblemCode.INTERNAL_RETRYABLE, clock);
		return response(200, MediaType.APPLICATION_JSON, body, clock, null);
	}

	private record ProgressResponse(String schemaVersion, JobResponse job, String stage) { }

    static ResponseEntity<byte[]> neutralJob(int status,ExtractionJobView view,Clock clock){return json(status,neutralJob(view),clock);}
    static ResponseEntity<byte[]> neutralList(java.util.UUID epoch,List<ExtractionJobView> items,String cursor,Clock clock){return json(200,new NeutralList("extraction-job-list.v2","NAVER_V1",epoch,items.stream().map(ExtractionJobHttpResponses::neutralJob).toList(),cursor),clock);}
    static ResponseEntity<byte[]> neutralProgress(com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.ProgressFound value,Clock clock){return json(200,new NeutralProgress("extraction-job-progress.v2","NAVER_V1",value.result().job().dataEpoch(),neutralJob(value.result().job()),value.stage()),clock);}
    private static String resultVersion(ExtractionJobResultUseCase.NaverFound result) {
        return switch (result.schemaVersion()) {
            case "extraction-job-selection.tiktok.v1" -> "extraction-job-result.tiktok.v1";
            case "extraction-job-selection.youtube.v1" -> "extraction-job-result.youtube.v1";
            default -> result.schemaVersion();
        };
    }

    static ResponseEntity<byte[]> neutralSelection(ExtractionJobResultUseCase.NaverFound value,Clock clock){
        var result=new java.util.LinkedHashMap<String,Object>();result.put("schemaVersion",resultVersion(value));result.put("jobId",value.jobId());result.put("resultRevision",value.resultRevision());result.put("expiresAt",value.expiresAt());
        result.putAll(value.selection());result.put("saveProof",value.saveProof());result.put("saveProofExpiresAt",value.saveProofExpiresAt());
        byte[] body=ExtractionJobJson.mapper().writeValueAsBytes(new NeutralSelection(value.schemaVersion(),"NAVER_V1",value.dataEpoch(),neutralJob(value.job().job()),result));
        return body.length>262144?problem(ExtractionJobProblemCode.RESULT_PROJECTION_INVALID,clock):response(200,MediaType.APPLICATION_JSON,body,clock,null);
    }
    static java.util.Map<String,Object> completion(com.pinpop.extractionjob.domain.ExtractionCompletion value){
        var fields=new java.util.LinkedHashMap<String,Object>();fields.put("schemaVersion","extraction-completion.v1");
        fields.put("mode",value.mode().name());fields.put("outcome",value.outcome().name());fields.put("reason",value.reason()==null?null:value.reason().name());
        fields.put("savedPlaceCount",value.savedPlaceCount());fields.put("createdPlaceCount",value.createdPlaceCount());fields.put("newlyLinkedPlaceCount",value.newlyLinkedPlaceCount());return fields;
    }
    @SuppressWarnings("unchecked") static java.util.Map<String,Object> hybridJob(ExtractionJobView view,com.pinpop.extractionjob.domain.ExtractionCompletion completion){
        var result=new java.util.LinkedHashMap<String,Object>(ExtractionJobJson.mapper().convertValue(neutralJob(view),java.util.Map.class));
        result.put("schemaVersion","extraction-job.v3");result.put("completion",completion(completion));return result;
    }
    static ResponseEntity<byte[]> hybridJob(int status,ExtractionJobView view,com.pinpop.extractionjob.domain.ExtractionCompletion completion,Clock clock){return json(status,hybridJob(view,completion),clock);}
    static ResponseEntity<byte[]> hybridList(java.util.UUID epoch,List<ExtractionJobView> items,String cursor,java.util.function.Function<ExtractionJobView,com.pinpop.extractionjob.domain.ExtractionCompletion> completions,Clock clock){return json(200,new NeutralList("extraction-job-list.v3","NAVER_V1",epoch,items.stream().map(j->hybridJob(j,completions.apply(j))).toList(),cursor),clock);}
    static ResponseEntity<byte[]> hybridProgress(com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.ProgressFound value,com.pinpop.extractionjob.domain.ExtractionCompletion completion,Clock clock){return json(200,new NeutralProgress("extraction-job-progress.v3","NAVER_V1",value.result().job().dataEpoch(),hybridJob(value.result().job(),completion),value.stage()),clock);}
    static ResponseEntity<byte[]> hybridSelection(ExtractionJobResultUseCase.NaverFound value,com.pinpop.extractionjob.domain.ExtractionCompletion completion,Clock clock){
        if(!java.util.Set.of("extraction-job-selection.v4","extraction-job-selection.tiktok.v1","extraction-job-selection.youtube.v1").contains(value.schemaVersion()))return problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED,clock);
        var result=new java.util.LinkedHashMap<String,Object>();result.put("schemaVersion",resultVersion(value));result.put("jobId",value.jobId());result.put("resultRevision",value.resultRevision());result.put("expiresAt",value.expiresAt());
        result.putAll(value.selection());result.put("saveProof",value.saveProof());result.put("saveProofExpiresAt",value.saveProofExpiresAt());
        byte[] body=ExtractionJobJson.mapper().writeValueAsBytes(new NeutralSelection("extraction-job-selection.v4".equals(value.schemaVersion()) ? "extraction-job-selection.v5" : value.schemaVersion(),"NAVER_V1",value.dataEpoch(),hybridJob(value.job().job(),completion),result));
        return body.length>262144?problem(ExtractionJobProblemCode.RESULT_PROJECTION_INVALID,clock):response(200,MediaType.APPLICATION_JSON,body,clock,null);
    }
    private static NeutralJob neutralJob(ExtractionJobView view){
        if(view.dataEpoch()==null||!"NAVER_V1".equals(view.resultProfile().name()))throw new IllegalArgumentException("Naver job profile mismatch");
        return new NeutralJob("extraction-job.v2",view.jobId(),view.status().name(),view.revision(),view.notificationRevision(),view.createdAt(),view.processingDeadlineAt(),view.expiresAt(),view.completedAt(),view.failureCode()==null?null:view.failureCode().name(),view.retryable(),view.candidateCount(),view.dismissed(),"NAVER_V1",view.dataEpoch(),view.failureDiagnostic());
    }
    private record NeutralJob(String schemaVersion,java.util.UUID jobId,String status,long revision,int notificationRevision,Instant createdAt,Instant processingDeadlineAt,Instant expiresAt,Instant completedAt,String failureCode,boolean retryable,Integer candidateCount,boolean dismissed,String profile,java.util.UUID dataEpoch,Object failureDiagnostic) { }
    private record NeutralList(String schemaVersion,String profile,java.util.UUID dataEpoch,Object items,String nextCursor) { }
    private record NeutralProgress(String schemaVersion,String profile,java.util.UUID dataEpoch,Object job,String stage) { }
    private record NeutralSelection(String schemaVersion,String profile,java.util.UUID dataEpoch,Object job,Object result) { }

	static ResponseEntity<byte[]> noContent(Clock clock) {
		return response(204, null, new byte[0], clock, null);
	}

	static ResponseEntity<byte[]> grant(String grant, long generation, Instant expiresAt, Clock clock) {
		return json(200, new GrantResponse("native-share-ingestion-grant.v1", grant,
				generation, expiresAt), clock);
	}

	static ResponseEntity<byte[]> device(String id, long generation, Clock clock) {
		return json(200, new DeviceResponse("native-notification-device.v1", id, generation), clock);
	}

	static ResponseEntity<byte[]> ingestion(String clientRequestId, Instant acceptedAt, Clock clock) {
		return json(202, new IngestionResponse("native-share-ingestion-receipt.v1",
				clientRequestId, acceptedAt), clock);
	}

    static ResponseEntity<byte[]> neutralNotifications(String schema,java.util.UUID epoch,java.util.Map<String,Object> fields,Clock clock){var root=new java.util.LinkedHashMap<String,Object>();root.put("schemaVersion",schema);root.put("profile","NAVER_V1");root.put("dataEpoch",epoch);root.putAll(fields);return json(200,root,clock);}
    static ResponseEntity<byte[]> notificationList(List<ExtractionNotificationUseCase.Item> items,
			String cursor, Clock clock) {
		return json(200, new NotificationListResponse("native-extraction-notification-list.v1",
				items.stream().map(ExtractionJobHttpResponses::notification).toList(), cursor), clock);
	}

	static ResponseEntity<byte[]> notificationSummary(ExtractionNotificationUseCase.Summary value,
			Clock clock) {
		return json(200, new NotificationSummaryResponse("native-extraction-notification-summary.v1",
				value.processingCount(), value.readyCount(), value.attentionCount(), value.unreadCount(),
				value.highlight() == null ? null : notification(value.highlight())), clock);
	}

	static ResponseEntity<byte[]> notificationResolution(String jobId, Clock clock) {
		return json(200, new NotificationResolutionResponse("native-notification-resolution.v1", jobId), clock);
	}

	static ResponseEntity<byte[]> selection(ExtractionJobResultUseCase.Found value, Clock clock) {
		return json(200, new SelectionResponse(
				"extraction-job-selection.v1", value.jobId().toString(),
				value.resultRevision(), value.expiresAt(), value.selection().source(),
				value.selection().places(), value.saveProof(), value.saveProofExpiresAt()), clock);
	}

    static ResponseEntity<byte[]> legacySelectionV2(ExtractionJobResultUseCase.Found value, Clock clock) {
        var legacy = new SelectionResponse("extraction-job-selection.v1", value.jobId().toString(), value.resultRevision(), value.expiresAt(),
                value.selection().source(), value.selection().places(), value.saveProof(), value.saveProofExpiresAt());
        return json(200, new VersionedSelection("extraction-job-selection.v2", "LEGACY_V1", legacy), clock);
    }
    static ResponseEntity<byte[]> qualitySelection(ExtractionJobResultUseCase.QualityFound value, Clock clock) {
        var selection = new QualitySelectionResponse("extraction-job-selection.v2", value.jobId().toString(), value.resultRevision(), value.expiresAt(),
                value.selection().source(), value.selection().places(), value.saveProof(), value.saveProofExpiresAt(), value.selection().recovery());
        return json(200, new VersionedSelection("extraction-job-selection.v2", "QUALITY_V2", selection), clock);
    }
    private record VersionedSelection(String schemaVersion, String profile, Object result) { }
    private record QualitySelectionResponse(String schemaVersion, String jobId, long resultRevision, Instant expiresAt,
            Object source, Object places, String saveProof, Instant saveProofExpiresAt, Object recovery) { }

	private static NotificationItem notification(ExtractionNotificationUseCase.Item item) {
		return new NotificationItem(item.jobId().toString(), item.notificationRevision(),
				item.kind().name(), item.createdAt(), item.occurredAt(), item.expiresAt(), item.unread());
	}

	static ResponseEntity<byte[]> problem(ExtractionJobProblemCode code, Clock clock) {
		byte[] body = ExtractionJobJson.mapper().writeValueAsBytes(
				new Problem(TYPE, TITLE, code.status(), code.name(), code.retryable()));
		return HttpOutcomeResponse.of(response(code.status(), MediaType.APPLICATION_PROBLEM_JSON, body, clock,
                code == ExtractionJobProblemCode.RATE_LIMITED ? "60" : null), switch (code) {
            case RESULT_EMPTY -> com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.GOOD;
            case RESULT_PROJECTION_INVALID, RATE_LIMITED, FEATURE_UNAVAILABLE, PLACE_CAPABILITY_UNAVAILABLE, INTERNAL_RETRYABLE
                -> com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.BAD;
            default -> com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.EXCLUDED;
        });
	}

    static ResponseEntity<byte[]> problem(ExtractionJobProblemCode code, Clock clock, boolean userQuota) {
        var response = problem(code, clock);
        return code == ExtractionJobProblemCode.RATE_LIMITED && userQuota
            ? HttpOutcomeResponse.of(response, com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.EXCLUDED) : response;
    }

	private static ResponseEntity<byte[]> json(int status, Object value, Clock clock) {
		return response(status, MediaType.APPLICATION_JSON,
				ExtractionJobJson.mapper().writeValueAsBytes(value), clock, null);
	}

	private static ResponseEntity<byte[]> response(int status, MediaType contentType, byte[] body,
			Clock clock, String retryAfter) {
		HttpHeaders headers = new HttpHeaders();
		if (contentType != null) headers.setContentType(contentType);
		headers.setContentLength(body.length);
		headers.setCacheControl("no-store");
		headers.setPragma("no-cache");
		headers.set("X-Content-Type-Options", "nosniff");
		headers.set("PinPop-Server-Time", clock.instant().truncatedTo(ChronoUnit.MICROS).toString());
		if (retryAfter != null) headers.set("Retry-After", retryAfter);
		return HttpOutcomeResponse.of(ResponseEntity.status(status).headers(headers).body(body),
            status >= 200 && status < 300 ? com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.GOOD
                : com.pinpop.extractionjob.application.port.in.HttpOutcome.Result.BAD);
	}

	private record JobResponse(String schemaVersion, String jobId, String status, long revision,
			int notificationRevision, Instant createdAt, Instant processingDeadlineAt,
			Instant expiresAt, Instant completedAt, String failureCode, boolean retryable,
			Integer candidateCount, boolean dismissed) {}
	private record ListResponse(String schemaVersion, List<JobResponse> items, String nextCursor) {}
	private record Problem(String type, String title, int status, String code, boolean retryable) {}
	private record GrantResponse(String schemaVersion, String grant, long generation, Instant expiresAt) {}
	private record DeviceResponse(String schemaVersion, String deviceRegistrationId, long clientGeneration) {}
	private record IngestionResponse(String schemaVersion, String clientRequestId, Instant acceptedAt) {}
	private record NotificationItem(String jobId, long notificationRevision, String kind,
			Instant createdAt, Instant occurredAt, Instant expiresAt, boolean unread) {}
	private record NotificationListResponse(String schemaVersion, List<NotificationItem> items,
			String nextCursor) {}
	private record NotificationSummaryResponse(String schemaVersion, long processingCount,
			long readyCount, long attentionCount, long unreadCount, NotificationItem highlight) {}
	private record NotificationResolutionResponse(String schemaVersion, String jobId) {}
	private record SelectionResponse(String schemaVersion, String jobId, long resultRevision,
			Instant expiresAt, Object source, Object places, String saveProof,
			Instant saveProofExpiresAt) {}
}
