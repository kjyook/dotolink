package com.pinpop.savedplacecard.api;

import java.util.ArrayList;
import java.util.List;

import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;

/** Serializes only committed success or the exact sanitized five-field problem. */
final class SavedPlaceCardHttpResponses {

	private static final String SCHEMA_VERSION = "saved-place-card-batch.v1";

	private static final String PROBLEM_TYPE =
			"https://pinpop.example/problems/saved-place-card";

	private static final String PROBLEM_TITLE = "Saved place card request failed";

	private SavedPlaceCardHttpResponses() {
	}

	static ResponseEntity<byte[]> success(SavePlaceCardBatchResult.Saved saved) {
		try {
			List<SuccessItem> items = new ArrayList<>();
			for (int index = 0; index < saved.items().size(); index++) {
				SavePlaceCardBatchResult.Item item = saved.items().get(index);
				if (item.selectionIndex() != index) {
					return problem(
							SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE);
				}
				items.add(new SuccessItem(item.selectionIndex(), item.cardId().toString(),
						item.outcome().name(), item.revision()));
			}
			return response(200, MediaType.APPLICATION_JSON,
					SavedPlaceCardJson.mapper().writeValueAsBytes(
							new SuccessResponse(SCHEMA_VERSION, items)));
		}
		catch (RuntimeException exception) {
			return problem(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE);
		}
	}

	static ResponseEntity<byte[]> problem(SavedPlaceCardProblemCode code) {
		byte[] body = SavedPlaceCardJson.mapper().writeValueAsBytes(new Problem(
				PROBLEM_TYPE, code == SavedPlaceCardProblemCode.SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE
                    ? "Saved place information changed" : PROBLEM_TITLE, code.status(), code.name(), code.retryable()));
		return HttpOutcomeResponse.of(response(code.status(), MediaType.APPLICATION_PROBLEM_JSON, body), code.status() >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);
	}

	private static ResponseEntity<byte[]> response(
			int status, MediaType contentType, byte[] body) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(contentType);
		headers.setContentLength(body.length);
		headers.setCacheControl("no-store");
		headers.set("X-Content-Type-Options", "nosniff");
		return HttpOutcomeResponse.of(ResponseEntity.status(status).headers(headers).body(body), HttpOutcome.Result.GOOD);
	}

	record SuccessResponse(String schemaVersion, List<SuccessItem> items) {
		SuccessResponse {
			items = List.copyOf(items);
		}
	}

	record SuccessItem(int selectionIndex, String cardId, String outcome, long revision) {
	}

	record Problem(String type, String title, int status, String code, boolean retryable) {
	}
}
