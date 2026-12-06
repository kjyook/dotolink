package com.pinpop.savedplacecard.api;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated HTTP boundary for one synchronous saved-place batch transaction. */
@RestController
@RequestMapping("/api/v1/saved-place-cards/batch")
public class SavedPlaceCardBatchController {

	private final ObjectProvider<SavePlaceCardBatchUseCase> useCases;

	public SavedPlaceCardBatchController(
			ObjectProvider<SavePlaceCardBatchUseCase> useCases) {
		this.useCases = useCases;
	}

	@PostMapping
	public ResponseEntity<byte[]> save(
			HttpServletRequest servletRequest, Authentication authentication) {
		SavePlaceCardBatchUseCase useCase;
		try {
			useCase = this.useCases.getIfAvailable();
		}
		catch (RuntimeException exception) {
			useCase = null;
		}
		if (useCase == null) {
			return SavedPlaceCardHttpResponses.problem(
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
		}
		if (authentication == null
				|| !(authentication.getPrincipal() instanceof RequestPrincipal principal)) {
			return SavedPlaceCardHttpResponses.problem(
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE);
		}

		SavedPlaceCardRequestDecoder.Result decoded =
				SavedPlaceCardRequestDecoder.decode(servletRequest);
		if (decoded instanceof SavedPlaceCardRequestDecoder.Rejected rejected) {
			return SavedPlaceCardHttpResponses.problem(rejected.code());
		}
		SavedPlaceCardRequestDecoder.Request request =
				((SavedPlaceCardRequestDecoder.Accepted) decoded).request();
		try {
			SavePlaceCardBatchResult result = useCase.save(new SavePlaceCardBatchCommand(
					principal.userId(), request.saveProof(), request.selectedCandidateIds(),
					request.idempotencyKey()));
			if (result instanceof SavePlaceCardBatchResult.Saved saved) {
				if (saved.items().size() != request.selectedCandidateIds().size()) {
					return SavedPlaceCardHttpResponses.problem(
							SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE);
				}
				return SavedPlaceCardHttpResponses.success(saved);
			}
			if (result instanceof SavePlaceCardBatchResult.Failed failed) {
				return SavedPlaceCardHttpResponses.problem(problem(failed.reason()));
			}
		}
		catch (RuntimeException exception) {
			// No exception text or request value crosses the HTTP boundary.
		}
		return SavedPlaceCardHttpResponses.problem(
				SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE);
	}

	static SavedPlaceCardProblemCode problem(
			SavePlaceCardBatchResult.Reason reason) {
		return switch (reason) {
			case REQUEST_INVALID ->
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID;
			case PROOF_INVALID ->
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_PROOF_INVALID;
			case DUPLICATE_PROVIDER_SELECTION ->
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_DUPLICATE_PROVIDER_SELECTION;
			case SOURCE_INFORMATION_STALE -> SavedPlaceCardProblemCode.SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE;
            case DRAFT_CONFLICT -> SavedPlaceCardProblemCode.SAVED_PLACE_CARD_DRAFT_CONFLICT;
            case RATE_LIMITED -> SavedPlaceCardProblemCode.SAVED_PLACE_CARD_RATE_LIMITED;
            case IDEMPOTENCY_CONFLICT ->
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_IDEMPOTENCY_CONFLICT;
			case UNAVAILABLE ->
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNAVAILABLE;
			case INTERNAL_RETRYABLE ->
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_INTERNAL_RETRYABLE;
		};
	}
}
