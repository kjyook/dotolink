package com.pinpop.savedplacecard.api.query.libraryv2;

import java.time.Duration;

import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink.Outcome;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink.Reason;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Always-present exact collection shell; the business graph remains default-off. */
@RestController
@RequestMapping("/api/v2/saved-place-cards")
public final class SavedPlaceLibraryController {
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase> neutralLibraries;
    @org.springframework.beans.factory.annotation.Autowired void neutralLibraries(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase> providers){this.neutralLibraries=providers;}


	private final ObjectProvider<ListSavedPlaceLibraryCardsUseCase> useCases;
	private final SavedPlaceLibraryAvailability availability;
	private final SavedPlaceLibraryHttpObservationSink observations;

	public SavedPlaceLibraryController(
			ObjectProvider<ListSavedPlaceLibraryCardsUseCase> useCases,
			SavedPlaceLibraryAvailability availability,
			SavedPlaceLibraryHttpObservationSink observations) {
		this.useCases = useCases;
		this.availability = availability;
		this.observations = observations;
	}

	@GetMapping
	public ResponseEntity<byte[]> list(
			HttpServletRequest request, Authentication authentication) {
		long started = System.nanoTime();
		try {
            var neutral=com.pinpop.savedplacecard.api.query.NeutralSavedPlaceLibraryHttp.tryRead(request,authentication!=null&&authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal principal?principal.userId():null,"CARD_LIST_V2",neutralLibraries);if(neutral!=null)return neutral;
			SavedPlaceLibraryRequestDecoder.Result decoded =
					SavedPlaceLibraryRequestDecoder.decode(request);
			if (!(decoded instanceof SavedPlaceLibraryRequestDecoder.Accepted accepted)) {
				return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_QUERY_INVALID,
						Reason.PLACE_CARD_QUERY_INVALID, started);
			}
			if (!this.availability.available()) {
				return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE,
						Reason.PLACE_CARD_TEMPORARILY_UNAVAILABLE, started);
			}
			ListSavedPlaceLibraryCardsUseCase useCase = this.useCases.getIfAvailable();
			if (useCase == null || authentication == null
					|| !(authentication.getPrincipal()
							instanceof SavedPlaceLibraryRequestPrincipal principal)) {
				return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE,
						Reason.PLACE_CARD_TEMPORARILY_UNAVAILABLE, started);
			}
			ListSavedPlaceLibraryCardsResult result = useCase.list(
					new ListSavedPlaceLibraryCardsQuery(
							principal.userId(), accepted.query(),
							ListSavedPlaceLibraryCardsQuery.Category.valueOf(accepted.category()),
							ListSavedPlaceLibraryCardsQuery.Execution.valueOf(accepted.execution()),
							accepted.limit(), accepted.cursor(), accepted.includeUserConfirmed(), accepted.includeMapSaved()));
			if (result instanceof ListSavedPlaceLibraryCardsResult.Listed listed) {
				ResponseEntity<byte[]> response = SavedPlaceLibraryHttpResponses.success(listed.page());
				observe(Outcome.SUCCESS, Reason.NONE, started, listed.page().items().size());
				return response;
			}
			if (result instanceof ListSavedPlaceLibraryCardsResult.InvalidQuery) {
				return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_QUERY_INVALID,
						Reason.PLACE_CARD_QUERY_INVALID, started);
			}
			if (result instanceof ListSavedPlaceLibraryCardsResult.InvalidCursor) {
				return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_CURSOR_INVALID,
						Reason.PLACE_CARD_CURSOR_INVALID, started);
			}
			if (result instanceof ListSavedPlaceLibraryCardsResult.Failed failed
					&& failed.reason()
							== ListSavedPlaceLibraryCardsResult.Reason.TEMPORARILY_UNAVAILABLE) {
				return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE,
						Reason.PLACE_CARD_TEMPORARILY_UNAVAILABLE, started);
			}
			return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_INTERNAL_ERROR,
					Reason.PLACE_CARD_INTERNAL_ERROR, started);
		}
		catch (RuntimeException failure) {
			return terminal(SavedPlaceLibraryProblemCode.PLACE_CARD_INTERNAL_ERROR,
					Reason.PLACE_CARD_INTERNAL_ERROR, started);
		}
	}

	private ResponseEntity<byte[]> terminal(
			SavedPlaceLibraryProblemCode code, Reason reason, long started) {
		ResponseEntity<byte[]> response = SavedPlaceLibraryHttpResponses.problem(code);
		observe(Outcome.FAILURE, reason, started, null);
		return response;
	}

	private void observe(Outcome outcome, Reason reason, long started, Integer count) {
		try {
			this.observations.record(outcome, reason,
					Duration.ofNanos(Math.max(0L, System.nanoTime() - started)), count);
		}
		catch (RuntimeException ignored) {
			// Closed observations never alter an owner-private terminal response.
		}
	}
}
