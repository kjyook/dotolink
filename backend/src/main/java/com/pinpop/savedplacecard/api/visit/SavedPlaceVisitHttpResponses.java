package com.pinpop.savedplacecard.api.visit;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;

/** Total canonical encoders for every closed success and visit-owned problem variant. */
final class SavedPlaceVisitHttpResponses {

	private static final String PLAN_SCHEMA = "pinpop-saved-place-visit-plan.v1";

	private static final String RECORD_SCHEMA = "pinpop-saved-place-visit-record.v1";

	private static final String STATE_SCHEMA = "pinpop-saved-place-visit-state.v1";

	private static final String PROBLEM_TYPE =
			"https://pinpop.example/problems/saved-place-visit";

	private static final String PROBLEM_TITLE = "Saved place visit request failed";

	private static final DateTimeFormatter INSTANT = new java.time.format.DateTimeFormatterBuilder()
			.appendInstant(6).toFormatter();

	private static final int BODY_CAP_BYTES = 4_096;

	private SavedPlaceVisitHttpResponses() {
	}

	static ResponseEntity<byte[]> plan(SavedPlaceVisitMutationResult.PlanSaved result) {
		return plan(result.planId().toString(), "SCHEDULED",
				result.plannedForDate().toString(), result.revision());
	}

	static ResponseEntity<byte[]> plan(SavedPlaceVisitMutationResult.PlanCancelled result) {
		return plan(result.planId().toString(), "CANCELLED",
				result.plannedForDate().toString(), result.revision());
	}

	static ResponseEntity<byte[]> visit(SavedPlaceVisitMutationResult.VisitRecorded result) {
		String body = "{\"schemaVersion\":\"" + RECORD_SCHEMA + "\",\"visit\":{"
				+ "\"visitId\":\"" + result.visitId() + "\","
				+ "\"visitCount\":" + result.visitCount() + ","
				+ "\"lastVisitedAt\":\"" + instant(result.lastVisitedAt()) + "\","
				+ "\"executionStatus\":\"VISITED\","
				+ "\"completedPlanRevision\":"
				+ (result.completedPlanRevision() == null
						? "null" : result.completedPlanRevision()) + "}}";
		return response(200, "application/json", bytes(body), null);
	}

	static ResponseEntity<byte[]> state(SavedPlaceVisitStateResult.Found found) {
		SavedPlaceVisitStateResult.State state = found.state();
		StringBuilder body = new StringBuilder(384);
		body.append("{\"schemaVersion\":\"").append(STATE_SCHEMA)
				.append("\",\"executionStatus\":\"").append(state.executionStatus())
				.append("\",\"visitCount\":").append(state.visitCount())
				.append(",\"lastVisitedAt\":");
		if (state.lastVisitedAt() == null) {
			body.append("null");
		}
		else {
			body.append('"').append(instant(state.lastVisitedAt())).append('"');
		}
		body.append(",\"nextPlannedForDate\":");
		if (state.nextPlannedForDate() == null) {
			body.append("null");
		}
		else {
			body.append('"').append(state.nextPlannedForDate()).append('"');
		}
		body.append(",\"activePlan\":");
		if (state.activePlan() == null) {
			body.append("null");
		}
		else {
			SavedPlaceVisitStateResult.ActivePlan plan = state.activePlan();
			body.append("{\"planId\":\"").append(plan.planId())
					.append("\",\"status\":\"SCHEDULED\",\"plannedForDate\":\"")
					.append(plan.plannedForDate()).append("\",\"revision\":")
					.append(plan.revision()).append('}');
		}
		body.append('}');
		return response(200, "application/json", bytes(body.toString()), null);
	}

    static ResponseEntity<byte[]> neutral(ResponseEntity<byte[]> old,java.util.UUID epoch){return neutral(old,epoch,epoch==null?null:"neutral-v1");}
    static ResponseEntity<byte[]> neutral(ResponseEntity<byte[]> old,java.util.UUID epoch,String contract){
        if(epoch==null||!old.getStatusCode().is2xxSuccessful())return old;
        var root=SavedPlaceVisitJson.mapper().readTree(old.getBody());if(!(root instanceof tools.jackson.databind.node.ObjectNode object))throw new IllegalStateException("visit wrapper unavailable");
        object.put("schemaVersion","neutral-v2".equals(contract)?"saved-place-visit.neutral.v2":"saved-place-visit.neutral.v1");object.put("dataEpoch",epoch.toString());byte[] body=SavedPlaceVisitJson.mapper().writeValueAsBytes(object);if(body.length>=BODY_CAP_BYTES)throw new IllegalStateException("visit wrapper exceeds bound");
        return response(old.getStatusCode().value(),"application/json",body,old.getHeaders().getFirst("ETag"));
    }
    static ResponseEntity<byte[]> locationVisit(com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded result) {
        String core=new String(visit(result.visit()).getBody(),StandardCharsets.UTF_8);
        core=core.replace(RECORD_SCHEMA,"pinpop-saved-place-visit-record.v2");
        String body=core.substring(0,core.length()-1)+",\"visitDay\":\""+result.visitDay()+"\",\"nextEligibleAt\":\""+instant(result.nextEligibleAt())+"\"}";
        return neutral(response(200,"application/json",bytes(body),null),result.dataEpoch(),result.placeContract());
    }
    static ResponseEntity<byte[]> locationState(com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Found result) {
        String core=new String(state(new SavedPlaceVisitStateResult.Found(result.state())).getBody(),StandardCharsets.UTF_8);
        core=core.replace(STATE_SCHEMA,"pinpop-saved-place-visit-state.v2");
        String body=core.substring(0,core.length()-1)+",\"visitDay\":\""+result.visitDay()+"\",\"todayRecorded\":"+result.todayRecorded()
            +",\"nextEligibleAt\":"+(result.nextEligibleAt()==null?"null":"\""+instant(result.nextEligibleAt())+"\"")
            +",\"canRequestLocationVisit\":"+result.canRequestLocationVisit()+"}";
        return neutral(response(200,"application/json",bytes(body),null),result.dataEpoch(),result.placeContract());
    }

	static ResponseEntity<byte[]> problem(SavedPlaceVisitProblemCode code) {
		String body = "{\"type\":\"" + PROBLEM_TYPE + "\","
				+ "\"title\":\"" + PROBLEM_TITLE + "\","
				+ "\"status\":" + code.status() + ","
				+ "\"code\":\"" + code.name() + "\","
				+ "\"retryable\":" + code.retryable() + "}";
		return HttpOutcomeResponse.of(response(code.status(), "application/problem+json", bytes(body), null), code.status() >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);
	}

	private static ResponseEntity<byte[]> plan(
			String planId, String status, String date, long revision) {
		String body = "{\"schemaVersion\":\"" + PLAN_SCHEMA + "\",\"plan\":{"
				+ "\"planId\":\"" + planId + "\","
				+ "\"status\":\"" + status + "\","
				+ "\"plannedForDate\":\"" + date + "\","
				+ "\"revision\":" + revision + "}}";
		String etag = "\"ppvp1." + planId + "." + revision + "\"";
		return response(200, "application/json", bytes(body), etag);
	}

	private static String instant(Instant value) {
		return INSTANT.format(value);
	}

	private static byte[] bytes(String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		if (bytes.length >= BODY_CAP_BYTES) {
			throw new IllegalStateException("visit response exceeds the closed body cap");
		}
		return bytes;
	}

	private static ResponseEntity<byte[]> response(
			int status, String contentType, byte[] body, String etag) {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.CONTENT_TYPE, contentType);
		headers.setContentLength(body.length);
		headers.set(HttpHeaders.CACHE_CONTROL, "private, no-store, max-age=0");
		headers.set(HttpHeaders.PRAGMA, "no-cache");
		headers.set("X-Content-Type-Options", "nosniff");
		if (etag != null) {
			headers.set(HttpHeaders.ETAG, etag);
		}
		return HttpOutcomeResponse.of(ResponseEntity.status(status).headers(headers).body(body), HttpOutcome.Result.GOOD);
	}
}
